# Logos blancos de En vivo a vector (07-12, pedido del usuario: «se ven borrosos»). Los logos blancos se suben a /tv
# como PNG de 160 px de alto y la pantalla de carga de la TV los muestra a ~290 px o más: se ven borrosos. Este script
# los pasa a SVG con potrace (calcando el borde suave agrandado 8 veces, así el borde queda donde estaba de verdad) y por
# capas de tono: las partes grises (Telemundo, History…) quedan grises encima de la base. El SVG sale ya recortado al
# contenido (sin borde transparente). Uso: python3 scripts/wlogo-svg.py entrada.png salida.svg
# Necesita: potrace (apt install potrace), numpy y Pillow.
import os, re, subprocess, sys, tempfile
import numpy as np
from PIL import Image

UP = int(os.environ.get('WL_UP', '8'))  # cuánto se agranda antes de calcar (2 si ya viene grande: logo oficial)
SMOOTH = float(os.environ.get('WL_SMOOTH', '0.7'))  # desenfoque, en píxeles del PNG original


def levels(lum, a):
    """Tonos del logo (de oscuro a claro). Casi todos son blancos: un solo tono."""
    v = lum[a > 0.6]
    if v.size == 0:
        return [1.0]
    if (v < 0.80).mean() < 0.03:
        return [1.0]
    best = None
    for k in (2, 3):  # k-medias en 1D
        c = np.quantile(v, np.linspace(0.1, 0.9, k))
        for _ in range(30):
            lab = np.argmin(np.abs(v[:, None] - c[None, :]), axis=1)
            c = np.array([v[lab == i].mean() if (lab == i).any() else c[i] for i in range(k)])
        err = np.mean(np.min(np.abs(v[:, None] - c[None, :]), axis=1))
        sizes = np.bincount(lab, minlength=k) / v.size
        if sizes.min() < 0.02:
            continue
        if best is None or err < best[0] * 0.7:
            best = (err, sorted(c))
    cs = best[1] if best else [float(np.median(v))]
    if cs[-1] > 0.93:
        cs[-1] = 1.0
    return cs


def trace(mask_hi, color):
    """Calca una máscara (ya agrandada) y devuelve el 'd' de sus caminos en coordenadas de la imagen agrandada."""
    with tempfile.TemporaryDirectory() as d:
        pbm = os.path.join(d, 'm.pbm'); svg = os.path.join(d, 'm.svg')
        Image.fromarray(np.where(mask_hi, 0, 255).astype(np.uint8)).convert('1').save(pbm)
        subprocess.run(['potrace', pbm, '-s', '-o', svg, '-t', str(2 * UP), '-a', '1.0', '-O', os.environ.get('WL_OPT', '0.8'), '-u', '1', '--flat'], check=True)
        s = open(svg).read()
    h = mask_hi.shape[0]
    tr = re.search(r'transform="translate\(([-\d.]+),([-\d.]+)\) scale\(([-\d.]+),([-\d.]+)\)"', s)
    paths = re.findall(r'<path d="([^"]+)"', s)
    return tr.groups(), paths


def render_err(svg, a, lum, box):
    """Diferencia media entre el SVG dibujado al tamaño original y el PNG (en blanco sobre negro, 0-1)."""
    x0, y0, x1, y1 = box
    with tempfile.TemporaryDirectory() as d:
        f = os.path.join(d, 's.svg'); o = os.path.join(d, 'o.png'); open(f, 'w').write(svg)
        w, h = int(round((x1 - x0) * 4)), int(round((y1 - y0) * 4))
        subprocess.run(['rsvg-convert', '-w', str(w), '-h', str(h), f, '-o', o], check=True)
        r = Image.open(o).convert('RGBA').resize((int(round(x1 - x0)), int(round(y1 - y0))), Image.BOX)
    r = np.asarray(r).astype(np.float32) / 255.0
    got = r[..., 3] * (0.2126 * r[..., 0] + 0.7152 * r[..., 1] + 0.0722 * r[..., 2])
    ref = (a * lum)[int(round(y0)):int(round(y0)) + got.shape[0], int(round(x0)):int(round(x0)) + got.shape[1]]
    got = got[:ref.shape[0], :ref.shape[1]]
    vis = ref > 0.05
    return float(np.abs(got - ref)[vis | (got > 0.05)].mean())


def convert(src, dst):
    global SMOOTH
    if 'WL_SMOOTH' in os.environ:
        return build(src, dst)
    auto = build(src, dst, keep=True)
    fine = build(src, dst, smooth=0.12, keep=True)
    # Si el suavizado borra detalle (letras finas, líneas grises), se queda el calcado fino
    pick = fine if auto[2] > fine[2] * 1.15 + 0.004 else auto
    open(dst, 'w').write(pick[3])
    return pick[0], len(pick[3]), round(auto[2], 4), round(fine[2], 4), 'fino' if pick is fine else 'suave'


def build(src, dst, smooth=None, keep=False):
    im = np.asarray(Image.open(src).convert('RGBA')).astype(np.float32) / 255.0
    a = im[..., 3]
    lum = 0.2126 * im[..., 0] + 0.7152 * im[..., 1] + 0.0722 * im[..., 2]
    H, W = a.shape
    cs = levels(lum, a)
    # Cuánto suavizar según el grosor de los trazos (área / borde, en píxeles): un escudo con letras finas (Cámara)
    # casi nada; un logo de trazos gruesos (TVN) más, para quitarle las ondas del PNG chico
    global SMOOTH
    if smooth is not None:
        SMOOTH = smooth
    elif 'WL_SMOOTH' not in os.environ:
        m = a >= 0.5
        edge = (m ^ np.roll(m, 1, 0)).sum() + (m ^ np.roll(m, 1, 1)).sum()
        thick = 2 * m.sum() / max(1, edge)
        SMOOTH = float(np.clip((thick - 1.5) * 0.25, 0.15, 0.9))
    # Agrandado suave + un leve desenfoque: el borde queda en su lugar real y sin las ondas del PNG chico (TVN)
    def big(x):
        if SMOOTH > 0:
            r = int(SMOOTH * 3) + 1
            k = np.exp(-0.5 * (np.arange(-r, r + 1) / SMOOTH) ** 2); k /= k.sum()
            x = np.pad(x, r, mode='constant')
            x = np.apply_along_axis(lambda v: np.convolve(v, k, 'same'), 0, x)
            x = np.apply_along_axis(lambda v: np.convolve(v, k, 'same'), 1, x)[r:-r, r:-r]
        return np.asarray(Image.fromarray(x.astype(np.float32), 'F').resize((W * UP, H * UP), Image.BICUBIC))
    layers = []
    for i, c in enumerate(cs):
        if i == 0:
            soft = a
        else:
            t = (cs[i - 1] + c) / 2
            soft = a * np.clip((lum - t) / 0.12 + 0.5, 0, 1)
        m = big(soft) >= 0.5
        if not m.any():
            continue
        layers.append((m, c))
    if not layers:
        raise SystemExit('logo vacío')
    base = layers[0][0]
    ys, xs = np.nonzero(base)
    x0, x1, y0, y1 = xs.min() / UP, (xs.max() + 1) / UP, ys.min() / UP, (ys.max() + 1) / UP
    out = []
    for m, c in layers:
        (tx, ty, sx, sy), paths = trace(m, c)
        g = int(round(c * 255))
        col = '#%02x%02x%02x' % (g, g, g)
        d = ' '.join(paths)
        # potrace: x' = tx + sx*x, y' = ty + sy*y (sobre la imagen agrandada); se lleva a la escala original
        out.append(f'<path fill="{col}" fill-rule="nonzero" transform="scale({1 / UP}) translate({tx},{ty}) scale({sx},{sy})" d="{d}"/>')
    vb = f'{x0:.3f} {y0:.3f} {x1 - x0:.3f} {y1 - y0:.3f}'
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vb}" width="{x1 - x0:.3f}" height="{y1 - y0:.3f}">' + ''.join(out) + '</svg>'
    if keep:
        return len(cs), len(svg), render_err(svg, a, lum, (x0, y0, x1, y1)), svg
    open(dst, 'w').write(svg)
    return len(cs), len(svg)


if __name__ == '__main__':
    print(convert(sys.argv[1], sys.argv[2]))
