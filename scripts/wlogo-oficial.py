# Logo oficial en vector para los logos blancos de En vivo (07-12, pedido del usuario: «en los canales que puedas busca
# su svg oficial»). Por cada canal busca candidatos en Wikimedia Commons (búsqueda de SVG y el logo del artículo de
# Wikipedia), los dibuja y los compara con el logo blanco que ya tiene (el PNG subido en /tv): solo acepta uno si calza
# casi exacto en forma (mismo diseño y misma versión). De ese oficial decide qué colores van en blanco (o gris, como
# en el PNG) y cuáles quedan transparentes, lo dibuja grande y lo calca con scripts/wlogo-svg.py: el SVG sale con los
# bordes del logo oficial, nítido. Con --guardar lo sube a la API (setWhiteLogoSvg, versión del PNG actual).
# Fuente: la página oficial de cada canal (scripts/wlogo-sitios.json); Wikimedia Commons solo con WL_COMMONS=1.
# Uso: python3 scripts/wlogo-oficial.py [--guardar] [id ...]   (necesita potrace, rsvg-convert, numpy y Pillow)
# Consumo: ~10–14 pedidos a Wikimedia por canal, uno cada 4 s (respeta su límite), una sola vez; 1 escritura por canal guardado.
import io, json, os, re, subprocess, sys, tempfile, time, urllib.parse, urllib.request
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
WEB = 'https://tvchile.pages.dev'
UA = 'TvLogoLookup/1.0 (one-off lookup of channel logos)'
OUT = os.environ.get('WL_OUT', os.path.join(tempfile.gettempdir(), 'wlogo-oficial'))
_last = [0.0]
SITES = json.load(open(os.path.join(HERE, 'wlogo-sitios.json')))


def get(url, data=None, timeout=40, pace=float(os.environ.get('WL_PACE', '4'))):
    for intento in range(4):
        wait = _last[0] + pace - time.time()
        if wait > 0: time.sleep(wait)
        _last[0] = time.time()
        req = urllib.request.Request(url, data=data, headers={'User-Agent': UA, **({'Content-Type': 'text/plain'} if data else {})})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code == 429 and intento < 3:
                if os.environ.get('WL_DEBUG'): print('   429', url[:90], flush=True)
                time.sleep(10 * (intento + 1)); continue
            raise


def wiki(host, **q):
    q.update(format='json')
    return json.loads(get(f'https://{host}/w/api.php?' + urllib.parse.urlencode(q)))


def candidates(name):
    """Archivos SVG que pueden ser el logo del canal (títulos de Commons, sin repetir)."""
    seen = []
    def add(t):
        t = t if t.startswith('File:') else 'File:' + t.split(':', 1)[-1]
        if t.lower().endswith('.svg') and t not in seen: seen.append(t)
    base = re.sub(r'\s+(En vivo|Chile)$', '', name, flags=re.I)
    for q in (f'{base} logo',):
        try:
            for r in wiki('commons.wikimedia.org', action='query', list='search', srnamespace=6, srlimit=12,
                          srsearch=f'{q} filemime:image/svg+xml')['query']['search']:
                add(r['title'])
        except Exception: pass
        if len(seen) >= 12: break
    # El logo del artículo de Wikipedia (en español y en inglés)
    for host in ('es.wikipedia.org',):
        try:
            hits = wiki(host, action='query', list='search', srlimit=1, srsearch=f'{base} canal de televisión' if host.startswith('es') else f'{base} TV channel')['query']['search']
            for h in hits:
                pages = wiki(host, action='query', prop='images', imlimit=50, titles=h['title'])['query']['pages']
                for p in pages.values():
                    for im in p.get('images', []):
                        t = im['title']
                        if t.lower().endswith('.svg') and 'logo' in t.lower(): add(t)
        except Exception: pass
    return seen[:24]


def site_candidates(pages):
    """SVG de la página oficial del canal: archivos .svg que enlaza y dibujos <svg> escritos en la página."""
    out = {}
    for page in pages:
        try:
            html = get(page, pace=2).decode('utf-8', 'replace')
        except Exception:
            continue
        for m in re.finditer(r'(?:src|href|data-src|content)\s*=\s*["\']([^"\']+?\.svg(?:\?[^"\']*)?)["\']', html, re.I):
            u = urllib.parse.urljoin(page, m.group(1).replace('&amp;', '&'))
            out.setdefault(u, None)
        for i, m in enumerate(re.finditer(r'<svg\b[^>]*>.*?</svg>', html, re.S | re.I)):
            body = m.group(0)
            if len(body) < 300 or len(body) > 400_000: continue
            if 'xmlns=' not in body[:400]: body = body.replace('<svg', '<svg xmlns="http://www.w3.org/2000/svg"', 1)
            out[f'{page}#svg{i}'] = body
    # Primero los que dicen «logo» (hay muchos iconos), hasta 60
    keys = sorted(out, key=lambda k: (0 if 'logo' in k.lower() or (out[k] and 'logo' in out[k][:300].lower()) else 1))
    return {k: out[k] for k in keys[:60]}


def urls(titles):
    out = {}
    for i in range(0, len(titles), 20):
        r = wiki('commons.wikimedia.org', action='query', prop='imageinfo', iiprop='url|size', titles='|'.join(titles[i:i + 20]))
        for p in r['query']['pages'].values():
            ii = (p.get('imageinfo') or [{}])[0]
            if ii.get('url') and ii.get('size', 0) < 3_000_000: out[p['title']] = ii['url']
    return out


def render(svg_path, h):
    with tempfile.TemporaryDirectory() as d:
        o = os.path.join(d, 'o.png')
        subprocess.run(['rsvg-convert', '-h', str(h), svg_path, '-o', o], check=True, capture_output=True, timeout=60)
        return np.asarray(Image.open(o).convert('RGBA')).astype(np.float32) / 255.0


def crop(m):
    ys, xs = np.nonzero(m)
    if ys.size == 0: return None
    return ys.min(), ys.max() + 1, xs.min(), xs.max() + 1


def resize_mask(x, w, h):
    return np.asarray(Image.fromarray(x.astype(np.float32), 'F').resize((w, h), Image.BILINEAR))


def match(png, svg_path):
    """Compara un candidato con el PNG actual. Devuelve (parecido 0-1, colores elegidos→gris) o None."""
    t = np.asarray(Image.open(png).convert('RGBA')).astype(np.float32) / 255.0
    ta = t[..., 3]; tl = (0.2126 * t[..., 0] + 0.7152 * t[..., 1] + 0.0722 * t[..., 2])
    bb = crop(ta > 0.5)
    ta, tl = ta[bb[0]:bb[1], bb[2]:bb[3]], tl[bb[0]:bb[1], bb[2]:bb[3]]
    TH, TW = ta.shape
    try:
        c = render(svg_path, 400)
    except Exception:
        return None
    ca = c[..., 3]
    if (ca > 0.5).sum() < 200: return None
    # Colores del candidato (agrupados en 6 niveles por canal)
    q = (np.clip(c[..., :3], 0, 1) * 5 + 0.5).astype(int)
    key = q[..., 0] * 36 + q[..., 1] * 6 + q[..., 2]
    opaque = ca > 0.5
    ids, counts = np.unique(key[opaque], return_counts=True)
    keep = ids[counts >= max(30, counts.sum() * 0.003)]
    chosen = set(int(k) for k in keep)
    best = None
    for _ in range(5):
        m = opaque & np.isin(key, list(chosen))
        b = crop(m)
        if b is None: return best
        ar_c = (b[3] - b[2]) / (b[1] - b[0]); ar_t = TW / TH
        if abs(np.log(ar_c / ar_t)) > 0.10: return best
        sub = lambda x: resize_mask(x[b[0]:b[1], b[2]:b[3]], TW, TH)
        mm = sub(m.astype(np.float32)) > 0.5
        inter = (mm & (ta > 0.5)).sum(); uni = (mm | (ta > 0.5)).sum()
        iou = inter / max(1, uni)
        if best is None or iou > best[0]: best = (iou, None, b)
        # Qué colores caen sobre lo blanco del PNG y con qué tono
        new = set(); grays = {}
        for k in keep:
            km = sub((opaque & (key == k)).astype(np.float32)) > 0.5
            if km.sum() < 5: continue
            on = (km & (ta > 0.5)).sum() / km.sum()
            if on > 0.5:
                new.add(int(k)); grays[int(k)] = float(np.median(tl[km & (ta > 0.5)]))
        best = (best[0], grays if best[1] is None or iou >= best[0] else best[1], best[2])
        if new == chosen: break
        chosen = new or chosen
    m = opaque & np.isin(key, list(chosen))
    b = crop(m)
    if b is None: return None
    sub = lambda x: resize_mask(x[b[0]:b[1], b[2]:b[3]], TW, TH)
    mm = sub(m.astype(np.float32)) > 0.5
    iou = (mm & (ta > 0.5)).sum() / max(1, (mm | (ta > 0.5)).sum())
    grays = {}
    for k in chosen:
        km = sub((opaque & (key == k)).astype(np.float32)) > 0.5
        sel = km & (ta > 0.5)
        grays[k] = float(np.median(tl[sel])) if sel.any() else 1.0
    return iou, grays


def build(svg_path, grays, dst):
    """Dibuja el oficial grande con los colores elegidos en blanco/gris (el resto transparente) y lo calca."""
    c = render(svg_path, 1000)
    q = (np.clip(c[..., :3], 0, 1) * 5 + 0.5).astype(int)
    key = q[..., 0] * 36 + q[..., 1] * 6 + q[..., 2]
    # Cada punto toma el color agrupado más cercano entre los que hay (los bordes suaves van al vecino)
    a = c[..., 3].copy(); g = np.ones_like(a)
    sel = np.isin(key, list(grays))
    a[~sel] = 0
    for k, v in grays.items():
        g[key == k] = 1.0 if v > 0.85 else v
    img = np.dstack([g, g, g, a])
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, 'big.png')
        Image.fromarray((img * 255).astype(np.uint8), 'RGBA').save(p)
        env = dict(os.environ, WL_UP='2', WL_SMOOTH='0.4')
        subprocess.run([sys.executable, '-I', os.path.join(HERE, 'wlogo-svg.py'), p, dst], check=True, capture_output=True, env=env, timeout=600)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    save = '--guardar' in sys.argv
    os.makedirs(OUT, exist_ok=True)
    cfg = urllib.request.urlopen(urllib.request.Request(f'{WEB}/config.js', headers={'User-Agent': UA})).read().decode()
    base = re.search(r'API_BASE\s*=\s*"([^"]+)"', cfg).group(1)
    key = re.search(r'API_KEY\s*=\s*"([^"]+)"', cfg).group(1)
    q = f'?key={urllib.parse.quote(key)}'
    call = lambda action, **d: json.loads(get(f'{base}/v1/tv{q}', json.dumps({**d, 'action': action}).encode(), pace=0))
    chans = [c for c in call('state')['channels'] if c.get('whiteLogo') and (not args or str(c['id']) in args)]
    report = []
    for ch in chans:
        ver = int(re.search(r'[?&]v=(\d+)', ch['whiteLogo']).group(1))
        png = os.path.join(OUT, f"{ch['id']}.png")
        open(png, 'wb').write(get(f"{base}{ch['whiteLogo']}&key={urllib.parse.quote(key)}", pace=0))
        found = site_candidates(SITES.get(str(ch['id']), []))
        if os.environ.get('WL_COMMONS'):
            try:
                titles = candidates(ch['name'])
                found.update({t: None for t in []}); found.update({t: u for t, u in (urls(titles) if titles else {}).items()})
            except Exception as e:
                print(f"{ch['id']:>3} {ch['name']}: sin búsqueda en Commons ({e})", flush=True)
        if not found:
            print(f"{ch['id']:>3} {ch['name']}: sin página oficial o sin SVG", flush=True); report.append((ch['id'], ch['name'], None, 0)); continue
        best = None
        if os.environ.get('WL_DEBUG'): print(f'   {len(found)} candidatos', flush=True)
        for t, u in found.items():
            t0 = time.time()
            f = os.path.join(OUT, 'cand.svg')
            try:
                if u is None: open(f, 'wb').write(get(t, pace=1))          # archivo .svg de la página
                elif u.lstrip().startswith('<'): open(f, 'w').write(u)     # dibujo escrito en la página
                else: open(f, 'wb').write(get(u))                          # Commons
            except Exception:
                continue
            t1 = time.time()
            r = match(png, f)
            if os.environ.get('WL_DEBUG'): print(f'   {t} bajar {t1 - t0:.1f}s comparar {time.time() - t1:.1f}s → {r[0] if r else None}', flush=True)
            if r and (best is None or r[0] > best[0]):
                best = (r[0], r[1], t, open(f, 'rb').read())
        if not best or best[0] < 0.86:
            print(f"{ch['id']:>3} {ch['name']}: sin oficial que calce ({len(found)} candidatos, mejor {best[0] if best else 0:.2f} {best[2] if best else ''})", flush=True)
            report.append((ch['id'], ch['name'], None, best[0] if best else 0)); continue
        src = os.path.join(OUT, f"{ch['id']}-oficial.svg"); open(src, 'wb').write(best[3])
        dst = os.path.join(OUT, f"{ch['id']}.svg")
        try:
            build(src, best[1], dst)
        except Exception as e:
            print(f"{ch['id']:>3} {ch['name']}: no se pudo calcar ({e})", flush=True); continue
        print(f"{ch['id']:>3} {ch['name']}: {best[2]} (parecido {best[0]:.2f})", flush=True)
        report.append((ch['id'], ch['name'], best[2], best[0]))
        if save:
            r = call('setWhiteLogoSvg', id=ch['id'], ver=ver, svg=open(dst).read())
            print('     guardado' if r.get('ok') else f"     no guardado: {r}", flush=True)
    json.dump(report, open(os.path.join(OUT, 'informe.json'), 'w'), ensure_ascii=False, indent=1)


if __name__ == '__main__':
    import urllib.error
    main()
