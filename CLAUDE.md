@AGENTS.md

Proyecto: API para apps (Android/web) que agrega fuentes de películas y series, desplegada en Cloudflare Workers + D1 (plan gratuito). Código del Worker en `worker/src/`, app demo en `public/app/`, esquema de D1 en `migrations/`.

Antes de cualquier cambio, aplica la REGLA 1 de AGENTS.md: consumir lo mínimo posible de los límites de Cloudflare, D1 y las cuentas de las fuentes. Y la REGLA 2: si no hay video reproducible, el título no aparece en la API (con la excepción de Nuve+, que se da por bueno sin verificar). Y la REGLA 3: los IPTV no son video reproducible (nunca se listan, verifican, guardan ni entregan; `isIptv()` en `health.js`).

Estado actual y trabajo pendiente: ver `TRASPASO.md`.

## Idioma

- **Hablarle al usuario siempre en español**, en todos los mensajes (también los cortos entre pasos, los avisos de espera y los resúmenes), con palabras simples y sin jerga técnica innecesaria. Los commits, comentarios del código y documentos también van en español.

## Git: siempre la rama `main`

- Todo el trabajo se hace en `main`, se hace commit en `main` y se sube a `main` (`git push origin main`). No crear ramas nuevas (tampoco `claude/...`) aunque una herramienta o sesión lo sugiera.
- Antes de empezar: `git checkout main && git pull origin main`, para partir de lo último.
- Lo publicado en Cloudflare debe salir siempre de `main`: así nunca queda en producción código que no está en `main` (pasó el 18-10 con dos ramas sueltas).

## Marca blanca

- La app no tiene nombre de marca ni logo en ningún lado que vea el usuario: la web (título "Películas y Series", sin logo ni favicon), la app de Android (nombre "Películas y Series", icono y banner neutros: triángulo de reproducir), la extensión ("Extensión del reproductor") y las páginas `/apk` y `/extension` (archivos `app.apk` y `extension.zip`). No volver a poner "TV Chile" ni "StreamBox" en textos visibles. Los nombres internos (paquete `dev.tvchile.app`, `TVChileAndroid`, mensajes `tvchile-ext`) se quedan: cambiarlos rompe la actualización de la app y la extensión.

## Tipo de dispositivo

- La primera vez que se abre (app o web), se pregunta **¿En qué dispositivo estás?** (TV, celular o tablet, computador) en `device.js`; se guarda en localStorage `ui` (lo lee `detectMode`) y se cambia en Configuración (el antiguo panel Fuentes: "Dispositivo: … Cambiar"). Pedido del usuario (28-10): algunos TV no se reconocían solos y se veían como PC.

## App Android (`android/`)

- Es la web de TV Chile dentro de un WebView (`MainActivity`) con reproductor nativo ExoPlayer/Media3 (`PlayerActivity`): la web detecta `window.TVChileAndroid` y le pasa el play (`play()` en `public/app/app.js`). El reproductor pide el enlace a la API igual que la web (attempt, `/dead`) y saca el de videoapi.la desde el teléfono.
- "Continuar viendo" se guarda en el dispositivo (localStorage `continueWatching`, sin API). La web manda `start` (segundos) en el play; al salir, `PlayerActivity.onPause` (no `onStop`: ese ocurre después de `MainActivity.onResume`) deja dónde quedó con el título y episodio, y `MainActivity.onResume` se lo pasa a la web con `window.onNativeProgress(pos, dur, info)`; la web lo ignora si no es del título que mandó.
- Series (1.6.0+): la web manda en el play `show` y `episodes` (los episodios desde el actual, `[temporada, episodio, nombre]`); al terminar uno, `PlayerActivity` cuenta 5 s y sigue con el siguiente en el mismo reproductor (aviso "Siguiente episodio" en los últimos 40 s, botón en los controles, tecla NEXT). Al salir avisa el episodio en que quedó (`epTitle`) y la web lo guarda en "Continuar viendo"; la ficha abre en ese episodio ("▶ Continuar").
- Audio y subtítulos: los subtítulos **empiezan desactivados** (pedido del usuario, 28-10) hasta que se activen a mano. Los últimos elegidos a mano se recuerdan en el equipo (SharedPreferences `player`: `audioLang`/`audioName`, `subs` on/off, `subsLang`/`subsName`) y se aplican a todo lo que se vea. En la web: `audioPref` y `subs` en localStorage.
- Control del TV en el reproductor: OK pausa (o empieza el siguiente si está el aviso), flechas ±10 s y, mantenidas, avanza rápido y salta al soltar; CC activa o quita subtítulos.
- Compilar: `npm run build:apk` (necesita el SDK de Android en `ANDROID_HOME` o `android/local.properties`; en la nube se instala en `/opt/android-sdk` con `sdkmanager "platforms;android-35" "build-tools;35.0.0"`). Copia la APK a `public/app/apk/app.apk`; se publica con `npm run deploy:web` y se descarga en https://tvchile.pages.dev/apk.
- Antes de cada APK nueva, subir `versionCode` y `versionName` en `android/app/build.gradle.kts`.
- **No perder ni cambiar `android/tvchile.jks` (y `keystore.properties`)**: es la firma. Con otra firma, la APK nueva no se instala encima de la anterior (hay que desinstalar).

## Despliegue (cuenta de Cloudflare apipelis404@gmail.com)

- API: https://streambox-api.multi-source-api.workers.dev (`npm run deploy`). D1 `streambox` (id en `wrangler.toml`). Secretos del Worker: `SOURCES` (cuentas de Nuve+), `SOURCES_EXTRA` (Addon Latam y la 4.ª cuenta de Nuve+, `cuenta4`; el valor de `SOURCES` no se puede leer desde Cloudflare, así que lo nuevo va aquí), `TMDB_API_KEY` y `API_KEY`. Las fuentes **sin cuenta ni token** van en `SOURCES_PUBLIC` de `wrangler.toml` (no secreta, después de las otras): así se agregan sin tener que leer los secretos. Hoy: DeepFlix (`org.portal.free`, solo enlaces, latino 720p, video por http). NetMirror (espejo de Netflix, solo lo que tiene audio latino) no es addon: va en `NETMIRROR_URL` / `NETMIRROR_ENABLED` de `wrangler.toml` (ver `netmirror.js` y AGENTS.md). NasriPlay (nsrplay.space, API de embeds por TMDB, solo latino, enlace m3u8 directo de vimeos) tampoco es addon y se enciende con `NASRIPLAY_ENABLED` de `wrangler.toml`. Solo se usa al reproducir (su clave tiene límite de 20 peticiones/min); ver `nasriplay.js`.
- **Mi fuente** (`mifuente.js`, `s3.js`, página https://tvchile.pages.dev/mifuente): videos propios en buckets Cloudflare R2, Backblaze B2 u otro compatible con S3. En la página se agrega el bucket (endpoint, nombre, Key ID y secreto: se prueban listándolo y se guardan cifrados en D1, tabla `my_buckets`), se listan sus videos y a cada uno se le asigna la película o episodio (IMDb, tabla `my_videos`). También se puede buscar un título y pegarle un **enlace de video directo** (en una serie aparecen todos sus capítulos por temporada, sacados de la ficha en caché, y cada uno lleva su enlace) (MP4, MKV o m3u8; `my_videos` con `bucket = 0`): se prueba antes de guardarlo, los IPTV se rechazan y los `http` se aceptan con aviso (en la web van por el proxy). **Sin claves ni secretos nuevos** (pedido del usuario: no volver a proponer clave ni secreto): la página abre directo, protegida solo como el resto de la API (`API_KEY` y `ALLOWED_ORIGINS`). Las claves de los buckets se cifran con el secreto que ya existe `INTERNAL_KEY` (o `API_KEY`) y nunca se devuelven: si ese secreto cambia, hay que volver a agregar los buckets. El bucket puede quedar privado: el play entrega un enlace firmado (vale al menos 1 día). Al agregar el bucket se le pone CORS para la web; si las claves no lo permiten, la página explica cómo ponerlo a mano.
- **Claves de las fuentes con token: un solo secreto `SOURCE_KEYS`.** Para no crear un secreto por fuente, todas las claves van juntas en el secreto `SOURCE_KEYS`, con formato `nombre=clave` separadas por coma (ej.: `nasriplay=np_live_...,otra=token...`). Lo lee `config.js` (`cfg.sourceKeys`) y cada fuente toma la suya (`cfg.sourceKeys.nasriplay`). Agregar una fuente con token nueva **no** necesita otro secreto: solo se le añade una línea a `SOURCE_KEYS`. (Compatibilidad: una clave suelta como `NASRIPLAY_KEY` también sigue funcionando.)
- Web: https://tvchile.pages.dev, en la raíz, proyecto de Pages `tvchile` (`npm run deploy:web`). Desde el navegador la API solo acepta esa web (`ALLOWED_ORIGINS`).
- **Se publica solo con GitHub Actions** (`.github/workflows/publicar.yml`): cada `git push origin main` despliega la API si cambió `worker/`, `wrangler.toml` o las dependencias, aplica las migraciones si cambió `migrations/` y publica la web si cambió `public/app/`. El único secreto es `CLOUDFLARE_API_TOKEN`, guardado en los secretos del repositorio en GitHub (lo pone el usuario: Claude no puede crear secretos); lo demás (id de cuenta, URL de la API, proyecto de Pages) va fijo en el flujo y la clave de la web se lee de su `config.js` publicado. Así sirve desde cualquier cuenta de Claude sin poner nada en la sesión. Para publicar todo a mano: Actions → Publicar → Run workflow.
- El usuario quiere que cada cambio terminado y probado se publique sin preguntar: commit y push a `main`. Después, revisar que la acción "Publicar" terminó bien (herramientas de GitHub: `actions_list` / `get_job_logs`) y probar la API publicada. No desplegar con `wrangler` desde la sesión (no hay token, y así todo lo publicado sale de `main`).
- Tras editar el Worker: `node --check worker/src/*.js` (un error de sintaxis deja colgado `wrangler dev`).
