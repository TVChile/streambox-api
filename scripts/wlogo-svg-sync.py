# Calca a vector (SVG) los logos blancos de En vivo que aún no lo tienen y los guarda en la API (07-12, pedido del
# usuario: «se ven borrosos»). Corre en GitHub en cada vuelta de la publicación (cada 3 h) y desde la sesión: así un
# logo blanco subido como PNG en /tv queda también en vector a la vuelta siguiente, sin hacer nada.
# Solo trabaja con lo que falta (el SVG lleva la versión del PNG del que salió). Consumo: 1 petición a la API para la
# lista y, por logo que falte (una sola vez en la vida del logo), 1 para bajar el PNG y 1 escritura en lote.
# Uso: python3 scripts/wlogo-svg-sync.py  (necesita potrace, rsvg-convert, numpy y Pillow)
import json, os, re, subprocess, sys, tempfile, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
WEB = 'https://tvchile.pages.dev'
UA = {'User-Agent': 'Mozilla/5.0'}


def get(url, data=None, timeout=30):
    req = urllib.request.Request(url, data=data, headers={**UA, **({'Content-Type': 'text/plain'} if data else {})})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def main():
    cfg = get(f'{WEB}/config.js').decode()
    base = re.search(r'API_BASE\s*=\s*"([^"]+)"', cfg).group(1)
    key = re.search(r'API_KEY\s*=\s*"([^"]+)"', cfg).group(1)
    q = f'?key={urllib.parse.quote(key)}'

    def call(action, **data):
        try:
            return json.loads(get(f'{base}/v1/tv{q}', json.dumps({**data, 'action': action}).encode()))
        except urllib.error.HTTPError as e:
            return {'error': json.loads(e.read() or b'{}').get('error', {}).get('message', str(e))}

    chans = call('state').get('channels') or []
    todo = [c for c in chans if c.get('whiteLogo') and not c.get('whiteLogoSvg')]
    print(f'[logos blancos] {len(chans)} canales, {len(todo)} logos por calcar')
    done = 0
    for c in todo:
        ver = int(re.search(r'[?&]v=(\d+)', c['whiteLogo']).group(1))
        with tempfile.TemporaryDirectory() as d:
            png, svg = os.path.join(d, 'l.png'), os.path.join(d, 'l.svg')
            try:
                open(png, 'wb').write(get(f"{base}{c['whiteLogo']}&key={urllib.parse.quote(key)}"))
                subprocess.run([sys.executable, '-I', os.path.join(HERE, 'wlogo-svg.py'), png, svg], check=True, capture_output=True, timeout=300)
            except subprocess.CalledProcessError as e:
                print(f"  {c['id']} {c['name']}: no se pudo calcar ({(e.stderr or b'').decode(errors='replace').strip().splitlines()[-1:]})"); continue
            except Exception as e:
                print(f"  {c['id']} {c['name']}: no se pudo calcar ({e})"); continue
            r = call('setWhiteLogoSvg', id=c['id'], ver=ver, svg=open(svg).read())
        if r.get('ok'):
            done += 1; print(f"  {c['id']} {c['name']}: listo")
        else:
            print(f"  {c['id']} {c['name']}: {r.get('error')}")
    print(f'[logos blancos] {done} guardados en vector')


if __name__ == '__main__':
    import urllib.parse, urllib.error
    main()
