#!/usr/bin/env python3
# Arma app/src/main/baselineProfiles/startup-prof.txt (perfil de inicio, 22-11): R8 solo acepta clases con su nombre
# exacto (sin comodines), así que se sacan de lo ya compilado: el código de la app y las librerías que corren al abrir
# (video en vivo, imágenes, red, corrutinas y listas de Kotlin). Correr después de una compilación cuando cambien las
# librerías: `python3 perfil-inicio.py`.
import glob, os, re, zipfile
HOME = os.path.expanduser('~/.gradle/caches')
# (librería, paquetes: "x/y/*" solo ese paquete, "x/y/**" con sus subpaquetes)
LIBS = [
    ('media3-exoplayer-1', ['androidx/media3/exoplayer/*', 'androidx/media3/exoplayer/source/*', 'androidx/media3/exoplayer/upstream/*',
                            'androidx/media3/exoplayer/trackselection/*', 'androidx/media3/exoplayer/audio/*', 'androidx/media3/exoplayer/video/*',
                            'androidx/media3/exoplayer/mediacodec/*']),
    ('media3-exoplayer-hls-1', ['androidx/media3/exoplayer/hls/**']),
    ('media3-common-1', ['androidx/media3/common/*', 'androidx/media3/common/util/*']),
    ('media3-ui-1', ['androidx/media3/ui/*']),
    ('glide-4', ['com/bumptech/glide/*', 'com/bumptech/glide/load/engine/**', 'com/bumptech/glide/request/*', 'com/bumptech/glide/manager/*']),
    ('okhttp-3.12.13.jar', ['okhttp3/**']),
    ('kotlinx-coroutines-core-jvm-1.9.0.jar', ['kotlinx/coroutines/*']),
]
def match(name, pats):
    pkg = name.rsplit('/', 1)[0]
    for p in pats:
        base = p.rsplit('/', 1)[0]
        if p.endswith('/**') and (pkg == base or pkg.startswith(base + '/')): return True
        if p.endswith('/*') and pkg == base: return True
    return False
out = set()
for lib, pats in LIBS:
    if lib.endswith('.jar'): jars = glob.glob(HOME + '/modules-2/files-2.1/**/' + lib, recursive=True)
    else: jars = [j for j in glob.glob(HOME + '/**/transformed/**/*.jar', recursive=True) if lib in j and 'sources' not in j and 'instrumented' not in j]
    jar = next((j for j in jars if j.endswith('/jars/classes.jar') or j.endswith(lib.rstrip('-1') + '.jar')), None) or (jars[0] if jars else None)
    if not jar: print('sin', lib); continue
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if n.endswith('.class') and not n.startswith('META-INF') and match(n[:-6], pats): out.add(n[:-6])
app = 'app/build/tmp/kotlin-classes/release'
for root, _, files in os.walk(app):
    for f in files:
        if f.endswith('.class'): out.add(os.path.relpath(os.path.join(root, f), app)[:-6])
lines = ['# Perfil de inicio (22-11, optimización extrema): las clases que corren al abrir la app y poner el primer canal.',
         '# Con él R8 deja todo esto junto al principio (classes.dex): al abrir, Android lee menos del almacenamiento (en una',
         '# TV box la memoria interna es lenta). Lo arma android/perfil-inicio.py (R8 no acepta comodines aquí).']
lines += sorted(f'L{c};' for c in out)
os.makedirs('app/src/main/baselineProfiles', exist_ok=True)
open('app/src/main/baselineProfiles/startup-prof.txt', 'w').write('\n'.join(lines) + '\n')
print(len(out), 'clases')
