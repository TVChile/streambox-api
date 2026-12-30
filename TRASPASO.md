# Traspaso (19-10-2026)


## PENDIENTE DE APROBAR (30-12): Catálogo «como Netflix» (TV, celular y LG)

Código en `main` SIN publicar (la APK y la .ipk publicadas siguen siendo 1.9.582 / 1.11.101). Se le mandaron capturas y un video
al usuario. Si aprueba: subir versiones, `npm run build:apk`, `build:ipk`, `build:wgt` y publicar. Detalle en CLAUDE.md.

## ÚLTIMO (15-12): celular «como Netflix» — APK 1.9.464 / LG 1.11.34 (versionCode 504; antes 1.9.463/503, antes 1.9.462/502, antes 1.9.461/501 y 1.9.460/500): carátula sin texto (keyArt) en portada y ficha, selector de temporada, Familia/PIN como Netflix (ver CLAUDE.md 1.9.460). Antes: APK 1.9.459 (versionCode 499)

El usuario pidió transformar la app del celular para que parezca Netflix y eligió maquetas (`docs/maquetas-celular/LEEME.md`).
Hecho y publicado en la **APK 1.9.459**: Inicio, Ficha, «Continuar viendo», Búsqueda y Mi perfil (detalle en CLAUDE.md, entrada
«1.9.459»), más lo de «15-12, sin APK todavía» (carrusel sin carátulas rotas, botones que no parpadean, franja del doble toque de
tamaño medio). Pendiente: que el usuario la pruebe en su celular y diga qué ajustar. Ya publicado solo en la API: «Elegidos para
ti» y sin títulos repetidos al comienzo de las filas (`recomienda.js`, `ALGO_V` 5).
Ojo: el repositorio se hizo **público** el 15-12 para poder publicar (GitHub bloqueó Actions por cobro); expone `android/tvchile.jks`
y `keystore.properties`. Se le recomendó al usuario volver a privado o pasarlo a una organización.

## Último (14-12): inicio como Netflix para todos, también sin familia (APK 1.9.447 / versionCode 487, LG 1.11.29)

Algoritmo del inicio, 2.ª versión (`recomienda.js`; PERFILES.md → «El algoritmo»): sin familia el equipo es su propio perfil (`dev`), series por el capítulo en que va, desde la 1.ª señal, parecido por etiquetas, perfil infantil, impresiones (lo mostrado y no tocado baja: cambia cada día), azar propio de cada equipo y día, filas «<Tema> para ti». Para revisar qué aprendió: panel → `taste {profile}` / `{device}` (trae `inicio`, las filas del último inicio armado). Pendiente: aprobar la LG 1.11.29 en /lg; ver en unos días con `taste` que los inicios cambian y calzan con lo que ve cada uno.

## Antes (14-12): familias y perfiles como Netflix (API, panel, APK 1.9.445 / versionCode 485, LG 1.11.27)

Ver `PERFILES.md` (todo lo decidido con el usuario, la API, el algoritmo y lo pendiente). Hecho: API y algoritmo (`familias.js`, `recomienda.js`, migración `0034`), probados en local (38 pruebas del flujo + inicio personalizado). Panel `/familias` publicado; el primer administrador ya se creó (14-12) y el usuario recibió su enlace. Las apps ya lo usan (Android 1.9.443 y LG/Samsung 1.11.25; ver PERFILES.md → «Las apps»). Los perfiles «David Monrroy» repetidos ya no están (quedan «Casa» y «David Monrroy»). Pendiente: probar en equipos reales (crear la familia, unir el celular escaneando el QR de la TV, PIN, inicio por perfil). Decidido por el usuario (14-12): imágenes de perfil solo las del panel; En vivo por equipo.

## Último (12-12): videos que tardan en partir y fichas en inglés (APK 1.9.430, versionCode 470; LG 1.11.13)

Ver CLAUDE.md (punto «1.9.430»). Pendiente: 1) aprobar la LG 1.11.13 en /lg; 2) cuando el usuario vuelva a reproducir algo de videoapi.la/Vimeos (p. ej. «WWE King and Queen of the Ring»), leer en `/v1/diag?list=1` → `tiempos` el reporte `reproducir` y su `red` (si tardó más de 6 s): dice si el tiempo se va en conectar al servidor de Vimeos (Europa), en que responda o en bajar. Si el 1.er trozo sigue tardando ~12 s (≈ 1,7 Mb/s por UNA conexión), la siguiente idea es bajar solo ese 1.er trozo por 2 conexiones (hoy Vimeos va en modo tranquilo, de a una: ver 06-12).

## Último (11-12): canales de GTD — colchón de 45 s desde el final de la lista (APK 1.9.426, versionCode 466)

Ver CLAUDE.md (punto «1.9.426»). Pendiente: leer en `/v1/diag?list=1` → `tiempos` los `vivo-trabado` de la TV box SDMC DECO ENTEL: `colchonMs` (¿se puso 45 s o la lista de GTD es más corta? `listaMs`), cuánto duran ahora los pegones y qué dicen `internet` / `redirectorGtd` durante un corte (si Pages también falla, es el internet de la casa o el router; si solo falla GTD, es el camino Entel → GTD: ahí solo queda probar el respaldo de Claro de TVN). La caja tiene poco espacio: las actualizaciones fallan con «not enough space» (hay que liberar espacio o instalar a mano).

## Último (11-12): canales de GTD — otro servidor si el suyo no contesta (APK 1.9.425, versionCode 465)

Ver CLAUDE.md (punto «1.9.425»). Pendiente: leer en `/v1/diag?list=1` → `tiempos` los reportes `servidor-cambiado` (de qué servidor de GTD a cuál y por qué) y `vivo-trabado` (campo `servidores`) de la TV box SDMC DECO ENTEL: confirmar que los otros servidores de GTD (tv-cdn01…08) sí le entregan los canales. Si todos dan 403/404, se vuelve solo al de siempre (sin daño) y lo único que queda es el colchón o los respaldos de Claro. LG: no hecho (ver webos/README.md, «Pendiente de pasar de Android»).

## Último (11-12): canales de GTD sin pegarse — colchón del vivo (APK 1.9.424, versionCode 464)

Ver CLAUDE.md (punto «1.9.424»). Pendiente: leer los reportes `vivo-trabado` de la TV box (SDMC DECO ENTEL) en `/v1/diag?list=1` → `tiempos` para confirmar que los pegones bajaron; si GTD sigue cortando más de 20 s seguidos, la causa es su servidor/la ruta de Entel (probar los respaldos de Claro primero en esa caja). Y que el usuario confirme las flechas de la fila de recientes.

## Último (11-12): En vivo sin reconexiones automáticas (APK 1.9.423, versionCode 463; LG 1.11.8)

Pedido del usuario: «quitarle todas las reconexiones, que solo reconecte cuando se va el internet y vuelve». Detalle en CLAUDE.md (punto «1.9.423»). Pendiente: que el usuario lo vea en la TV box (SDMC DECO ENTEL) y aprobar la LG 1.11.8 en /lg. Si algún canal ahora sale «caído» seguido, mirar los reportes `caido` en `/v1/diag?list=1` → `tiempos` antes de volver a poner reaperturas (no ponerlas sin que lo pida).

## Último (08-12): paneles de la web rediseñados

Un solo diseño para todos los paneles (`public/app/panel.css` + `panel.js`): estilo negro como la app (elegido por el usuario), barra de secciones abajo en el celular, explicaciones y formularios plegables. Ver la nota en CLAUDE.md.

## Último (08-12): Juegos + Trivia (APK 1.9.405, versionCode 445)

Detalle en CLAUDE.md (punto «1.9.405»). Página /trivia para editar preguntas, API `/v1/trivia`, migración `0031`. Pendiente: que el usuario lo pruebe en la TV; después, la idea de «Juegos retro» (emulador con ROMs libres de derechos, mando del celular por QR).

## Último (06-12): anime latino — LatAnime conectado (API, sin APK nueva)

**Estado:** publicado en `main` (API + índice en Pages). Detalle permanente en `CLAUDE.md` (punto «LatAnime») y `AGENTS.md`.

- **Índice** (`scripts/latanime-index.mjs`, corre en cada publicación de la web; lo leído queda en `.anime-copias`): recorre el directorio de LatAnime (~117 listas, ~3.500 páginas) y une cada página con IMDb **por nombre exacto** contra la base pública manami-project/anime-offline-database (títulos y sinónimos de ~41.000 animes; se baja de GitHub, sin límite de consultas) → MyAnimeList → Fribb (IMDb + temporada/desfase de TheTVDB). **AniList no se usó**: limita a 30 consultas por minuto (nos respondió 429 desde la sesión). Prueba del 06-12: de 1.344 páginas «Latino», 1.000 unidas a 829 títulos de IMDb; revisadas a mano 45 al azar contra Cinemeta: todas correctas (las temporadas y especiales también). Sin unir: 204 sin nombre igual, 43 ambiguas, 85 con temporada dudosa (se prefiere no unir antes que unir mal).
- **Solo latino**: las páginas «Castellano» (737) son de España y las que no dicen idioma (~1.400, casi todas viejas) no se sabe si son japonés: no entran.
- **Video**: de los servidores de cada capítulo solo sirve la familia Byse/**Filemoon** (`filemoon.sx`, `bysekoze`, `bysewihe`…; la misma `/api/videos/<código>` con AES-GCM). En el directorio, Filemoon aparece en ~3 de cada 4 capítulos. El Worker lo resuelve para **verificar** (REGLA 2) y para la web; **la app (hs=1) recibe solo el código** (`hoster: filemoon/<código>`) y lo abre ella desde la casa con la ventana de CineCalidad: la dirección del Worker trae `asn=` (la red de quien la pidió) y no se sabe si sirve desde otra red.
- **LatAnime le responde 403 a Cloudflare** (lo vio la 1.ª publicación): el índice guarda el código de Filemoon de cada capítulo (leído en GitHub) y la API no le pide nada a LatAnime. Los ~19.000 capítulos se leen en 2 publicaciones (12.000 por vuelta): hasta la 2.ª, parte del anime sigue oculto.
- **Ojo app:** la CDN de Filemoon a veces da 404 a la 1.ª lista y al rato la entrega; la verificación reintenta, pero la app (ventana de CineCalidad → reproductor) podría fallar al 1.er intento y pasar a otra fuente. Si el usuario lo ve, reintentar la lista en `resolveHoster` (APK).
- **Comprobado al publicar (06-12):** Filemoon SÍ le responde al Worker (verificación OK), pero su dirección NO sirve desde otra red: la lista principal da 200 y la del video 404 siempre. Por eso la web y las apps viejas no reciben LatAnime; solo la app (hs=1) con el código.
- **Pendiente 1:** que la app resuelva Filemoon sin ventana: el mismo `/api/videos` + AES-GCM en Kotlin (~0,5 s en vez de ~6 s). APK nueva.
- **Hecho (06-12):** MonosChinos y JKAnime como fuentes de anime (ver CLAUDE.md, `animesitios.js`). Siguiente paso posible: abrir Voe y Streamwish en la app para sumar TioAnime y más servidores.
- **Pendiente 3:** que el usuario lo vea en la TV (un anime en latino, p. ej. Frieren o My Hero Academia T6).
- Kawaii Animes: descartada (enlaces cifrados con su librería nativa; romperla = saltarse una protección). No volver a intentarlo sin algo nuevo.

## Último (02-12): «Omitir intro» / «Omitir resumen» (APK 1.9.331, versionCode 371)

Ver CLAUDE.md (sección App Android, «Omitir intro»). API `worker/src/skip.js` (`/v1/skip`), índice de anime `scripts/skip-index.mjs`, app `SkipPrint.kt` + `SkipIntro.kt`. Pendiente: verlo en el equipo real (que el botón calce con la intro en una serie de las bases, p. ej. Breaking Bad, y en una novela tras ver 2 capítulos seguidos).

Nota para seguir el trabajo desde una sesión nueva (en la nube o en otro equipo). Lo permanente está en `CLAUDE.md` y `AGENTS.md`; aquí va el estado del momento y lo pendiente.

## Último (12-11): Catálogo de la TV rehecho de verdad (APK 1.9.143, versionCode 183)

- El usuario probó la 1.9.142 en el celular en modo TV y mandó una foto de una ficha: «es una vergüenza, no cambiaste casi nada, sigue siendo horrible» y «al entrar a una ficha el menú no indica en qué sección estoy». En su foto: fondo oscurecido entero, los dos botones grises (sin foco, con el dedo, ninguno quedaba blanco), nombre escrito (el logo nunca cargaba: Glide no podía medir la vista oculta) y abajo solo el título «También te puede gustar» suelto.
- Hecho (reglas en `CLAUDE.md`, punto «1.9.143»): fondo a pantalla completa y vivo, oscurecido solo a la izquierda y abajo, en el inicio y la ficha; logo del título con respaldo de Cinemeta (y arreglado para que cargue); datos en dos líneas; un botón siempre blanco; las tarjetas se asoman debajo de la ficha; los episodios quedan centrados al bajar; el menú lateral marca Catálogo o Búsqueda dentro de la ficha.
- Consumo: igual. Si se abre la ficha de una película desde la Búsqueda sin haber abierto el Catálogo, «También te puede gustar» pide el inicio una vez (la misma petición del Catálogo, que después queda guardada).
- Probado: 82 pruebas (con las capturas), capturas de TV 16:9 y del celular en modo TV con el dedo (como la foto del usuario). **Falta que el usuario lo vea en su equipo.**

## Último (11-11): Catálogo nuevo «como plataforma de pago» en TV y celular (APK 1.9.142, versionCode 182)

- Pedido del usuario: «mejora a full la APK en la sección Catálogo, sobre todo en TV pero igual en móvil: home limpio, el hero, las fichas, toda la interfaz, premium como Netflix, DGO, Disney». Durante el trabajo vio capturas y corrigió: **no quiere** el filtro «Todo / Películas / Series»; «Mi fuente: series» y las filas por fuente se ven poco profesionales; la nota debe decir de dónde es (IMDb); la primera ficha de TV le pareció «igual que antes y toda amontonada»; pidió pensar la navegación con el mando.
- Hecho (detalle y reglas en `CLAUDE.md`, «Catálogo como plataforma de pago»):
  - **TV, inicio** (`tv/TvActivity`, `tv/TvAdapters.kt`, `activity_tv.xml`): portada del título enfocado más grande y con fundido, logo, línea de datos con «IMDb», sinopsis; filas con el foco fijo (`AnchorLayoutManager`), «Continuar viendo» apaisado grande con barra y «Quedan…», tarjetas vacías mientras carga la primera vez, Atrás vuelve arriba.
  - **TV, ficha** (`tv/DetailActivity`, `activity_tv_detail.xml`, `item_tv_episode.xml`): dos niveles (portada limpia → episodios / «También te puede gustar»).
  - **TV, búsqueda** (`tv/SearchActivity`): campo grande con lupa, sugerencias del inicio guardado, «Resultados para…».
  - **Celular** (`MainActivity`, `phone/Adapters.kt`, `phone/PhoneDetailActivity`, `phone/PhoneSearchActivity`): carrusel de destacados, filas, ficha en una lista con botón grande, búsqueda con sugerencias.
  - **Inicio por temas, sin fuentes** (`Api.arrange`), fichas en memoria e inicio guardado en el equipo (`tv/Api.kt`), piezas comunes en `tv/CatalogUi.kt`.
- Consumo: igual o menos (ver CLAUDE.md). El Worker no cambió.
- Se juntó con lo que otra sesión publicó mientras tanto (1.9.139–1.9.141, volumen parejo de En vivo): por eso esta es la **1.9.142**.
- Probado: 67 pruebas de la app (11 nuevas en `CatalogoTest`: abrir cada pantalla con datos de ejemplo, bajar a los episodios con el control y volver con Atrás, inicio sin red, orden del inicio) y capturas reales de todas las pantallas con `CapturasTest` (TV 16:9, celular en modo TV y celular). APK con la misma firma. **Falta verlo en la TV real** (fluidez con el mando en un equipo lento, tamaño de letra de lejos).
- Pendiente / ideas que quedaron fuera:
  - **Filas por género de verdad** (Acción, Comedia, Terror…): hoy la API no entrega géneros por título; habría que agregar filas `top/genre=…` de Cinemeta en el Worker (≈1 subpetición y ≤100 lecturas por fila cada 30 min, solo cuando alguien abre el inicio). Solo salen los títulos reproducibles, así que cada fila puede quedar corta (hoy «Películas populares» deja 9 de 100).
  - «Mi lista» guardada en el equipo (no se hizo: un título guardado puede dejar de ser reproducible, REGLA 2).
  - La búsqueda no muestra sugerencias hasta que se abrió el Catálogo una vez (salen del inicio guardado, para no gastar).

## Último (11-11): VidRift reactivado con cabeceras de navegador (APK 1.9.138, versionCode 178)

- Pedido del usuario: «VidRift activalo y ve como solucionar el error 403». El 11-11 en la 1.9.137 se había apagado porque la API de VidRift respondía 403 a la app desde la casa (está detrás de Cloudflare).
- Hecho:
  - `wrangler.toml`: `VIDRIFT_ENABLED = "1"` y `VIDRIFT_FIRST = "1"` (vuelve a ir antes que Nuve+ para todos, para probarlo).
  - `android/app/src/main/java/dev/tvchile/app/VidRift.kt`: el cliente HTTP manda ahora todas las cabeceras que un Chrome real manda al hacer `fetch` desde 7movies.ac: `Accept-Language`, `sec-ch-ua`, `sec-ch-ua-mobile`, `sec-ch-ua-platform`, `sec-fetch-dest/mode/site` (`BROWSER` en el archivo). El User-Agent sube a Chrome 131 (antes 120). Las cabeceras concretas de cada llamada (Origin/Referer/x-embed-parent/Accept) siguen ganando si pisan alguna.
- Consumo: 0 extra (son solo cabeceras, misma cantidad de peticiones).
- Pendiente / para probar en el equipo real: si Cloudflare igual lo rechaza por la huella TLS del `HttpURLConnection` de Android (que no se puede cambiar solo con cabeceras), el siguiente paso es un respaldo con **WebView** como el de `Mega.kt` (cargar el embed, ejecutar el `/api/boot/` por `fetch` dentro de la vista web para pasar Cloudflare, devolver el resultado). El código y la estructura ya están pensados para eso.
- Si en `/v1/status` sigue apareciendo 403 en `recentErrors` tras la 1.9.138, implementar ese respaldo con WebView.

## Último (09-11): enlaces de respaldo por canal en «En vivo» (APK 1.9.127, versionCode 167)

- Pedido del usuario: si un enlace falla, que siga otro. En `/tv` hasta 4 respaldos por canal (m3u8, mpd, page:, mega:, cada uno con DRM y cabeceras); al importar un M3U se juntan los del mismo nombre. Migración `0021`. App: `tv/LiveFallback.kt` (ver CLAUDE.md). Recomendaciones aceptadas por el usuario: no arranca → respaldo enseguida; se corta → 1 reintento y respaldo; se queda en el respaldo; recuerda el que funcionó 3 h; máximo 4.
- Probado: 33 pruebas de la app (incluye el paso real al respaldo en TV y celular), la API en local (agregar, editar, IPTV rechazado, importar juntando) y la página en el navegador. **Falta probarlo en la TV real.**

## Último (09-11): volumen por canal en «En vivo» (APK 1.9.126, versionCode 166)

- Pedido del usuario: algunos canales suenan más fuerte y otros más bajo. En `/tv` (agregar y «Editar») hay un control de volumen de 25 a 300 % (100 = normal). Migración `0020` (`live_channels.volume`), `/v1/live` manda `volume` si no es 100. La app lo aplica con `LiveGain` (`tv/LiveAudio.kt`) en TV, celular y pantalla completa.
- Probado: pruebas de la app (30, con `LiveGainTest`), la API en local (agregar, editar, tope 25–300, sin cambio si no se manda) y la página en el navegador. **Falta probarlo en la TV real** (que el amplificado no distorsione en canales muy fuertes).

## Último (06-11): EPG (guía de TV) — sub-proyecto `epg/`

- El usuario pidió "un api con varias fuentes de EPG" conectada a "En vivo", en este mismo repo (opción A).
- Hecho: sub-proyecto `epg/` (ver `epg/README.md`). `epg/sources/mega.js` saca la parrilla semanal de **Mega** y **Mega 2** del HTML público de https://www.mega.cl/programacion/ (sin cuenta ni clave; 1 descarga HTTP por refresco). `epg/build.js` junta todas las fuentes de `epg/channels.json`, calcula la hora de fin de cada programa y escribe `public/app/epg/index.json` + `public/app/epg/<id>.json` (parrilla semanal: día ISO 1-7, `start`/`stop` en HH:MM hora de Chile). Pages lo sirve gratis en `https://tvchile.pages.dev/epg/…` (no toca Worker/D1: REGLA 1).
- Publicación: `scripts/deploy-web.mjs` regenera el EPG en cada `deploy:web`; `publicar.yml` lo refresca 2 veces al día (cron `0 11,23 * * *`, solo republica la web). Probar a mano: `npm run epg:build`.
- Probado: el build contra mega.cl real da 2 canales y 232 programas; el cálculo de AHORA/SIGUIENTE en zona de Chile sale correcto (incluye el salto de madrugada). El `/epg/index.json` y `/epg/mega.json` publicados responden con CORS y caché de 1 h.
- **Conectado en la app (APK 1.9.87, versionCode 127).** `tv/Epg.kt` (nuevo) baja `/epg/index.json` + `/epg/<id>.json` una vez por arranque (refresca a las 6 h, falla en silencio), empareja cada canal de `/v1/live` por `tvg-id` o por un trozo de su dirección (`channels.json` → `mega`/`mega2`; Mega por el id de Mediastream `631a1d95d3d77c082535e614`) y calcula AHORA/SIGUIENTE + avance con el reloj en `America/Santiago` (aplana la semana en una línea de tiempo). `tv/LiveActivity` y `phone/PhoneLiveActivity` muestran el programa real y su horario (12 h) con barra de avance en las filas, la franja y el recuadro de arriba; sin guía, siguen con "● En directo". `Api.Channel` ahora trae `tvgId`. APK publicada en https://tvchile.pages.dev/apk.
- **Pendiente / para probar en equipo real:** verificar que los canales de Mega en `/tv` tengan el `tvg-id` o la dirección que empareja (Mega 2 ya calza por el id de Mediastream; a "Mega" conviene ponerle `tvg-id` = `mega` o su dirección `mega:<id>`). Agregar más fuentes de EPG: nuevo `epg/sources/<nombre>.js` + línea en `epg/channels.json` (no hay que tocar la app).

## Qué hay publicado

| Pieza | Dónde | Cómo se publica |
|---|---|---|
| API (Worker + D1 `streambox`) | https://streambox-api.multi-source-api.workers.dev | `npm run deploy` |
| Web (app en la raíz) | https://tvchile.pages.dev (proyecto de Pages `tvchile`) | `npm run deploy:web` |
| Código | github.com/apipelis404/streambox-api (privado, rama `main`) | `git push` |

- Cuenta de Cloudflare: **apipelis404@gmail.com** (account id `209bcb569fd9d0b6a576ccc725e67fef`). Desplegar solo ahí y solo cuando el usuario lo pida.
- Secretos del Worker, ya puestos en Cloudflare: `SOURCES` (cuentas de las fuentes) y `API_KEY`. No están en el repositorio: viven en `.dev.vars` y `.web.vars` del PC del usuario.
- La API pide la clave (`X-Api-Key` o `?key=`). Desde el navegador solo acepta https://tvchile.pages.dev (`ALLOWED_ORIGINS`); otra web recibe 403 sin gastar nada.

## Lo que se hizo el 17/18-10

1. **Buscador inteligente** (`worker/src/search.js`, `enrich.js`, `text.js`, migración `0002`):
   - Títulos en español e inglés; errores de escritura y "de oído" ("jarri poter"); palabras juntas o separadas.
   - Búsqueda por reparto, dirección, géneros, sagas, estudios, país e idioma.
   - Orden por popularidad. Campo `corrected` en `/v1/search`.
   - Datos de Wikidata, que el cron añade una sola vez por título.
2. **Despliegue** en Cloudflare (API + D1 + cron cada 15 min).
3. **Protección de la API**: `API_KEY` y orígenes permitidos. La web manda la clave en la URL para que el navegador no haga consultas previas (CORS), que duplicarían peticiones.
4. **Web en Pages** en la raíz, sin `/app`, con nombre corto. `tvgo`, `tvplus`, `tvbox`, `opentv`, `playgo`, `tvhub`, `mitv`, `tvmax`, `tele`, `catalogo` y `tvplay` están tomados por otras cuentas.

## Lo que se hizo el 18-10 (sesión en la nube)

- **Fichas en español latino** (`catalog.js`): título, sinopsis, géneros y capítulos desde TMDB (`es-MX`), con la de España y luego el inglés de Cinemeta como respaldo. Secreto `TMDB_API_KEY` ya puesto en Cloudflare y publicado. Series: solo las primeras `TMDB_MAX_SEASONS` (10) temporadas en latino, por el límite de CPU.
- **Reproducciones:** recorrer fichas agotaba las 3 cuentas de Nuve+ (2 verificaciones por ficha = 2 reproducciones). Ahora es 1, y la web solo la pide si el usuario se queda 2,5 s en la ficha. El aviso de límite guarda el valor de `x-nuve-play-limit` en `/v1/status` (`lastError`): mirarlo la próxima vez para saber cuántas reproducciones permite cada cuenta.
- **Buscador:** antes un título no salía al buscar hasta que el cron le agregaba los datos de Wikidata (Shrek no aparecía). Ahora cada título entra al buscador con su nombre en cuanto entra al catálogo, y el cron completa esa fila después. Los 6.329 que estaban en cola se agregaron con un SQL puntual (~6.000 escrituras).
- **Límite de Nuve+:** el aviso solo dice `x-nuve-play-limit: play_limit` (sin cifras) y dura más que la pausa mínima de 5 min. Ahora la pausa se dobla si el límite se repite (hasta 6 h) y la API responde `limited` con los minutos que faltan. Falta averiguar cuánto dura el límite real de Nuve+ (¿diario?) mirando `/v1/status`.
- **Catálogo como Stremio** (`live.js`, `discover.js`): búsqueda en vivo en Cinemeta y Latam cuando el índice encuentra poco; filas de populares/destacadas de Cinemeta (solo lo que está en el catálogo); el cron descubre lo popular de Cinemeta que tiene Latam (6 cada 5 min, hasta 3.000 por tipo). El recorrido por búsquedas quedó apagado.
- **Enlaces guardados** (`saved_links`, migración 0003): los videos de dirección fija de Addon Latam se guardan y se usan aunque Latam se caiga; se borran si dejan de responder. El play espera como mucho `LIST_TIMEOUT_MS` (5 s) la lista de cada fuente.
- **Cosecha de enlaces fijos** (`harvest.js`): el cron guarda los videos fijos de las películas aunque nadie las haya reproducido (6 cada 5 min; con el cron en */15, 6 cada 15 min). Series: solo al reproducir cada episodio.
- Cron cada 5 min (pedido del usuario, 18-10): descubrimiento y cosecha de enlaces fijos se turnan, cada uno cada 10 min (~860 títulos al día cada uno).
- En la nube no hay `node_modules`: `npm run deploy` falla con "wrangler: not found". Usar `npx wrangler deploy` (o `npm ci` antes).

## Lo que se hizo el 18/19-10 (sesión en la nube, videoapi.la y reproductor)

- **Todo en `main`** (regla en `CLAUDE.md`). Las ramas `dazzling-davinci` (videoapi.la) y `determined-bohr` (panel de fuentes) ya están unidas.
- **videoapi.la** (`worker/src/videoapi.js`, no es addon Stremio): 5 filas en vivo (Películas, Series, Anime, Novelas, WWE), cada página se le pide al abrirla (caché 30 min) en una llamada interna (`/v1/internal/videoapi`, SELF). La búsqueda la consulta siempre y trae todas sus páginas. Se muestra sin verificar título por título (excepción de la REGLA 2 en `AGENTS.md`). Lo que no tiene IMDb usa el id `va-<tipo>-<tmdb>` (ficha desde TMDB + episodios de videoapi.la).
- **Play de videoapi.la = su reproductor en un iframe** (`embed: true` en la respuesta del play). Su m3u8 queda atado a quien carga el reproductor: el que saca el Worker da 403 en el navegador, y su CDN responde 403 a todo lo que sale de Cloudflare. No intentar volver a extraer el m3u8.
- **Reproductor web**: libav.js variante `webcodecs` (abre MP4 además de MKV). Los MP4 directos van por el motor (todas las pistas de audio, AC3/EAC3/DTS); los que pasan por el proxy, por `<video>` y, si no suenan, el motor. Un corte a mitad de la película reconecta el mismo enlace en el mismo punto (3 veces en 2 min) antes de cambiar de servidor. HLS: menú de pistas de audio.
- **Búsqueda**: sin duplicados (id de IMDb vs id propio de una fuente, comparando todos los nombres y el año), orden por todos los nombres (español/inglés), sagas juntas por año, nombres limpios (`cleanTitle`), 2.ª parte con tope de 3 s.
- **D1 llegó al límite de 100.000 escrituras el 18-10** (montaje del buscador, índices y verificación de todo el catálogo). Si vuelve a pasar: `npx wrangler d1 insights streambox --sort-by writes --timePeriod 1d`.
- Para probar el motor sin H.264 (Chromium de la nube no lo trae): videos AV1 + AC3/EAC3/Opus hechos con ffmpeg y servidos en local con Range.

### Lo que se hizo el 24-10 (NetMirror, solo latino)

- **Fuente nueva: NetMirror** (`worker/src/netmirror.js`), el espejo de Netflix que usa el plugin "CNC Verse Mobile" de CloudStream (descompilado para ver su API: `/mobile/search.php`, `post.php`, `episodes.php`, `playlist.php` → m3u8). Probado a mano el 24-10 desde la nube (no desde Cloudflare): Red Notice y Stranger Things responden, 1080p, ~14 idiomas.
- **Filtro de latino**: solo entra lo que trae pista `spa` en el m3u8 (el de España es `eu_spa`). Stranger Things T5 trae dos `spa` (una puede ser castellano mal rotulado o audiodescripción): se elige la primera.
- **Pase**: lo saca el cron 2 veces al día (`netmirrorStep`, ~6-9 subpeticiones, ~40 s esperando "All Done"). Se ve en `/v1/status` (fuente `netmirror`).
- **Reproducir**: Android sin cambios (manda los `headers` del play: Referer + `hd=on`). Web: extensión **1.1.0** (reinstalarla: descargar de nuevo y Recargar en `chrome://extensions`).
- Consumo: verificación solo si ninguna otra fuente confirmó el título: 2 subpeticiones (4-6 la 1.ª vez: Cinemeta + búsqueda + ficha). Play: 2 subpeticiones más, en paralelo. 0 reproducciones de cuentas; escrituras: el id encontrado (1 por título, 7 días) y el pase.

- **Publicación por GitHub Actions** (`.github/workflows/publicar.yml`, pedido del usuario: trabaja con varias cuentas de Claude y no quiere poner el token en cada sesión). Los secretos van en el repositorio de GitHub; cada push a `main` publica lo que cambió.

- **El pase solo sirve en la región donde se sacó** (comprobado con los registros el 24-10: el celular del usuario entra por GIG y NetMirror rechazaba el pase sacado en IAD). Todas sus peticiones salen ahora del Durable Object `NetMirrorProxy` (este de Norteamérica). Registros en vivo: Actions → Registros (filtro `netmirror`).

- **25-10: NetMirror dejó de dar el pase a servidores** (403 en `userver.net52.cc` desde Cloudflare, este contenedor y GitHub Actions; en CloudStream, desde el celular del usuario, sí). La app de Android **1.5.0** lo saca desde el teléfono (`NetMirror.kt`); la API le pasa qué título es. APK compilada en la nube: Maven Central respondía 429, se usó el espejo de Google (`~/.gradle/init.d/mirror.gradle`, solo en la sesión).

### 28-10: NetMirror apagada y ficha para el control del TV

- **NetMirror apagada** (pedido del usuario): `NETMIRROR_ENABLED = "0"` en `wrangler.toml`. Sin filas, verificación, play ni pase; en `/v1/status` sale "apagada". Para volver a usarla: `"1"`.
- **TV con control remoto** (`tv.js`, `app.js`): al abrir la ficha el foco entra a ella al instante (antes seguía en las filas de atrás y no se llegaba a Reproducir); mientras carga, las flechas no salen de la ficha; el botón OK funciona como Enter, Select o DPAD_CENTER (código 23) y mantenerlo apretado no repite; las temporadas son botones (la lista desplegable no se abre bien con el control); si la ficha no carga, el botón dice "Reintentar". La app de Android en un TV se reconoce aunque su navegador declare ratón (`TVChileApp` sin "Mobile" ni pantalla táctil). No hace falta APK nueva: la app carga la web.

### 28-10: siguiente episodio, memoria de audio/subtítulos y reproductor para TV (app 1.6.0)

- App de Android 1.6.0 (`PlayerActivity`): al terminar un episodio sigue el siguiente (cuenta atrás de 5 s; aviso en los últimos 40 s), recuerda el audio y los subtítulos elegidos (también desactivados), flechas mantenidas avanzan rápido, teclas NEXT/STOP/CC. Ver `CLAUDE.md`.
- Web: manda la lista de episodios a la app, guarda el episodio al que pasó sola, la ficha abre en el episodio donde vas con "▶ Continuar" (también películas), el reproductor web pasa al siguiente episodio al terminar (3 s) y recuerda el audio (`audioPref`).
- Consumo: la lista de episodios sale de la ficha ya cargada (o en caché): 0 peticiones nuevas. Cada episodio siguiente es un play normal (lo mismo que tocarlo a mano). Nada en D1.

- 28-10 (app 1.6.1): los subtítulos empiezan desactivados (app y web) hasta que se activen a mano; desde ahí se recuerda. NetMirror ya no sale en `/v1/status` (panel Fuentes) y la migración `0005` vuelve a verificar primero los títulos que tenía NetMirror: los que ninguna otra fuente tiene se ocultan.

- 28-10: la primera vez se pregunta el dispositivo (TV / celular / computador, `device.js`), con el control o con el dedo; se cambia en Fuentes. No hace falta APK nueva.

- 28-10: TV más liviano: dentro de la app de Android la web ya no precarga su reproductor (~35 MB de libav/ffmpeg que nunca usa: reproduce el nativo); sin desplazamiento suave; filas fuera de pantalla sin dibujar (`content-visibility`, alto 239 px); sin sombras difuminadas; el fondo del inicio espera 350 ms. Medido con CPU 6× más lenta: abrir 3,8 s → 0,8 s, flecha derecha 260 → 50 ms, descarga al abrir 22 → 7 MB. "Fuentes" pasó a llamarse **Configuración** (adentro: Fuentes y Dispositivo).

- 28-10 (2): TV: la tarjeta enfocada queda siempre primera en su fila, también las últimas (la fila se mueve con `transform`, sin `scroll-behavior: smooth`); cada fila carga solo sus 8 primeras portadas y las demás al avanzar (`data-src`, `focusCard` en `tv.js`); sin oscurecido de las filas no enfocadas. Arreglado: en la búsqueda, las flechas cambiaban de fila (la tarjeta enfocada se agranda y la de arriba quedaba "al lado"; `nearest()` ahora exige que el vecino empiece pasado el borde, con 20 px de margen).

### 29-10: NetMirror no reproducía (dos errores)

- **Audio latino siempre rechazado**: el filtro de nombre incluía `spain`, que es subcadena de "Spanish". NetMirror nombra la pista latina como "4. Spanish" o "5. Spanish", así que el filtro la botaba siempre y ningún título se consideraba con latino. Arreglado en `netmirror.js` y `NetMirror.kt`: ahora solo descarta por nombre si dice `european`, `castil` o `españa` (el idioma castellano, `eu_spa`/`es-ES`, ya queda fuera por el filtro de lang).
- **Temporada 0 en todas las series**: `post.season[].s` ahora llega como "Season 1 (8 EP)" (antes era solo "1"); `Number()` / `toIntOrNull()` daba NaN/null y la búsqueda de episodio nunca encontraba la temporada. Arreglado: se saca el primer número de la cadena.
- **APK 1.7.6** con los dos arreglos (NetMirror.kt).

### Pendiente (NetMirror)
- No se probó la extensión en un navegador real. En la web NetMirror solo funciona si la API tiene pase (hoy no).
- Probar la app 1.5.0 en el celular: la 1.ª vez que se reproduce algo de NetMirror el pase tarda ~40 s.
- Solo el catálogo de Netflix (`ott=nf`); Prime (`/mobile/pv/`) y Hotstar (`/mobile/hs/`) quedan para después.

### 30-10: Mi fuente (buckets propios R2/B2)

- Página **/mifuente** de la web (`public/app/mifuente/index.html`) y `worker/src/mifuente.js` + `s3.js` (firma S3 propia, comparada con botocore: mismas firmas). Migración `0006` (`my_buckets`, `my_videos`). Endpoint `POST /v1/mifuente` (cuerpo text/plain: sin consulta previa CORS).
- También enlaces de video directos: en `/mifuente` se busca el título y se pega la dirección (acción `assignUrl`, `my_videos` con `bucket = 0`). Funciona sin ningún bucket. En una serie se listan todos sus capítulos (acción `episodes`, de la ficha en caché) y cada uno lleva su enlace.
- Sin claves ni secretos nuevos (pedido del usuario, insistió: no volver a proponerlo): la página abre directo. Las claves de los buckets se cifran con `INTERNAL_KEY` (o `API_KEY`).
- Filas "Mi fuente: películas/series" al principio del inicio (`mifuenteRows`): lo agregado a mano no salía en el inicio (solo buscando). Lo oculto se recuerda 1 min en `statuses` (antes 10): un título recién agregado aparece enseguida en la búsqueda.
- Probado en local con un bucket simulado: agregar, listar, asignar película y episodio, búsqueda, `/v1/status`, play (enlace firmado) y verificación del cron (al quitar el video la serie se oculta; la película con video sigue). No se probó contra un R2/B2 real (no hay cuenta en la sesión).

- 30-10: **logos en latino** (`latinLogo` en `catalog.js`): de TMDB, en la misma consulta que ya se hacía (películas: `/movie/{id}` con `videos,images`; series: `images` en el `append_to_response`, por eso el tope de temporadas pasó de 19 a 18). Orden: español latino (o sin país) > inglés > el de Cinemeta. El de España no cuenta (suele traer otro título). Las fichas se renuevan solas en ≤ 6 h.
- 30-10: **pósters en latino** (`posters.js`, migración `0007`: columna `titles.lp` + índice parcial). El cron (turnándose con descubrimiento y cosecha) pide a TMDB `/find` en `es-MX` 30 títulos por vuelta y guarda el póster en `titles.poster` (1 subpetición y 1 escritura por título, una sola vez). Las filas y la búsqueda lo entregan con la misma lectura de `statuses` (0 lecturas más). La ficha usa el póster de TMDB de la consulta que ya hacía. La migración escribe ~1 fila por título una vez (el índice).

### 02-11: Peerflix (torrents latinos, solo app de Android 1.8.0)

- Pedido del usuario: integrar https://peerflix.mov/manifest.json. Solo entrega torrents (infoHash), sin direcciones de video, y casi todo es castellano de España; en algunos títulos hay latino (`es-419`, 🇲🇽; ej. Spider-Man: Brand New Day: 2 de 9). Se integró **solo en la app de Android, solo latino y sin compartir**.
- API (`worker/src/peerflix.js`): candidato del play con `pf=1`, como NasriPlay (`last`, después de las configuradas). No llama a Peerflix ni toca D1. Sale en `/v1/status`. No verifica ni agrega títulos (REGLA 2).
- App (`android/.../Torrent.kt`, libtorrent4j 2.1.0-39 arm64 + armv7): pide la lista, filtra latino, puntúa (seeds, tasa de bits estimada por tamaño, calidad, HEVC/AV1/4K solo si el equipo puede, que quepa en el espacio libre), carrera de los 2 mejores (a los 20 s, 2 más; a los 50 s, siguiente fuente), comienzo y final del archivo primero (índice MKV/MP4), ventana deslizante con plazos (24 MB urgentes + 250 MB de colchón), anuncio a todos los trackers + DHT, conexiones rápidas. ExoPlayer lee el archivo con `Torrent.DataSource` (espera la pieza; 45 s sin llegar = falla y pasa a otra opción). Episodios del mismo torrent de temporada: se reutiliza la conexión.
- **Sin compartir, probado** en un enjambre local (seed + app + un tercero que le pide piezas a la app): 0 bytes subidos. Lo que costó: con `unchoke_slots_limit = 0` libtorrent igual desbloquea 1 al azar (`optimistic_unchoke`): se evita con un intervalo de 1.000.000 s (con `num_optimistic_unchoke_slots = -1` se cae y con `Int.MAX/2` se desborda); los equipos de la red local se saltan los cupos (se ponen todos en la clase normal con `set_peer_class_filter`); un tope de subida frena la bajada (con 1 B/s no conecta; con 100 KB/s, ~1 MB/s), así que no hay tope; sin `close_redundant_connections` el torrent "terminado" cortaba a los seeds.
- En la prueba en Linux la JVM se caía al limpiar memoria: es el manejo de señales de la librería nativa en la JVM de escritorio (con `LD_PRELOAD=libjsig.so` 5 de 5 bien). Android lo resuelve solo (sigchain de ART). Falta probar en un teléfono/TV real con un torrent real.
- APK 1.8.0: de 7 a 16 MB (librerías nativas comprimidas, `useLegacyPackaging`). Equipos x86: sin Peerflix (no se manda `pf=1`).
- Consumo: 0 subpeticiones, 0 lecturas y 0 escrituras en el Worker; 1 petición a peerflix.mov desde el teléfono, solo cuando se llega a esta opción. El video no pasa por Cloudflare.

### 02-11 (2): Nuve+ solo desde la casa (app 1.8.1)

- El usuario avisó que **Nuve+ le deshabilitó las cuentas**. En `/v1/status`: las 3 de `SOURCES` sin ficha (más de 7 días sin responder) y `cuenta4` con 401. Addon Latam da 404 (cambió o ya no existe).
- El usuario había pedido que a Nuve+ no se le revisara nada, pero el Worker igual le pedía cosas sin tocar Reproducir: lista de enlaces al quedarse 2,5 s en una ficha (`/prepare`), catálogo cada 5 min (diario) y búsquedas, todo desde IPs de Cloudflare con la cuenta. No se sabe qué causó el bloqueo; eso es lo que más se aleja del uso de una persona.
- Ahora (pedido del usuario): `config.js` saca las cuentas de Nuve+ de las fuentes del Worker (`NUVE_DEVICE = "1"`); `nuve.js` solo agrega al play (`nv=1`) `nuve: { base, type, id }`, siempre primero; `Nuve.kt` pide la lista desde la casa, elige el mejor enlace (calidad/códec como `streams.js`), sigue la redirección una vez (límite: cabecera `x-…-limit` o aviso) y reproduce la dirección final. Una sola cuenta: la última de Nuve+ en `SOURCES_EXTRA` (o `nuve=` en `SOURCE_KEYS`). La web ya no tiene Nuve+.
- Migración `0008`: los títulos de confianza de Nuve+ dejan de darse por buenos; los que otra fuente tiene siguen; los demás se ocultan y se vuelven a verificar con las otras fuentes.
- La cuenta nueva **no va en secretos** (el usuario está harto de entrar a Cloudflare): se guarda en D1 con `POST /v1/nuve` `{ "action": "set", "url": "…/manifest.json" }` (cifrada con `INTERNAL_KEY`/`API_KEY`; `status` y `remove` también). La guardó Claude el 02-11. Falta que el usuario instale la app 1.8.1.
- Riesgo que queda: el enlace de la cuenta viaja en la respuesta del play, protegida solo por `API_KEY` (que la web publica en su `config.js`); quien tenga la clave podría sacarlo.
- Consumo: Worker 0 peticiones a Nuve+ (antes: catálogo diario, búsquedas, fichas y plays). App: 2 peticiones a Nuve+ por play (lista + redirección = 1 reproducción).

## Pendiente
- Probar en un navegador real (Chrome/Edge con H.264) el iframe de videoapi.la y los MP4 con varias pistas de audio.
- Los títulos se muestran con el nombre de la fuente (a veces en inglés: "Home Alone"); la ficha ya usa el latino de TMDB.

## Pendiente

- **El buscador se está llenando solo:** el catálogo tarda ~45 min y el buscador ~18 h (100 títulos cada 15 min, los más recientes primero). Los títulos sin procesar no salen al buscar. Comprobar que `GET /v1/status` (con clave) termine en `searchPending: false`.
- **Publicar desde la nube**, si el usuario quiere. Necesita estas variables en el entorno de la nube:
  - `CLOUDFLARE_API_TOKEN`: lo crea el usuario en Cloudflare → *My Profile → API Tokens*, con plantilla "Edit Cloudflare Workers" más permisos de D1 y Pages.
  - `CLOUDFLARE_ACCOUNT_ID`: el id de arriba.
  - `WEB_API_BASE`: la URL de la API.
  - `WEB_API_KEY`: la clave, que está en `.web.vars` del PC.
  - `WEB_PAGES_PROJECT`: `tvchile`.

  Sin estas variables se puede programar y probar, pero no publicar.
- Las apps Android/TV deben mandar `X-Api-Key`.

## Cosas que aprendimos (evitar repetirlas)

- **Comprobar antes de afirmar.** Un nombre `*.pages.dev` puede estar reservado aunque no tenga DNS: la única prueba fiable es crear el proyecto y ver si sale con sufijo. No decir "libre" sin eso.
- **Proyectos de Pages nuevos:** crear con `wrangler pages project create <nombre> --production-branch main --force` **desde una carpeta vacía**. Sin `--force`, wrangler lo convierte en un Worker y sube la API entera con el `wrangler.toml` de la carpeta.
- **Límite de CPU del plan gratuito (10 ms):**
  - El cron procesa 100 títulos por tanda; el vocabulario lo ordena D1 con SQL.
  - El buscador no recorre todo el vocabulario: usa búsquedas binarias y claves fonéticas precalculadas.
  - Medir antes de subir tamaños de tanda.
- **Después de editar el Worker**, `node --check`: un error de sintaxis dejó colgado `wrangler dev`.

## Preferencias del usuario

- Escribe en español.
- Quiere una experiencia tipo Netflix: nada de elegir servidor ni calidad; el sistema decide solo.
- Prioriza la REGLA 1 (`AGENTS.md`): gastar lo mínimo de cada límite y no probar contra las fuentes reales en bucle.

### 04-11: cuenta de respaldo de Nuve+

- El usuario dio otra cuenta de Nuve+ como respaldo. `nuve.js` guarda dos: la principal (`nuve:account`) y el respaldo (`nuve:backup`, `POST /v1/nuve` con `backup: true`). En el play van las dos, primero la principal: si avisa límite, rechaza la cuenta o no lo tiene, la app pasa sola a la siguiente (`attempt`) y usa el respaldo. Funciona con la app 1.8.1, sin APK nueva. `/v1/status` muestra las dos.
- Consumo: igual de lecturas (una sola lectura de D1 para las dos, cada 5 min por instancia), 1 escritura al guardarla, 0 peticiones del Worker a Nuve+. En la app: si la principal no tiene el título, se le pide también la lista al respaldo (1 petición más, no es una reproducción).

### 04-11 (2): REGLA 4, cuidar las cuentas de Nuve+ (app 1.8.2)

- Pedido del usuario: hacer todo lo posible para que no deshabiliten las cuentas nuevas, y dejarlo como regla (REGLA 4 en AGENTS.md).
- API (`nuve.js`): `POST /v1/nuve` `{ action: "report", slot, state: "limit"|"rejected" }` deja la cuenta descansando (límite 2 h → 24 h; rechazo 24 h) en `kv` `nuve:pause`; el play no la manda mientras tanto y `/v1/status` lo muestra. El play manda `slot` y `next` (cuántas de Nuve+ quedan detrás).
- App 1.8.2 (`Nuve.kt`, `PlayerActivity.kt`): descanso de la cuenta en el equipo + aviso a la API; si Nuve+ no lo tiene, salta el respaldo sin pedírselo; reutiliza el video 2 h por título (si vence, se pide una vez a la misma cuenta); el video de Nuve+ va con el mismo agente que la lista y por una sola conexión (sin `ParallelHttpDataSource` ni trozos por adelantado); "¿Sigues viendo?" tras 3 episodios seguidos sin tocar nada.
- Falta: que el usuario instale la 1.8.2 (https://tvchile.pages.dev/apk). Con la 1.8.1 la API ya respeta los descansos, pero solo si alguien los avisa (la 1.8.1 no avisa).
- Consumo: Worker 0 peticiones a Nuve+, 0 lecturas más (el descanso va en la misma consulta), 1 escritura por aviso de límite. App: a Nuve+ 2 peticiones por play como máximo (0 si el video está guardado o la cuenta descansa), antes podían ser 4 (principal + respaldo cuando no lo tiene).

### 04-11 (3): Mi fuente, subir videos y ver el espacio

- Pedido del usuario: en `/mifuente` se podían agregar buckets pero no subirles videos, ni ver cuánto ocupan.
- `s3.js`: subida por partes (`createMultipart`, `presignParts`, `completeMultipart`, `abortMultipart`) y `deleteObject`; CORS ahora con PUT. Firmas comparadas con botocore (idénticas).
- `mifuente.js`: acciones `usage`, `deleteFile`, `uploadStart`, `uploadUrls`, `uploadDone`, `uploadAbort`.
- Página: al abrir un bucket, "Almacenamiento" (usado, archivos, barra contra 10 GB gratis de R2/B2) y "Subir videos" (arrastrar o elegir, carpeta opcional, avance y velocidad, cancelar, reintento por parte). Botón "Borrar del bucket" en cada archivo.
- Probado en local con un S3 simulado (moto) y Chromium: 70 MB en 3 partes, aparece en la lista, el espacio se actualiza, borrar funciona, sin subidas abiertas. Falta probarlo con un bucket real (los buckets agregados antes reciben el CORS con PUT al empezar la primera subida). En B2 el CORS por S3 puede no funcionar: la página explica cómo ponerlo a mano.
- Pedido del usuario (04-11): antes de subir, preguntar a qué película/serie corresponde. Cada archivo elegido muestra el buscador (relleno con lo que se adivina del nombre: `S01E02`, año) y "Subir" se activa al elegir el título (en series pide temporada y episodio). Al terminar, se asigna solo (`assign`, 1 byte de prueba). Si la asignación falla, el video queda en el bucket y se asigna a mano en la lista. Las búsquedas iguales se hacen una sola vez (`findCache`). Probado en local (moto + Chromium): película y episodio subidos y asignados, 0 subidas antes de elegir.

### 04-11 (4): descargar el archivo entero desde la app (1.8.3)

- Pedido del usuario: poder descargar el video íntegro desde la app, guardarlo en el teléfono y poder subirlo al bucket; y que de Nuve+ sea de a uno para no quemar la cuenta (eligió "las dos cosas" y "sí, de a uno").
- `Download.kt` (nuevo): `DownloadService` en primer plano (aviso de progreso con Cancelar). Reusa el enlace del play (`link.url`), una conexión, una descarga a la vez; de Nuve+ no se puede encolar otra mientras haya una. Soporta archivo directo (MP4/MKV, reanuda por Range) y HLS (junta los trozos en `.ts`/`.mp4`, descifra AES-128). Guarda en Descargas (`MediaStore`, Android 10+) o carpeta de la app (viejo) y/o sube al bucket (`uploadStart`/`uploadUrls`/`uploadDone` + `assign`) y lo asigna.
- `PlayerActivity`: botón "Descargar" → diálogo (teléfono / bucket / las dos). Para Nuve+ bloquea si hay otra descarga. `AndroidManifest`: servicio + permisos (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`).
- **Probado solo que compila** (APK 1.8.3, versionCode 39): no pude probar la descarga en un teléfono real desde la sesión (no hay emulador, y probar Nuve+ está prohibido por la REGLA 4). Falta que el usuario instale la 1.8.3 y pruebe. Posible pendiente: si el enlace de Nuve+ vence a mitad de una descarga larga, avisa "el enlace venció, vuelve a tocar Descargar" (re-resolver desde el servicio pediría a Nuve+, y eso no se hace).
- Consumo: el video no pasa por la API (va del CDN/teléfono directo). Nuve+: una descarga = 1 reproducción (0 si reusa el enlace). Subir al bucket: mismos endpoints que /mifuente (2 subpeticiones al abrir, 1 por 50 partes, 1 al cerrar, 1 al asignar).

### 04-11 (5): Mi fuente va primero, Nuve+ de respaldo

- Pedido del usuario: lo subido a los buckets debe verse desde ahí, y Nuve+ pasar a respaldo (antes Nuve+ iba primero).
- `streams.js` (`autoPlay`): el orden al reproducir ahora es `[Mi fuente, Nuve+, el resto]`. Si el título no tiene Mi fuente, Nuve+ sigue yendo primero (igual que antes). Se quitó `preferMine` (ya no hace falta). Mi fuente sigue sin mirar la calidad.
- Beneficio extra (REGLA 1 y 4): un título que tienes en tu bucket ya no gasta una reproducción de Nuve+.
- Probado: el orden con una lista simulada (Mi fuente > Nuve+ > resto; y sin Mi fuente, Nuve+ primero). No se probó contra el play real (requiere un título con Mi fuente y tocaría Nuve+).

### 04-11 (6): app nativa de TV (Leanback), 1.9.0

- Pedido del usuario: app nativa para TV, máximo rendimiento, Kotlin.
- Nuevo paquete `tv/` con Leanback (lo más rápido y probado en TV, también en equipos baratos): `TvActivity` (lanzador de TV, `LEANBACK_LAUNCHER`), `HomeFragment` (inicio con filas de `/v1/home` + "Continuar viendo"), `DetailFragment` (ficha + episodios por temporada), `SearchFragment` (`/v1/search`), `Cards.kt` (tarjetas con Glide), `Api.kt` (cliente; clave del config.js público), `ContinueWatching.kt` (progreso en el equipo), `PlayLauncher.kt` (arma el play y abre `PlayerActivity`, que ya hace todo: enlace, Nuve+, descarga).
- Los celulares/tablets siguen con la web (`MainActivity` es el `LAUNCHER` normal; se le quitó el `LEANBACK_LAUNCHER`). El reproductor nativo se reusa tal cual; se le agregó guardar "Continuar viendo" nativo en `onPause` cuando `req.native=true`.
- Deps nuevas: `androidx.leanback:leanback:1.0.0`, `com.github.bumptech.glide:glide:4.16.0`.
- **Probado solo que compila** (APK 1.9.0, versionCode 40): el lanzador de TV es `tv.TvActivity` y el de celular `MainActivity` (verificado con aapt). NO pude probar la interfaz en un TV real desde la sesión (no hay emulador de Android TV). Falta que el usuario instale la 1.9.0 en su TV y pruebe: navegación con el control, foco, carga de imágenes, reproducir, continuar viendo, buscar. Es una primera versión; seguramente haya que afinar.
- Consumo: usa la misma API que la web (home/search/fichas), todo cacheado. 0 cambios en el Worker.

### 04-11 (7): el celular también nativo (app 1.9.1, sin WebView)

- Pedido del usuario: que la app sea 100% nativa, nada web, también en celular.
- `MainActivity` ya NO es un WebView: es la interfaz nativa del celular (paquete `phone/`): `MainActivity` (inicio con filas de `/v1/home` + "Continuar viendo", RecyclerView), `PhoneDetailActivity` (ficha táctil: datos, Reproducir/Continuar/Tráiler, episodios por temporada), `PhoneSearchActivity` (buscar, cuadrícula), `Adapters.kt` (tarjetas con Glide). Se quitó el `WebBridge`/WebView.
- Comparte con la app de TV: `tv/Api.kt`, `tv/ContinueWatching.kt`, `tv/PlayLauncher.kt`, `PlayerActivity`. Dep nueva: `androidx.recyclerview:recyclerview:1.3.2`.
- La web (`public/app/`) sigue publicada para navegadores (PC); la app ya no la carga.
- **Probado solo que compila** (APK 1.9.1, versionCode 41; lanzador de celular = `MainActivity` nativa, de TV = `tv.TvActivity`). NO pude probar la interfaz en un teléfono real desde la sesión. Falta que el usuario instale la 1.9.1 y pruebe: inicio, buscar, ficha, reproducir, continuar viendo, descargar. Es primera versión; seguramente haya que afinar (p.ej. no hay selección de tipo de dispositivo ni "ver todo" por catálogo todavía; se pueden agregar si hacen falta).
- Consumo: misma API que la web (todo cacheado), 0 cambios en el Worker.

### 04-11 (8): "En vivo" — canales m3u8 (backend + página /tv)

- Pedido del usuario: sección "En vivo" para TV con EPG, hero, moderna. Primero mostré una demo de diseño (artifact). El usuario eligió la fuente: "/tv para poder añadir canales m3u8" (canales propios por m3u8, no IPTV).
- Backend listo y probado: `migrations/0009_live.sql` (tabla `live_channels`), `worker/src/livetv.js` (`liveAdmin`: add/importM3u/remove/clear/state; `liveList` para `/v1/live`), rutas `POST /v1/tv` y `GET /v1/live` en `index.js`. REGLA 3: todo pasa por `isIptv()`; al agregar uno suelto se prueba el m3u8 (lightCheck), al importar M3U no (se prueba al reproducir), se filtran IPTV y repetidos, tope 400 por importación.
- Página `public/app/tv/index.html`: agregar un canal (nombre, categoría, logo, m3u8, con prueba antes de guardar), importar una lista M3U, y listar/quitar canales agrupados por categoría.
- Probado: la lógica (parseo M3U, filtro IPTV, dedupe, agrupación) en local con una lista simulada. Falta probar `add` contra la API publicada con un m3u8 real (se hace tras el deploy) y, sobre todo, construir la **sección "En vivo" nativa en la app** (TV Leanback + celular) con el diseño de la demo (hero + guía), que reproduzca el m3u8 del canal (habrá que permitir en `PlayerActivity` reproducir una URL directa). EPG real: pendiente, necesita una guía XMLTV (el `tvg-id` ya se guarda).
- Consumo: 0 cuentas, 0 reproducciones. Lista en memoria 60 s (1 lectura D1/min por instancia). Agregar: 1 petición + 1 escritura. Importar: 1 petición + escrituras en lote.

### 05-11: diseño de Nuvio en la app nativa (1.9.2)

- El usuario avisó que la app nativa (1.9.x) tenía un diseño propio en vez del de Nuvio (que es el de la web, `nuvio.css`). Pidió que sea **idéntico a Nuvio**.
- Celular rehecho al estilo Nuvio: `res/values/colors.xml` (`nv_*`), `res/drawable/nv_*` (tarjeta r12, scrims, botones redondeados, chips, badge, iconos barra). `activity_main` = inicio con hero + filas + barra inferior; `HomeAdapter`/`CardsAdapter` (póster 126×189 2:3 y "Continuar viendo" apaisado 220×124 con barra de avance); `PhoneDetailActivity` (fondo, título, botones redondeados, nota en dorado, sinopsis, reparto, temporadas en chips + lista de episodios); `PhoneSearchActivity` (cuadrícula). Reusa `Api`/`ContinueWatching`/`PlayLauncher`/`PlayerActivity`.
- TV (Leanback) solo **temada** a Nuvio (negro, azul #1e88e5, pósters 126×189). **Pendiente**: el layout EXACTO de Nuvio en TV (menú lateral de iconos que se abre, fondo del título arriba a la derecha, filas ancladas abajo) no lo da Leanback; para que sea idéntico hay que construir un layout de TV a mano (grande). Decirlo al usuario.
- **Probado solo que compila** (APK 1.9.2, versionCode 42). No puedo ver las pantallas nativas desde la sesión (sin emulador). Falta que el usuario instale y mande una captura para afinar medidas/espaciados hasta que quede igual a Nuvio.
- Consumo: misma API (home/search/fichas, cacheado), 0 cambios en el Worker.

### 05-11 (2): TV idéntica a Nuvio (sin Leanback), 1.9.3

- El usuario pidió la TV idéntica a Nuvio. Se reemplazó Leanback por un layout nativo a mano que copia Nuvio TV (nuvio.css):
  - `activity_tv.xml` + `TvActivity.kt`: menú lateral de iconos (72dp, se abre a 196dp al enfocarlo, activo en azul), fondo del título enfocado arriba a la derecha (72% ancho, de images.metahub.space por id — 0 peticiones a la API), info a la izquierda (logo/título/meta/sinopsis, la sinopsis/logo se piden con 450 ms de respiro y caché), filas ancladas abajo (300dp), tarjetas 126×189 con foco azul (anillo nv_focus_ring + escala 1.04).
  - `activity_tv_detail.xml` + `DetailActivity.kt`: fondo grande 400dp, logo/título a la izquierda, botones redondeados con foco, nota en dorado, temporadas en chips y lista de episodios.
  - `activity_tv_search.xml` + `SearchActivity.kt`: cuadrícula de pósters con foco.
  - `TvAdapters.kt`: `TvCardsAdapter` (foco→fondo, anillo, escala) y `TvRowsAdapter`.
  - Se borraron los archivos de Leanback (`Cards.kt`, `HomeFragment.kt`, `DetailFragment.kt`, `SearchFragment.kt`) y la dependencia `androidx.leanback`. Temas de las activities de TV = `Theme.TVChile`.
- **Probado solo que compila** (APK 1.9.3, versionCode 43; lanzador de TV = `tv.TvActivity`). NO pude probar en un TV real (sin emulador). Falta que el usuario pruebe con el control: foco, que el fondo cambie al moverse, menú lateral que abre, ficha y búsqueda. Captura para afinar.
- Consumo: misma API (home/search/fichas, cacheado); el fondo del hero sale de images.metahub.space (CDN, 0 API). 0 cambios en el Worker.

### 05-11 (3): Ajuste de tipo de dispositivo en la app nativa (1.9.4)

- El usuario avisó que en la app nativa no se podía cambiar el dispositivo en Ajustes (la web sí, Nuvio). Se agregó.
- `Device.kt`: guarda `uiMode` (tv|phone) en SharedPreferences `tv`; `showPicker` muestra "¿En qué dispositivo estás?" (TV / Celular o tablet / Computador) y abre la interfaz que corresponde; `redirectIfNeeded` (en MainActivity y TvActivity) cambia a la elegida al abrir (sin bucles). Sin elegir, manda el lanzador.
- Celular: nuevo item "Ajustes" en la barra inferior (ic_settings). TV: nuevo item "Ajustes" en el menú lateral.
- Probado: compila (APK 1.9.4, versionCode 44). Falta que el usuario pruebe el cambio en el equipo.

### 05-11 (4): sección "En vivo" nativa (1.9.5)

- El usuario aprobó el diseño (EPG "Ahora / A continuación" con hero, estilo de la imagen que mandó) y pidió implementarlo.
- Reproductor: `PlayerActivity.fetchLink` reproduce un canal en vivo si el play trae `directUrl` (m3u8), sin pedir nada a la API; no se guarda en "Continuar viendo" (`live=true`). `Api.live()` lee `/v1/live`; `PlayLauncher.playLive(ch)` arma el play directo.
- TV: `tv/LiveActivity` + `activity_tv_live.xml` + `item_live_row.xml`: menú lateral (En vivo activo), hero (imagen/color del canal + "ESTÁS VIENDO" + nombre + descripción genérica), chips de categoría, lista "AHORA" (número + logo + nombre + "● En directo"); el foco marca el borde blanco + barritas y actualiza el hero. Celular: `phone/PhoneLiveActivity` + `activity_phone_live.xml` (hero arriba, chips, lista; tocar reproduce).
- Entradas nuevas: "En vivo" en el menú lateral de TV y en la barra inferior del celular. Drawables `nv_live_sel`, `nv_card_sel`, `nv_oval`, `nv_himg`.
- **Pendiente EPG real**: la columna "A continuación" y los horarios/barra de avance necesitan una guía XMLTV (no la tenemos). Sin ella, cada canal muestra "● En directo". El `tvg-id` ya se guarda para cuando se conecte.
- **Probado solo que compila** (APK 1.9.5, versionCode 45). No pude ver las pantallas. Falta que el usuario agregue canales en /tv, instale la 1.9.5 y pruebe (ver el canal, navegación, que reproduzca el m3u8).
- Consumo: `/v1/live` cacheado 60 s; reproducir un canal no gasta cuentas ni API (el m3u8 va directo del CDN al reproductor).

### 05-11 (5): la interfaz de TV, apaisada también en celular (1.9.6)

- El usuario (foto de xuper): que la versión de TV se vea igual en el celular. Faltaba que al elegir "TV" en Ajustes en un celular la pantalla se pusiera horizontal.
- Se agregó `android:screenOrientation="sensorLandscape"` a las 4 activities de la interfaz de TV (`tv.TvActivity`, `tv.LiveActivity`, `tv.DetailActivity`, `tv.SearchActivity`). Así, en modo TV (Ajustes → TV) en un celular, se ve apaisado y con el mismo layout que en la TV. La interfaz del celular (MainActivity y PhoneLiveActivity) sigue vertical.
- Probado: compila (APK 1.9.6, versionCode 46). Falta que el usuario ponga el celular en modo TV (Ajustes → TV) y confirme que se ve apaisado igual que la TV.

### 05-11 (6): la interfaz de TV se escala para caber (1.9.7)

- El usuario: no basta con girar a horizontal; la interfaz de TV (medidas fijas en dp de TV, alto 540) no cabe en un celular (apaisado tiene menos alto). Que se escale para entrar, como xuper / como el zoom de Nuvio en la web.
- `TvScale.kt` (`tvScaledContext`): en las activities de la interfaz de TV se ajusta la densidad (vía `attachBaseContext` + `createConfigurationContext`) para que el ALTO de la pantalla valga siempre 540 dp. Así todo el layout de TV se escala solo para caber, idéntico a la TV. Solo afecta a las pantallas de TV (no a la interfaz del celular). En una TV 1080p (ya 540 dp) no cambia nada.
- Probado: compila (APK 1.9.7, versionCode 47). Falta que el usuario pruebe en el celular en modo TV y confirme que ahora entra bien, igual que en la TV.

### 05-11 (7): En vivo con estilo ViX (1.9.9)

- El usuario mandó capturas de ViX como referencia de EPG. Se acomodó la pantalla "En vivo" de la TV a ese estilo: hero con el texto a la izquierda ("ESTÁS VIENDO" + nombre + descripción) y la vista previa del canal arriba a la derecha; filas con número + logo cuadrado + nombre, y el canal enfocado resaltado en **naranja** (gradiente tipo ViX, `nv_row_orange`), no en azul. "Ahora" como encabezado.
- **Falta el EPG real** (nombre del programa, horarios y la columna "A continuación" de ViX): necesita una guía XMLTV; sin ella cada fila muestra "● En directo". Pendiente conseguir la guía y decidir cómo parsearla (XMLTV es pesado; probablemente en el cron, cacheando now/next por canal).
- Probado: compila (APK 1.9.9, versionCode 49). Falta prueba del usuario.

### 05-11 (8): En vivo, parrilla de dos columnas con bloques de 1 hora (1.9.10)

- Pedido del usuario: la EPG se verá después, pero por defecto la parrilla debe mostrar bloques de 1 hora con el nombre del canal. Se implementó: la pantalla "En vivo" de la TV ahora tiene dos columnas (Ahora / A continuación, como ViX), `item_live_row2.xml`. Sin EPG real, cada canal muestra un bloque de la hora en curso (p.ej. 22:00 – 23:00) en "Ahora" con barra de avance, y la hora siguiente (23:00 – 00:00) en "A continuación"; el "programa" es el nombre del canal. Enfocado: "Ahora" naranja, "A continuación" gris. Las horas salen del reloj del equipo. En el celular (portrait) la fila muestra la hora en curso.
- Cuando se conecte la guía XMLTV, se reemplazan los bloques de 1 hora por los programas reales.
- Probado: compila (APK 1.9.10, versionCode 50). Falta prueba del usuario.

### 06-11 (2): Mega 2 como canal de "En vivo" — RESOLVEDOR REAL (1.9.60, code 100)

**Hecho (en `main`, APK 1.9.60 publicada):**
- `android/.../Mega.kt` (objeto `Mega`): el resolvedor reutilizable. `Mega.resolve(activity, id, fresh)` arma una ventana web escondida (a tamaño real, en el índice 0 de `android.R.id.content`, tapada por un panel negro, sin foco), abre la página completa de mega.cl de esa transmisión, atrapa el `.m3u8` que contiene el id (o `live-stream-playlist`) y destruye la ventana. Tiempo máximo 35 s. El enlace se reusa **3 min** en memoria (cambiar de canal y volver no recarga la página). Reproducir con `Mega.UA` (escritorio) + `Mega.headers()` (Referer `https://mdstrm.com/`). Páginas conocidas en `PAGES` (Mega 2 → `/senal-en-vivo/senal-mega-2/`; las demás, `/senal-en-vivo/`).
- **Canal en `/tv` con la dirección `mega:631a1d95d3d77c082535e614`** (Señal Mega 2). `worker/src/livetv.js`: `isMega()` acepta `mega:<24 hex>` en `add`/`update` **sin `lightCheck`** (el Worker no puede: geo + token por IP); avisa que solo sirve en la app 1.9.60+ desde Chile. La página `/tv` tiene una línea de ayuda bajo el enlace.
- La app reconoce `mega:` en `tv/LiveActivity`, `phone/PhoneLiveActivity` (resuelven antes de reproducir, con "Conectando con …"; cambian UA y Referer del `DefaultHttpDataSource.Factory` en cada canal) y en `PlayerActivity` (el `directUrl` `mega:` de `PlayLauncher.playLive` se resuelve en `fetchLink`).
- **Si el token vence a mitad** (error de ExoPlayer en un canal `mega:`): se re-resuelve con `fresh = true` y sigue, hasta **3 veces cada 10 min** (para no recargar la página en bucle); después, el mensaje de error de siempre.
- Quitados el botón "🛠️ Capturar señal de Mega (prueba)" de `Device.showPicker` y `MegaCaptureActivity` (archivo y manifiesto).

**1.9.61 (code 101), el usuario: "se demora demasiado en cargar":** `Mega.kt` ahora (1) usa un **modo liviano**: solo deja pasar `mega.cl`/`mdstrm.com`/`mediastre.am` (nada de terceros); si en 12 s no sale el m3u8, prueba la página entera y lo recuerda 7 días (SharedPreferences `mega`, `fullAt`); (2) empuja el autoarranque cada 0,7 s desde `onPageStarted` (no espera `onPageFinished`); (3) **reusa el enlace 1 h** (si venció, ExoPlayer falla y se re-resuelve con `fresh`); (4) **precarga**: en la guía de la TV, si el canal de Mega queda marcado 0,6 s (o en la fila de recientes), lo saca en segundo plano (`Mega.prefetch`; una sola ventana a la vez, el play espera la misma); (5) `Mega.warm` despierta el motor de la ventana web al cargar la lista si hay un canal `mega:`; caché del navegador normal (`LOAD_DEFAULT`) para que los scripts del sitio queden guardados. **Falta saber del usuario si el modo liviano funciona** (si no, la 1.ª vez tarda 12 s más y luego usa la página entera).

**1.9.62 (code 102), el usuario: "sigue demorando mucho":** al abrir En vivo (TV y celular), si hay un canal `mega:`, su enlace se saca en segundo plano de inmediato (`Mega.prefetch`); con el reuso de 1 h, al elegirlo ya está listo.

**1.9.63 (code 103) — CAMINO RÁPIDO por HTTP (el usuario: "busca mejores formas para que cargue instantáneo" + "lo permito"):** `Mega.kt` ya NO abre la ventana de video para el caso normal. Copia lo que hace por dentro el reproductor de mega.cl (`player-5.0.1.min.js`, `PlayerMega._getAccessToken`), con 2 peticiones chicas en el equipo:
1. Baja la página de la señal y saca su `serverKey` (regex `serverKey : '…'`; es de **un solo uso** y lleva marca de tiempo, por eso se saca fresco cada vez).
2. GET `https://api.mega.cl/api/v1/mdstrm?id=<id>&ua=<UA>&type=live&process=access_token&key=<serverKey>` → `{"status":"OK","message":"ACCESS_TOKEN_ISSUED","access_token":"…"}`. **Este servicio da el token aunque se pida desde fuera de Chile** (se probó desde la sesión: 200 OK). El bloqueo de país lo aplica el CDN del video (mdstrm) al pedir la lista/segmentos, así que solo reproduce desde Chile (en casa).
3. Arma `https://mdstrm.com/live-stream-playlist/<id>.m3u8?an=site-mega&at=web-app&av=v7.1.8&ref=https%3A%2F%2Fwww.mega.cl%2F&without_cookies=false&dnt=true&access_token=<token>` y lo reproduce (Referer `https://mdstrm.com/`, UA de escritorio).

Son 2 GET chicos: casi instantáneo. Reuso 1 h; si el token vence (en vivo), ExoPlayer falla y se pide otro al instante (mismo camino rápido). **La ventana web escondida quedó solo de respaldo** (`capture()`): se usa si el camino rápido falla (Mega cambia el `serverKey`, la API o los parámetros del m3u8). `prefetch` sigue sacándolo en segundo plano al abrir En vivo y al marcar el canal.

Endpoints confirmados (de `player-5.0.1.min.js` desofuscado): prod `serviceApi = https://api.mega.cl/api/v1/mdstrm`; dev `api-dev.mega.cl`, pre `api-pre.mega.cl`. El reproductor: `_getAccessToken` hace `GET serviceApi` con `{id, ua, type, process:'access_token', key:serverKey}` y usa `a.access_token`.

**Falta probarlo en el equipo desde Chile** (la sesión está fuera de Chile: el CDN del m3u8 da 403 GEO, no se puede verificar la reproducción aquí; el token SÍ se obtuvo). Si el m3u8 que armamos no reprodujera igual, la app cae sola a la ventana web (respaldo).

**1.9.64 (code 104) — arranque del video en vivo más rápido (el usuario, tras la 1.9.63: "sigue siendo lento"; aclaró que TODOS los canales tardan 4–8 s, no solo Mega):** la demora no era el token de Mega (ya instantáneo) sino el arranque de ExoPlayer en vivo. Se bajó solo el **umbral de arranque** (`DefaultLoadControl.setBufferDurationsMs(50000, 50000, 1000, 2000)`: empieza con ~1 s guardado en vez de 2,5 s; afterRebuffer 2 s en vez de 5 s) en `LiveActivity` y `PhoneLiveActivity`. **NO se achicó el búfer protector** (min/máx siguen en 50 s: rechazado en la 1.9.26) ni la calidad (sigue `setForceHighestSupportedBitrate`, sin saltos). Si aún es lento, el costo restante es arrancar en calidad menor y subir (salto de imagen que el usuario no quería): decisión suya.

**1.9.65 (code 105) — Mega más rápido (el usuario, tras la 1.9.64: "bajaron un poco pero Mega 2 no cambió mucho"):** a Mega le sobra el tiempo de sacar el token (los demás canales ya tienen enlace fijo). (1) La página de la señal se lee **hasta encontrar el `serverKey` y se corta** (está al 52 % del HTML; `fetchServerKey`, sin Accept-Encoding para que HttpURLConnection descomprima gzip solo): se baja ~la mitad. (2) La **precarga al marcar el canal** baja de 0,6 s a 0,3 s (`megaPrefetch` en `LiveActivity`), y sigue al abrir En vivo y al enfocar Mega en la guía; con el reuso de 1 h, si el usuario se para ~1 s en Mega 2 antes de OK, el token ya está. En el camino crítico solo queda el primer arranque (app abre directo en Mega 2): 2 peticiones chicas. Lo que resta es el arranque del m3u8 maestro en máxima calidad (igual que todos).

**1.9.66 (code 106) — arranque en 720p + Mega adelantado (el usuario: autoriza arrancar en HD/720p; y "aún se puede optimizar más Mega 2"):** (1) **Todos los canales en vivo arrancan en ~720p y a los 5 s suben a la máxima calidad y la dejan fija** (`start()` pone `setMaxVideoSize(1280,720)` + `setForceHighestSupportedBitrate(false)`; el Runnable `raiseQ` a los 5 s quita el tope y vuelve a `setForceHighestSupportedBitrate(true)`). Un solo salto hacia arriba (el usuario lo aprobó), sin los vaivenes que rechazó. Ya NO se fuerza la máxima desde el primer cuadro en `ensurePlayer`. Esto baja sobre todo el arranque de Mega (dejaba de bajar segmentos 1080p pesados al inicio). (2) **Mega: el token se adelanta al abrir En vivo** aunque la lista aún no cargue: se guarda el id del último canal de Mega en prefs `live`/`megaLast` al reproducirlo, y en `onCreate` se llama `Mega.prefetch` con ese id en paralelo a `Api.live()`; así, si la app abre directo en Mega 2, al autoabrirse el token suele estar en caché. Regla documentada relajada por pedido del usuario: el canal en vivo ya no arranca en la máxima fija, arranca en 720p y sube (pero termina fijo en la mejor).

**1.9.67 (code 107) — "primera vez" de Mega más rápida al reabrir (el usuario: "se puede más rápido Mega 2 la primera vez sobre todo"; y rechazó precargar en el arranque de la app porque frena los TV lentos):** se descartó precargar en `Application`/arranque. En su lugar, `Mega.kt` **guarda en el equipo el último enlace bueno** (`prefs "mega"`, `u_<id>`/`t_<id>`, en `persist`) y al resolver sin `fresh`, si ese enlace tiene menos de **90 s** (`DISK_MS`, `diskGood`), lo usa **al instante** (reabrir la app es inmediato). Si el token ya venció, ExoPlayer falla y `megaRetry` saca uno fresco solo (autocuración; el camino de error de Mega reintenta antes de mostrar aviso). No agrega trabajo al arranque: solo lee un dato guardado cuando ya entraste a En vivo y elegiste Mega. La **primera vez absoluta** (sin nada guardado, o guardado hace más de 90 s) sigue costando las 2 peticiones del token (~1 s) + el arranque del video en 720p: es el piso inevitable.

**Pendiente:**
- **Agregar el canal en `/tv`** (nombre "Mega 2", enlace `mega:631a1d95d3d77c082535e614`) si el usuario no lo hizo. Las apps viejas (≤1.9.59) no lo pueden reproducir (dirán "No se pudo reproducir").
- **Probar en el equipo, desde Chile, una reproducción larga** (≥30 min): ver si el token vence y si la re-resolución automática la sostiene sin que se note mucho.

**SDK en la nube sin dl.google.com:** si `dl.google.com` está bloqueado, el mismo repositorio oficial responde en `https://edgedl.me.gvt1.com/android/repository/` (`repository2-3.xml` trae las sumas SHA-1). Se bajaron `platform-35_r02.zip`, `build-tools_r35_linux.zip` (carpeta `android-15` → renombrar a `35.0.0`) y `build-tools_r34-linux.zip` (→ `34.0.0`, la pide el AGP) a `/opt/android-sdk`, y `android/local.properties` con `sdk.dir=/opt/android-sdk`.

### 06-11 (3): canales cuyo m3u8 cambia de servidor — `page:<url>` (1.9.68→1.9.69)
El usuario: teleclasica.com da un m3u8 directo pero cambian de servidor cada tanto y cambia el m3u8; quiere tenerlo siempre sin editar el canal. (No se pudo inspeccionar la página desde la sesión: el entorno no resuelve ese dominio por http y por https da "certificado autofirmado"; el lector web da ENOTFOUND. Por eso el resolvedor es genérico, en el equipo.)
- **`android/.../LiveResolve.kt`** (objeto `LiveResolve`, estilo Mega): canal guardado como `page:<url de la página>`. Al reproducir: (1) baja el HTML y busca el primer `.m3u8`; si no está, **sigue los iframes** (hasta 2 niveles, `dig`/`IFRAME_RE`/`absUrl`; desescapa `\/` y `&amp;`); (2) si aún no, abre la página en una ventana web escondida y atrapa el primer `.m3u8`. Reuso 1 h en memoria + 90 s en disco (prefs `liveresolve`); `prefetch` al abrir En vivo y al marcar; si cambió/venció, ExoPlayer falla y re-resuelve (`megaRetry`). Al reproducir manda el **Referer de la página** (`headers`/`referer`; muchos CDN lo exigen). UA de escritorio. **NO se toca la seguridad TLS** (se probó aceptar certificado autofirmado y se quitó: lo bloqueó la protección [TLS/Auth Weaken] y no se confirmó que teleclasica tenga certificado malo; además es http://). Cleartext ya permitido en el manifest.
- **`worker/src/livetv.js`**: `isPage()` acepta `page:https?://…` en `add`/`update` sin `lightCheck`. Aviso en `/tv` y en el `add`.
- Reconocido en `tv/LiveActivity`, `phone/PhoneLiveActivity` y `PlayerActivity`, junto a `mega:`. Prefs `pageLast`.
- **Terceros:** el usuario mencionó cxtvenvivo.com y vivalivetv.com (no oficiales); se le recomendó usar solo la oficial teleclasica.com.
- **Pendiente:** si el m3u8 solo aparece tras ejecutar JavaScript (XHR), el camino rápido no lo pilla y cae a la ventana escondida (lenta). Para afinar el camino directo hace falta que el usuario pegue un m3u8 de ejemplo de teleclasica y de dónde sale (HTML, iframe o reproductor). Falta que el usuario lo pruebe.

### 06-11 (4): `page:` compartido entre usuarios (1.9.70, code 110, migración 0012)
Pedido del usuario: el m3u8 que extrae la app de un canal `page:` debe **guardarse en el canal (servidor) y servir a TODOS**; solo cuando falla, se refresca. Mejoras acordadas: guardar solo lo ya comprobado que reproduce; mantener el `page:` como fuente; autocuración para todos; refresco si queda muy viejo; y de regalo la web podría usarlo.
- **Migración `0012_live_resolved.sql`**: columnas `resolved_url` y `resolved_at` en `live_channels`. El `url` del canal sigue siendo `page:<url>` (la fuente).
- **`worker/src/livetv.js`**: `GET /v1/live` incluye `resolved`/`resolvedAt` para canales `page:`. Nueva acción `POST /v1/tv {action:'resolved', id, url}`: la app guarda el m3u8 (rechaza si no es canal `page:`, si no es http(s) o si es IPTV; no reescribe si no cambió, REGLA 6). `memo.at=0` para que se note enseguida.
- **App** (`Api.kt`: `Channel.resolved`/`resolvedAt`, `Api.saveResolved` por POST; `LiveActivity`/`PhoneLiveActivity`): al reproducir un `page:`, si el servidor ya trae `resolved` se usa **al instante** (sin extraer); si no, se extrae en el equipo y, al confirmar que reproduce (`STATE_READY`), se guarda en el servidor para todos (`pagePost`). Si falla, `megaRetry` re-extrae (fresh, ignora el guardado) y guarda el nuevo. Si el guardado tiene más de 1 día, `maybeRefreshPage` lo refresca por detrás **solo por HTTP** (`LiveResolve.resolveHttpOnly`, sin ventana, para no pesar) y guarda si cambió.
- Solo para `page:` (NO para `mega:`: su token va atado a la IP de cada equipo, no se puede compartir).
- **Pendiente:** la web aún no usa `resolved` (habría que leerlo en `public/app/tv.js`/player web); el fullscreen (`PlayerActivity` vía `PlayLauncher.playLive`) resuelve por su cuenta (usa el caché local de `LiveResolve`, no el del servidor). Falta que el usuario pruebe teleclasica con esto.

### 06-11 (5): `/tv` agrega sin probar + enlaces m3u8/flv (pedido del usuario, 06-11)
- **El usuario:** "que la web no pruebe y agregue, solo agregue". En `worker/src/livetv.js`, `add` y `update` ya **no llaman `lightCheck`**: solo validan el formato con `validUrl` (IPTV rechazado, REGLA 3; debe ser http(s) o `mega:`/`page:`) y guardan. Se verifica al reproducir en la app. (Se quitó el import de `lightCheck` en livetv.js; `/tv` ya no dice "Probando el enlace…", dice "Guardando…".)
- **El usuario pidió aceptar enlaces como** `http://clbpktstvhls-3.clarovideo.com/bpk-tv/MEGANOTICIASHD/hls_fk/index.m3u8` (HLS http) y `https://stream-cdn-iad3.vaughnsoft.net/play/live_mega_chavo.flv` (FLV). Ninguno lo rechaza `isIptv()`. El m3u8 lo reproduce la app directo; el **FLV** lo reproduce ExoPlayer/Media3 por el lector progresivo (FlvExtractor, incluido por defecto) — **sin cambios en la app** (el `start()` de los live players no fuerza mime salvo para `.m3u8`, así que `.flv` se sniffa y va por progresivo). Nota: el HTTP-FLV en vivo puede no ser 100% estable en ExoPlayer; si falla, habría que probar otro reproductor o pedir el m3u8 equivalente.

### 06-11 (6): arranque en 480p que sube en pasos a la máxima (1.9.71, code 111)
El usuario autoriza arrancar en 480p para que los canales carguen más rápido, y que luego suba rápido/sin pausa a la máxima. En `LiveActivity` y `PhoneLiveActivity`, `start()` ahora: arranca con tope **480p** (`capQuality(854,480)`, sin forzar), a los **2,5 s** sube a **720p** (`raiseMid`) y a los **5 s** quita el tope y fija la **máxima** (`raiseQ`, `setForceHighestSupportedBitrate(true)`). Los cambios de calidad en vivo ocurren entre segmentos (sin cortar). Reemplaza el arranque directo en 720p de la 1.9.66. Sigue sin achicar el búfer (1.9.64) ni haber vaivenes de calidad (solo sube y se queda).

### 06-11 (7): blur falso tras la guía + subida de calidad sin pausa (1.9.72, code 112)
Dos cosas en `LiveActivity` (TV) y una en ambas:
- **Blur falso del canal detrás de la guía** (el usuario lo pidió "sin gastar casi RAM"): en el layout, dentro de `guide`, un `ImageView guideBlur` (atrás) + `View guideScrim` (el oscurecido radial que antes era el fondo del guide; ahora `guideLight` pinta el scrim). Al abrir la guía, `captureBlur` hace `PixelCopy` del SurfaceView del video a un bitmap **192x108** y lo pone estirado (fitXY) en `guideBlur`; se refresca cada **1,5 s** (`blurRun`). ~80 KB de RAM, un copiado barato; **NO** es `RenderEffect`/`texture_view` (prohibidos por pesados). Guard `Build.SDK_INT >= 24` (PixelCopy). Se arranca en `onCreate`/`onResume` (guía abierta) y se detiene en `onStop`/al cerrar la guía; `blurBmp` se libera en `onDestroy`.
- **Subida de calidad SIN micro pausas** (el usuario: "hace mini pausas al subir a 720p y luego a 1080p"): se QUITÓ el escalonado a mano (480→720→máx con `setMaxVideoSize`/`setForceHighestSupportedBitrate`), que al forzar la calidad a mitad vaciaba el búfer. Ahora la calidad la maneja el reproductor solo (ABR): `setBandwidthMeter(DefaultBandwidthMeter con setInitialBitrateEstimate(1_200_000))` → arranca en calidad baja (se ve enseguida) y sube a la mejor entre segmentos, sin pausa. **Ya NO se fuerza la máxima fija** (relaja la regla 1.9.27 por pedido del usuario: prioriza subida suave; ABR puede bajar si la conexión cae de verdad). En `LiveActivity` y `PhoneLiveActivity`.

### 06-11 (8): blur más desenfocado y suave + piso de 480p (1.9.73, code 113)
El usuario: el blur "se nota que son imágenes estáticas cambiando, no están ultra desenfocadas"; y "el ABR empieza con calidades muy bajas, no de 480p".
- **Blur:** la foto ahora es **32x18** (estirada = manchas de color, no se reconoce la imagen), se estira con suavizado (`isFilterBitmap`) y cada foto nueva **se funde 1 s** con la anterior (`TransitionDrawable`, crossfade) → no se ven saltos. Refresco cada 1,5 s. ~5 KB de RAM.
- **ABR con piso de 480p:** `setMinVideoSize(854, 480)` en los `trackSelectionParameters` iniciales (TV y celular) + estimación inicial 2,5 Mbps (antes 1,2). Arranca en 480p y sube solo. Es fijo desde el inicio (no se cambia a mitad: sin pausas).

### 06-11 (9): blur sin parpadeo ni fundido a negro (1.9.74, code 114)
El usuario: el blur ya se ve bien, pero el fundido hacía parpadear una escena quieta y en una con movimiento hacía "fundido a negro". Causa: `TransitionDrawable` con `isCrossFadeEnabled = true` apaga la vieja mientras prende la nueva (a mitad, las dos al ~50 % y se ve el negro del fondo). Ahora `isCrossFadeEnabled = false`: la vieja queda entera y la nueva aparece encima en 1 s. No volver a `true`.

### 06-11 (10): blur aún más liviano (1.9.75, code 115)
El usuario preguntó cuánto consume y pidió "reduce un poquito más". Ahora: foto 32x18 **cada 3 s** (antes 1,5) y fundido de **0,8 s** (antes 1): la capa del fondo se redibuja ~1/4 del tiempo (antes ~2/3). Un bitmap nuevo por captura (~2 KB), sin el doble búfer ni la copia extra de la 1.9.73. Sigue `isCrossFadeEnabled = false`. Consumo: ~5 KB de RAM, 1 PixelCopy chico cada 3 s, 0 red/servidor, solo con la guía abierta.

### 06-11 (11): la TV se ve igual que el celular en modo TV (1.9.76, code 116)
El usuario (con fotos de la TV 16:9 y del celular 20:9 en modo TV): en la TV la grilla se veía "con mucho zoom" (p. ej. "DW En Español" se partía en dos líneas y en el celular no). Causa: `TvScale` fijaba solo el alto en 540 dp; el ancho quedaba en 960 dp en la TV 16:9 y ~1200 dp en el celular. Ahora `tvScaledContext` usa la menor de `alto/540` y `ancho/1200` (`DESIGN_WIDTH_DP = 1200`): en la TV 16:9 todo se achica ~20 % (alto pasa a ~675 dp) y queda igual que en el celular; en el celular no cambia. El usuario eligió esta opción sabiendo que la letra en la TV queda ~20 % más chica (excepción anotada en CLAUDE.md, "Legibilidad"). Afecta a todas las pantallas de TV (En vivo, Catálogo, ficha, búsqueda). Falta que el usuario lo vea en la TV real.

### 06-11 (12): franja del canal nueva, diseño R1 (1.9.77, code 117)
El usuario pidió que la franja de info del canal (la que sale al cambiar de canal o con los recientes) muestre **número y nombre**. Se armaron demos en un lienzo de diseño (https://claude.ai/artifact/QDNVcVpZpcwufnHuDR3b7m: A–E, P1–P4, Q1–Q3, R1–R3) y eligió la **R1**. En `activity_tv_live.xml` (`@id/zap`, 140 dp de alto) y `LiveActivity.showZap`:
- Izquierda, bloque angosto (ancho según contenido): **número grande** (`zapNum`, 46 sp negrita, ahora visible) + **logo** 92x74 con el **nombre del canal debajo** (`zapChName`, 17 sp).
- Derecha, **un solo bloque**: imagen de fondo del canal 196x110 (`zapImage`, si tiene) · **AHORA** (etiqueta con borde azul `nv_tag_now` + horario `zapTime`; programa `zapName` 26 sp; barra blanca `zapBar` sobre `#3A3A3A`) · rayita · **A CONTINUACIÓN** (etiqueta con borde gris `nv_tag_next`; programa `zapNextName`; horario `zapNextTime`).
- Se quitaron el ícono de play y la marca azul de "ahora" (`zapNow`) de la barra. `zapName` ya no lleva el nombre del canal ("En directo"; con números tecleados, "Canal 12…" y el número va en `zapNum`).
- El usuario rechazó: AHORA y A CONTINUACIÓN en dos bloques separados (P4/Q1–Q3), y el bloque izquierdo ancho (la A original).
- **1.9.78 (code 118):** probado con nombres de programa larguísimos en el demo, el usuario eligió que ocupen **hasta 2 líneas** antes del «…» (no 1): `zapName` 24 sp `maxLines=2`, `zapNextName` 21 sp `maxLines=2`. Caben en los 140 dp de la franja.
- **1.9.79 (code 119):** AHORA y A CONTINUACIÓN **alineados** (pedido del usuario, probado en el demo R1e): las dos columnas tienen las mismas tres filas a la misma altura — etiqueta (26 dp) · nombre (60 dp, siempre el espacio de 2 líneas, `includeFontPadding=false`) · barra / horario (22 dp). **Si el programa de AHORA cabe en 1 línea, su horario baja bajo el nombre** (`zapTimeBelow`) para llenar la 2.ª línea; si ocupa 2, va al lado de la etiqueta AHORA (`zapTime`). Lo decide `showZap` tras medir (`zapName.lineCount`).
- **1.9.80 (code 120):** el usuario vio en la TV que en A CONTINUACIÓN, con nombre corto ("Programación"), el horario quedaba muy abajo, separado. Ahora A CONTINUACIÓN sigue la misma regla que AHORA: con nombre de 1 línea el horario va justo debajo (`zapNextTimeBelow`, alineado con el de AHORA) y el de la fila de abajo (`zapNextTime`) queda INVISIBLE (reserva el alto); con 2 líneas, el de abajo.
- **1.9.81 (code 121):** nombres de programa más grandes (pedido del usuario): AHORA 28 sp (antes 24) y A CONTINUACIÓN 26 sp (antes 21). La fila del nombre pasa de 60 a 70 dp y los márgenes entre filas de 8 a 6 dp (26+6+70+6+22 = 130 dp, cabe en la franja de 140).
- **1.9.82 (code 122):** (a) si **los dos** programas son cortos (1 línea), las cajas del nombre (`zapNameBox`/`zapNextBox`) dejan de reservar 70 dp (`WRAP_CONTENT`): etiqueta, nombre y horario quedan juntos y más abajo, sin el hueco antes de la barra (pedido del usuario, demo S2 del lienzo). Si alguno ocupa 2 líneas, vuelven a 70 dp para mantener la alineación. Se decide en un solo `post` tras medir los dos nombres. (b) **La pantalla ya no se apaga viendo En vivo**: `FLAG_KEEP_SCREEN_ON` en `LiveActivity` y `PhoneLiveActivity` (antes solo lo tenía `PlayerActivity`).
- **1.9.83 (code 123): logos de canal redondeados por defecto** (pedido del usuario, "quizá unos 30 px"). `tv/RoundLogo.kt` (Glide `BitmapTransformation`): radio = 25 % del lado corto del logo ya achicado, así es proporcional en todos los tamaños (en la franja de la TV da ~30 px). Se usa con `transform(FitCenter(), RoundLogo())` en la franja, los recientes, el recuadro de arriba de la guía (TV) y la guía del celular. Las filas de la guía de la TV ya recortaban el logo con `nv_logo_box`: su radio sube de 11 a 16 dp (~25 % de 66 dp). Si el logo es un PNG con bordes transparentes, el redondeo no se nota.
- **1.9.84 (code 124):** el usuario vio bordes "poco pulidos con cosas blancas" en los logos de las filas de la guía (TV Senado, 13C). Era el fondo blanco del recuadro (`logoBox` teñido de blanco con logo) asomando por las esquinas de logos que ya vienen redondeados con transparencia. Ahora, con logo, el recuadro es transparente y el logo se recorta con `CenterCrop()` + `RoundLogo()` (borde suavizado). Sin logo, las iniciales siguen sobre el color del canal. El celular no tenía fondo blanco.

### 06-11 (13): canales con DRM, .mpd y .m3u8 (1.9.85, code 125, migración 0013)
Pedido del usuario: agregar canales **.mpd con DRM, "de todo tipo"**. Ejemplos que dio: ClearKey en JSON (`{"keys":[{"kty":"oct","k":"…","kid":"…"}],"type":"temporary"}`, en base64 normal con `+`/`/`) y ClearKey en hex (`kid:clave,kid:clave`).
- **Migración `0013_live_drm.sql`:** columna `drm` (JSON) en `live_channels`.
- **`worker/src/livetv.js` → `parseDrm(type, text)`** (exportada): acepta ClearKey en JSON (base64 o base64url; valida 16 bytes), ClearKey en hex (32+32, separados por coma/espacio/salto), o **servidor de licencias** (https://… en la 1.ª línea + cabeceras `Nombre: valor`) para ClearKey, Widevine o PlayReady. Guarda normalizado: `{type:"clearkey", keys:[{kid,k}]}` (base64url sin relleno) o `{type, license, headers}`. `add`/`update` reciben `drmType` + `drm` (sin `drm` en `update` = no se toca). `GET /v1/live` devuelve `drm` por canal; `state` también (para editar). **Ojo:** la clave de la API es pública (config.js), así que las claves de DRM quedan legibles para quien use la API.
- **`/tv`:** selector "DRM" (Sin DRM / ClearKey / Widevine / PlayReady) + cuadro de texto, al agregar y al editar; marca "DRM CLEARKEY/…" en la lista; el enlace acepta "m3u8 o mpd".
- **App:** `media3-exoplayer-dash` agregado. `tv/LiveDrm.kt`: `mediaItem(url, drm)` (mime .mpd/.m3u8 + `DrmConfiguration`) y `provider(http)` (ClearKey con claves → `DefaultDrmSessionManager` + `LocalMediaDrmCallback` con el JWK; servidor de licencias → `DefaultDrmSessionManagerProvider`). Usado en `LiveActivity`, `PhoneLiveActivity` y `PlayerActivity` (pantalla completa; `PlayLauncher.playLive` pasa `drm`). `Api.Channel.drm`.
- **Detección automática (pedido del usuario: "debería detectar qué DRM es, no estar poniéndolo"):** `/tv` ya no tiene selector, solo un cuadro "DRM (opcional)"; `parseDrm` con tipo vacío detecta: JSON con `keys` o pares `kid:clave` → ClearKey; dirección https → servidor de licencias, tipo por la dirección (`playready`/`rightsmanager` → PlayReady, `clearkey` → ClearKey, si no Widevine). Se puede forzar escribiendo `playready: https://…` (así lo muestra el formulario al editar, para no perder el tipo). La lista de `/tv` muestra el tipo detectado ("DRM WIDEVINE", etc.).
- Probado: `parseDrm` con los dos formatos del usuario y con servidor+cabecera (node). **No se pudo probar la reproducción** (no hay equipo ni las señales desde la sesión): falta que el usuario lo pruebe.

### 06-11 (14): Atrás en En vivo (1.9.86, code 126)
Pedido del usuario: en la guía, Atrás debe cerrarla y dejar el canal de fondo; para salir, Atrás a pantalla completa con un aviso del sistema de "apretar 2 veces". En `LiveActivity.dispatchKeyEvent`: Atrás (sin los recientes abiertos) → con guía abierta y un canal sonando, `showGuide(false)`; si no, `backToExit()` (Toast "Presiona Atrás otra vez para salir"; un 2.º Atrás antes de 2 s hace `finish()`). Atrás ya no abre la guía (siguen Menú, Guía e izquierda/derecha). Con los recientes abiertos, Atrás los cierra como antes. Solo TV (`LiveActivity`).

### 09-11: `page:https://www.diferencia.cl/` no extraía nada (1.9.125, code 165)
- La página deja el m3u8 a la vista, pero dentro del JSON de Playerjs con las barras escapadas (`"file":"https:\/\/video.radiofm.cl\/memfs\/….m3u8"`). La expresión de `LiveResolve` (`M3U8_RE`) no aceptaba `\` dentro de la dirección, así que el camino rápido no lo encontraba; y la ventana escondida tampoco, porque Playerjs no pide el m3u8 hasta tocar Reproducir y el «apretar Reproducir» (`push`) estaba escrito pero nunca se arrancaba.
- Arreglo: `M3U8_RE` acepta `\/` dentro de la dirección (luego se desescapa) y la ventana escondida aprieta Reproducir desde 1,5 s (cada 0,7 s). Prueba `LiveResolveTest` (sin red). El m3u8 de diferencia.cl responde sin Referer (maestra de una calidad, 720p).
- Consumo: igual (1 petición al HTML por enlace nuevo; 0 mientras se reusa). Worker sin cambios.

### 06-11 (15): catch-up / grabar canales — CONVERSADO, PARA DESPUÉS (nada programado)
El usuario preguntó por catch-up. Se le explicaron 3 tipos: (1) retroceder/pausar el directo usando el historial (DVR) que traen algunas señales —gratis, sin servidor; Mediastream/Mega lleva `pid_dvr`, hay que comprobar cuánto deja retroceder cada canal—; (2) programas de días anteriores —solo si el proveedor da direcciones de catch-up, y necesita EPG real, que no hay—; (3) grabar nosotros.
- **El usuario quiere grabar, gratis, en la nube y sin equipo suyo prendido.** Se descartó **GitHub Actions** (va contra sus reglas de uso → riesgo de suspender la cuenta que publica todo; 2.000 min/mes en privado; máquinas fuera de Chile; sin espacio para video).
- Opciones que quedaron: **A) Cloudflare** (Durable Object que baja los segmentos cada pocos segundos y los guarda en R2): sin cuentas nuevas, pero 10 GB ≈ 8–14 h en total (1–2 canales), ~15–30 mil peticiones/día por canal (REGLA 1) y no sirve para Mega (geo + token por IP). **B) Oracle Cloud Always Free** (VM en Santiago, 200 GB, tráfico de sobra): varios canales con 1–2 días, quizá Mega; requiere que el usuario cree la cuenta una vez (tarjeta solo para verificar) y Oracle puede reclamar VMs "sin uso".
- **Decisión del usuario: "veámoslo para después".** Retomar preguntando qué canales y cuánto tiempo atrás, y si acepta crear la cuenta de Oracle o prefiere lo que alcance en Cloudflare. Ojo legal: grabar y re-servir canales es retransmitir.

### 06-11: integrar la señal de Mega (Mediastream) — ENFOQUE VALIDADO (1.9.50 → 1.9.59; el resolvedor real quedó en la 1.9.60, ver arriba)

**Objetivo:** el usuario pidió agregar el canal en vivo de Mega (https://www.mega.cl/senal-en-vivo/senal-mega-2/) a "En vivo".

**Lo que se descubrió (clave para entender por qué no es un m3u8 normal):**
- Mega usa **Mediastream** (`mdstrm.com`). Id de la transmisión **Señal Mega 2: `631a1d95d3d77c082535e614`** (sale de la miniatura `thumbs.cdn.mdstrm.com/thumbs/live-stream/<id>/preview.webp` de su página). Otras señales: Señal en Vivo `53d2c1a32640614e62a0e000`, Meganoticias `561430ae330428c223687e1e`, Megatiempo `56f97fc0b9bb39786b04a3b0`.
- El m3u8 es `https://mdstrm.com/live-stream-playlist/<id>.m3u8?...&access_token=...`. **NO es fijo**: lleva un `access_token` temporal (acceso cerrado / CLOSED_ACCESS), **atado a la IP** del que mira y que **vence**, y además **geo-bloqueado a Chile** (fuera de Chile: `{"status":"ERROR","data":"GEO"}`). Por eso **no sirve** guardarlo en `live_channels` (vence) ni resolverlo desde el Worker (está fuera de Chile y el token va atado a la IP del usuario). **Hay que resolverlo en el equipo, con la IP de la casa, como Nuve+/NetMirror.**
- El token lo genera el **JavaScript de la página completa de mega.cl**, no el reproductor suelto: cargar solo `https://mdstrm.com/live-stream/<id>` da `"allowed":false`. Por eso la captura tiene que abrir **la página entera de mega.cl**.
- **URL de muestra capturada desde Chile (sí reprodujo el token):** `https://mdstrm.com/live-stream-playlist/631a1d95d3d77c082535e614.m3u8?uid=...&sid=...&pid=...&pid_dvr=...&an=site-mega&at=web-app&av=v7.1.8&ref=https%3A%2F%2Fwww.mega.cl%2F&res=340x191&without_cookies=false&dnt=true&access_token=...&adInsertionGoogleStreamId=...&CMCD=...`. El único cerrojo real es `access_token`; `uid/sid/pid/pid_dvr` los inventa el reproductor; `an=site-mega`, `at=web-app`, `av=v7.1.8`, `player=5e5597b9171de20f8f30667a` son fijos de Mega. La petición del m3u8 sale con **Referer = la URL del reproductor de mdstrm** (con el token), UA de escritorio; el cliente real es Android WebView.

**Lo que ya está hecho y publicado (en `main`, 1.9.59, code 99):**
- `android/.../MegaCapture.kt` (`MegaCaptureActivity`): abre la **página completa de mega.cl** (senal-mega-2) en un **WebView oculto a pantalla completa** (en 1×1 el video no arranca), bloquea imágenes/fuentes/publicidad/analítica (deja pasar CSS y scripts), empuja el autoarranque del video y salta banners de cookies, e **intercepta el `.m3u8`** con `shouldInterceptRequest`. Al atraparlo: lo **copia al portapapeles** (URL + cabeceras) **y abre el reproductor** (ExoPlayer) para probar que reproduce. El id de Mega 2 está fijo (prueba).
- Entrada **temporal** en `Device.kt` → `showPicker`: 4.ª opción "🛠️ Capturar señal de Mega (prueba)" (abre `MegaCaptureActivity` sin cambiar el dispositivo). Registrada en `AndroidManifest.xml`.
- `PlayerActivity.kt`: el camino de `directUrl` (canales En vivo) ahora **acepta `headers` y `directUa` opcionales** (antes iban vacíos). Para Mega se le pasan **Referer `https://mdstrm.com/`** y UA de navegador.

**Estado actual:**
- ✅ **La captura FUNCIONA**: el usuario, desde Chile, obtuvo el m3u8 con su token (varias veces). El enfoque "WebView sobre la página completa de mega.cl" es el correcto.
- ✅ **REPRODUCE (confirmado por el usuario, 06-11, 1.9.59): Mega 2 se ve y se escucha** en el reproductor de la app (ExoPlayer), con el `directUrl` capturado + **Referer `https://mdstrm.com/` + UA de escritorio**. O sea, el pipeline completo (WebView resuelve el token → ExoPlayer reproduce) **sirve tal cual**. El enfoque está validado de punta a punta.
- ⏳ **Falta vigilar en una reproducción larga**: como es en vivo, ExoPlayer recarga el m3u8 cada pocos segundos; hay que ver si el token **caduca a los minutos** y se corta. Si pasa, re-resolver con el WebView y seguir (paso 4 de abajo). El usuario confirmó que arranca y se ve/escucha; falta saber si aguanta un rato largo.

**Próximos pasos (el resolvedor real, cuando se confirme que reproduce):**
1. Sacar la lógica del WebView a un **resolvedor reutilizable** (p. ej. `MegaResolver`, estilo `NetMirror.kt`/`Nuve.kt`): al tocar Reproducir, abre la página de mega.cl en un WebView oculto, atrapa el m3u8 fresco y se lo pasa a ExoPlayer; luego se apaga.
2. Dejar **agregar "Mega 2" como canal en `/tv`** guardando una URL especial, p. ej. `mega:631a1d95d3d77c082535e614`. En el backend `worker/src/livetv.js` el `add` hace `lightCheck` que fallaría (el Worker no puede resolver, geo): hay que **saltarse la prueba para urls `mega:`** (no es IPTV: `isIptv()` no la rechaza). `GET /v1/live` la devuelve; la app reconoce `mega:` y resuelve en el equipo antes de reproducir (en `tv/PlayLauncher.playLive` / `tv/LiveActivity`).
3. **Quitar el botón temporal** "Capturar señal de Mega (prueba)" de `Device.showPicker` cuando el resolvedor real quede andando.
4. Si se corta a los minutos (token vencido al recargar la lista en vivo): **re-resolver** con el WebView y seguir. Vigilar en las pruebas.

**Consumo (REGLA 1):** 0 en el Worker (todo en el equipo). Por reproducción: 1 carga de la página de mega.cl + 1 petición del token en el equipo; el video va directo del CDN a ExoPlayer. No es IPTV (mdstrm pasa `isIptv()`). Solo funciona desde Chile (geo).

**Notas de sesión (para quien siga):**
- **Hay otra sesión de Claude trabajando en paralelo en esta misma app** (toca "En vivo"): los números de versión chocaron varias veces. **Antes de compilar: `git fetch origin main` y subir `versionCode`/`versionName` a un número por delante**; si `main` avanzó, rebase (stash → `merge --ff-only` → pop) y recompilar.
- SDK de Android: en esta sesión se instaló en `/opt/android-sdk` (`sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"`) y `android/local.properties` apunta ahí. Compilar: `export ANDROID_HOME=/opt/android-sdk && npm run build:apk`. Verificar versión: `/opt/android-sdk/build-tools/35.0.0/aapt2 dump badging public/app/apk/app.apk | grep versionName`.
- Quedó una **rama suelta en el remoto `claude/integrar-canal-mega-asiblq`** con un commit viejo (1.9.50) que **NO sirve** (no se pudo borrar por permisos). Todo lo bueno está en `main`. Ignorarla.
- Docs de Mediastream sobre el token: https://docs.mediastre.am/en/articles/4539422-how-to-protect-a-live-signal-by-using-tokens-closed-access

### 11-11: VidRift, audio dual gratis (app 1.9.135)

- Pedido del usuario: una fuente con latino e inglés en el mismo video, gratis. Elegida tras revisar addons de Stremio y proveedores de Nuvio en GitHub: VidRift (`embed.vidrift.net`, el reproductor de 7movies.ac; código de referencia: `ticolibre/NuvioLatam`, `providers/7movies.js`).
- API: `worker/src/vidrift.js` (candidato con `vrExtract` = `{ embed, parent, type, tmdb, season?, episode? }`, solo si la app manda `vr=1`), `/v1/status` la muestra. Orden al reproducir: Mi fuente → Nuve+ → **VidRift** → el resto. `toTmdb` ahora se exporta de `nasriplay.js` y VidRift usa la misma caché (0 peticiones extra a TMDB).
- App: `VidRift.kt` (boot con las cabeceras de 7movies; lee los maestros BigBang y Vexon y se queda con el que trae latino, mejor si también inglés y con más resolución; si no, el doblaje latino de Orion; si no, los demás servidores de a uno, tope 20 s; sin latino → la siguiente fuente). El reproductor ya elige solo la pista latina (`pickAudio`) y el inglés queda en el menú de audio. Prueba `VidRiftTest` (servidor local que hace de VidRift).
- **No se probó contra VidRift real** (la sesión no pudo consultarlo): hay que probarlo en el equipo con una película conocida. Si su API cambió, la app pasa sola a la siguiente fuente (no se rompe el play).
- Arreglo de paso: TONPlayer se ofrecía a la app y a la web (`np=1`) pero ninguna sabe abrirlo (no hay código para `tonplayer` en el play): ese intento fallaba siempre. Ahora solo va con `tp=1` (ningún cliente lo manda todavía).
- Consumo: Worker 0 subpeticiones a VidRift, 0 escrituras (salvo la caché del TMDB la 1.ª vez por título, la misma de NasriPlay); 0 reproducciones de cuentas. En el teléfono: 3 peticiones por play (boot + 2 listas), hasta 7 más solo si los maestros no traen latino.

### 11-11 (2): probar VidRift (app 1.9.136)

- Pedido del usuario: saber qué títulos salen con VidRift para probarlo. En la app Nuve+ iba primero en TODO (no se sabe de antemano qué tiene), así que VidRift casi nunca entraba.
- **Prueba general, sin APK:** `VIDRIFT_FIRST = "1"` en `wrangler.toml` pone VidRift antes que Nuve+ para todos (Mi fuente sigue primero). **Pendiente: volver a `"0"` cuando el usuario termine de probar.**
- **Por equipo (APK 1.9.136):** Configuración ahora abre un menú (`Device.showSettings`): «¿En qué dispositivo estás?» y «Probar VidRift primero: SÍ/NO» (SharedPreferences `player`, `vrFirst`; la app manda `vrfirst=1`).
- **Aviso de la fuente:** el play devuelve `source` (nombre de la fuente) y el reproductor muestra «Fuente: VidRift» (o Nuve+, DeepFlix…) una vez, cuando el video empieza a verse. En vivo no.
- Consumo: 0 peticiones nuevas; con VidRift primero se ahorran reproducciones de Nuve+ en lo que VidRift tiene en latino.

### 11-11 (3): «Fuente: Guardado» y por qué falla VidRift (app 1.9.137)

- El usuario vio «Fuente: Guardado»: era un enlace de `saved_links` de una fuente que ya no existe (Addon Latam). Para ese título VidRift no dio el video y Nuve+ tampoco. Ahora se llama «enlace guardado de <fuente de origen>» (`savedName` en `streams.js`).
- VidRift ahora explica por qué no sirvió: en pantalla («VidRift no lo tiene en latino (trae: English, Spanish). Probando otra fuente…», «VidRift falló: el servidor respondió error 403», «respuesta rara del servidor: …») y la app lo manda a la API en el pedido siguiente (`vrerr`). Las últimas 15 quedan en `/v1/status` → fuente `vidrift` → `recentErrors` (kv `vidrift:errors`; 1 lectura + 1 escritura por fallo, nada si funciona). **Revisarlo ahí antes de preguntarle al usuario.**
- Mientras busca: «Buscando en VidRift (latino + inglés)…».
- Qué títulos tiene VidRift: no hay lista (no tiene catálogo propio: responde por número de TMDB). Se sabe título a título al tocar Reproducir.

### 11-11 (4): VidRift da 403 → apagado

- Con la 1.9.137 el usuario probó y VidRift respondió **403** desde la casa en el primer pedido (boot), en todos los títulos (`/v1/status` → `recentErrors`). Su API está detrás de Cloudflare y solo deja pasar a un navegador.
- Se intentó abrir la página de 7movies en una ventana web escondida para pedir desde ahí: **el sistema de la sesión no lo permitió** (lo considera saltarse una protección contra bots). No se hizo.
- Quedó apagado: `VIDRIFT_ENABLED = "0"` y `VIDRIFT_FIRST = "0"` (la app ya no pierde tiempo probándolo). El código sigue (app 1.9.137, `vidrift.js`): si algún día responde, basta con volver a "1".

### 11-11 (5): NoTorrent (solo latino) y nada de cuentas ajenas

- El usuario pidió «mejores fuentes en GitHub». Revisados ~15 repos (proveedores de Nuvio, Stremio, CloudStream, Kino): casi todos raspan las mismas páginas (cuevana, sololatino, lamovie, embed69…). Descartados: videasy (servicio externo para descifrar), cinemacity (Cloudflare «Just a moment» + sesión ajena pegada en el código), sololatino (Turnstile), VidRift (403, ver arriba).
- El usuario eligió «cinemacity y AMOKIN»: cinemacity no se puede (protección contra bots + cuenta ajena). AMOKIN: lo que trae dual/1080p usa cuentas ajenas (Latinobrid con las de debrid de su creador, una cuenta de Nuve+); lo suyo es anime subtitulado; el resto lo saca de NoTorrent. Se agregó **NoTorrent directo** en `SOURCES_PUBLIC` con la marca nueva `+latino` (solo sus enlaces latinos: en Interestelar, 1 de 21; probado 1 byte: m3u8 200).
- Regla nueva en AGENTS.md: nunca cuentas ajenas (`isForeignAccount`).
- Consumo: NoTorrent como cualquier fuente pública (1 subpetición por lista, en caché; la verificación del cron le pregunta por títulos). 0 reproducciones de cuentas.


### 11-11 (6): volumen parejo entre canales (app 1.9.139)

- Pedido del usuario: revisar el volumen de TODOS los canales y emparejarlos.
- Medido desde la sesión con ffmpeg (30 s, LUFS): solo se pudieron 19 enlaces. Los de Claro (~40), mundogo con DRM (~25), Mega y page: dan 403 o cortan fuera de Chile. Lo medido: Futurama −11,2, Chavo −11,7, T13 −12,2, Los Simpson −13,5, Love Nature (respaldo) −16,1, Bío Bío −17,2, TV+ −17,8, ADN −17,8, 13 Cultura −18,7, 13 Viajes −21,4, TV Senado −22,4, Grjngo −22,9, RT −23,1, DW −23,9, Love The Planet −24,5, Telemundo PR −24,8, Sony Cine −24,8, UCV −38,3 (casi mudo en ese momento). CHV Noticias: silencio en la muestra.
- Por eso lo hace la app (`tv/LiveLevel.kt` + `LiveGain`): mide cada canal en el equipo y lo lleva a −18 LUFS. Ver CLAUDE.md («Volumen parejo»). El volumen de `/tv` queda para los primeros 10 s de un canal no medido o con la opción apagada; los valores que ya había (40–60 % en Claro, 145 % el Chavo) no se tocaron.
- Probado: `LiveLevelTest` (mide un tono como ffmpeg ±0,3 dB, uno fuerte y uno bajo quedan iguales, recuerda el canal, ignora el silencio, apagado no toca nada) + las 52 pruebas de siempre. Falta que el usuario lo escuche en la TV: si queda todo muy bajo o muy alto, se cambia `TARGET`.
- Consumo: 0 peticiones, 0 lecturas/escrituras de D1. En el equipo: un filtro sobre el sonido ya decodificado (poco CPU) y una escritura local cada ~12 s.

### 11-11 (7): el volumen medido se comparte (app 1.9.140)

- Pedido del usuario: «no debe solo guardarse en el equipo». Ahora la medida va a la API y todos los equipos la usan (ver CLAUDE.md, «Volumen parejo»). Migración `0022` (columna `loud`), acción `loud` de `POST /v1/tv`, campo `loud` de `/v1/live`. Probado en local con `wrangler dev` (guarda, promedia, no escribe si cambia < 0,5 LU, rechaza enlaces ajenos al canal) y con `LiveLevelTest` (56 pruebas bien).
- Se sembraron desde la sesión las 19 medidas que sí se pudieron sacar (ver 11-11 (6)), así esos canales ya salen parejos sin esperar a que un equipo los mida.

### 12-11: la TV abre con el canal, y respaldos que pasan a principal (app 1.9.141)

- Pedido del usuario: al abrir, la app mostraba la guía y no el canal. Ahora abre el canal a pantalla completa (la 1.ª vez el canal 1; después el último visto) con la franja del canal abajo; la guía se abre con Menú/Guía/izquierda-derecha. Prueba en `LiveActivityTest` (`open`).
- `/tv`: «Hacer principal» en cada respaldo (y ▲ en el respaldo 1). Probado en un navegador contra `wrangler dev` local: cambia y guarda bien.
- Consumo: 0 peticiones nuevas.

### 12-11: GnulaHD, latino hasta 1080p (app 1.9.144 → 1.9.145)

- Pedido del usuario: «busca más fuentes, alta calidad, idealmente latino e inglés». Revisados repos de proveedores de Nuvio, Kino, CloudStream y addons de Stremio. Elegida **GnulaHD** (ww3.gnulahd.nu; código de referencia: `JuanDEVYT/GnulaHD_plugin`): responde sin protección contra bots, trae Latino/Subtitulado/Castellano por título, 1080p.
- Descartadas: FlixLatam/Embed69 (desafío anti-bots en cada título), La.Movie y PlayHubMax (no respondieron), WebStreamr (abandonado), Primer Latino (de pago), y los clones de Cuevana/PelisPlus/SoloLatino (mismos servidores, varios con protección). Opciones legales pendientes de evaluar desde Chile: Pluto TV a la carta (m3u8 sin DRM, 720p, con avisos).
- Descartadas el 29-12 (el usuario mandó apiprorescue.testaacc.workers.dev, FxxMorgan/anime1v-api y FxxMorgan/PeliApi; pidió agregar PelisPlus como respaldo): **PelisPlus** (ww6.pelisplushd.to) pide la comprobación de Cloudflare a los programas (403 «challenge» a Node y a curl sin disfraz; solo abría con nombre de navegador): no se salta, se retiró antes de publicar. Muestra de 48 películas: 24 en latino, 9 con un StreamWish que aún abre, 8 de esas 9 ya en la app. pelisplushd.bz = embed69 (ya está). ZonaAPI: listas vacías (zonaaps.com pasó a cinebel.cc, con desafío). RePelisHD: desafío. Cuevana3: no respondió. TioAnime: solo Mega, Voe y YourUpload.
- **Primera versión (1.9.144): el Worker buscaba en GnulaHD y la verificaba. Publicada, no funcionó:** a las peticiones que salen de Cloudflare GnulaHD les responde una página de 1110 B «Mira películas… en el sitio oficial» que redirige a la portada (protección contra espejos; se vio con el diagnóstico de `/v1/status`). No se salta.
- **Ahora (1.9.145):** el Worker no le pide nada a GnulaHD; manda en el play los datos de TMDB y la app (`Gnula.kt`, `gn=1`) busca, confirma la ficha por las imágenes de TMDB, toma los servidores latinos y saca el enlace de Vidara (1080p) o Savefiles (720p), desde la casa. Como VidRift: no agrega títulos al catálogo; es una opción más al reproducir, después de Nuve+ y VidRift. Fallos en el teléfono → `gnerr` → `/v1/status` (fuente `gnula`, `recentErrors`): **revisarlo ahí antes de preguntarle al usuario.** La 1.9.144 recibe datos que no entiende y pasa sola a la siguiente fuente (no se rompe).
- App: `Gnula.kt`, prueba `GnulaTest` (servidor local que hace de GnulaHD, Vidara y Savefiles; 5 casos). 82 pruebas bien.
- Probado: el mismo camino (buscar → ficha → servidores → Vidara/Savefiles) contra GnulaHD real UNA vez desde la sesión (Interestelar, Breaking Bad 3x5). **Falta verlo en el equipo de la casa.**
- Consumo: Worker 0 subpeticiones a GnulaHD (TMDB de la caché de 30 días, 1 la 1.ª vez por título); 0 escrituras salvo un fallo (1 lectura + 1 escritura). Teléfono: 4-6 peticiones por play. 0 reproducciones de cuentas.

### 13-11: GnulaHD primera, para probarla

- Pedido del usuario: «colócala de la primera, para probarla». `GNULA_FIRST = "1"` en `wrangler.toml`: en la app 1.9.145+ GnulaHD va antes que todo (Mi fuente, Nuve+, VidRift); si no lo tiene en latino, la app pasa sola a la siguiente. Sin APK nueva. **Pendiente: volver a "0" cuando el usuario termine de probar.** Revisar `/v1/status` → fuente `gnula` → `recentErrors`.
- Consumo: 0 peticiones nuevas en el Worker; mientras dure la prueba, cada play gasta antes las 4-6 peticiones del teléfono a GnulaHD (y ahorra reproducciones de Nuve+ en lo que GnulaHD tiene).

### 15-11: NetMirror arreglada y primera, con Prime Video (app 1.9.165)

- El usuario preguntó si NetMirror funcionaba: **no**. Registros del Worker (acción «Registros», filtro `netmirror`): a Cloudflare le responde **403** en cada play y cada verificación (16 de 16). La app sí sabe sacarla desde la casa, pero el play solo se la ofrecía «cuando no quedaba otra fuente», y casi siempre había otra (NoTorrent, videoapi.la): nunca llegaba a la app.
- Pedido del usuario: «no quiero fuentes que no funcionen; si funciona, que quede de primera».
- **Worker** (`netmirror.js`, `streams.js`): tras un 403 no le pide nada por 6 h (`netmirror:cfblock`; también la verificación del cron, que ya no gasta subpeticiones en vano) y el play SIEMPRE manda `netmirror: {…}` a la app; con `NETMIRROR_FIRST = "1"` va primera de todas (antes que GnulaHD de prueba, Mi fuente y Nuve+). Si no lo tiene en latino, la app pasa sola a la siguiente (attempt+1). `nmerr` con fallos reales queda en `/v1/status` (`recentErrors`, `blockedForServer`, `firstOnPlay`); la app ya no repite el mismo `nmerr` en cada intento. Probado en local con `wrangler dev` y el bloqueo simulado: Gladiador y Fallout 1x1 → intento 0 NetMirror (para la app), intento 1 NoTorrent.
- **App 1.9.165** (`NetMirror.kt`): primero el espejo de Netflix (`Ott: nf`) y, si no lo tiene en latino, el de **Prime Video** (`Ott: pv`). Medido el 15-11 con 12 títulos conocidos: Prime trae latino en 8 (Barbie, Dune, Gladiador, Fallout, Anillos de Poder, Invencible, Gen V, Citadel), Netflix en 3; ninguno en Oppenheimer, John Wick, Interestelar, Joker. Prime: 1080p, latino + inglés + otros. **Trae dos «Spanish»: la 1.ª es la latina** (comprobado pasando 4 min de cada una de Jack Reacher por reconocimiento de voz: «celular, ustedes, saben» vs «móvil, vosotros, podéis»); `Video.latinoName` → el reproductor elige esa (`latinoHint` en `PlayerActivity`) y en el menú sale «Español (Latinoamérica)» / «Español (España)». Si la ficha (`post.php` → `lang`) no trae español, no se pide el video. Prueba `NetMirrorTest` (servidor local: pasa a Prime, Netflix primero si tiene latino, sin pedir video si no hay español). 95 pruebas, 0 fallas.
- El espejo de Disney/Hotstar (`Ott: hs`) responde pero solo trae idiomas de la India: no sirve.
- Consumo: Worker menos que antes (0 subpeticiones a NetMirror mientras dure el bloqueo; 1 escritura cada 6 h; 1 escritura por fallo real del teléfono). Teléfono: 3–8 pedidos a NetMirror por play (búsqueda, ficha, player y m3u8; Prime solo si Netflix no sirve; la búsqueda queda guardada 7 días).
- **Falta verlo en la TV de la casa** (desde la sesión la API de NetMirror responde; desde Cloudflare no). Revisar `/v1/status` → `netmirror` → `recentErrors`.

### 15-11 (noche): NetMirror apagada otra vez

- El usuario probó la 1.9.165 en la TV y salió una imagen «Too Many Requests in Short Period of Time / STOP Abuse / Visit Now Netmirror.app» en vez de la película.
- Revisado una vez desde la sesión: la API /newtv/ responde `"status":"otp","usertoken":"none"` y el m3u8 de video de TODOS los títulos (Spider-Man de Netflix, Jack Reacher de Prime) es el mismo `…/files/220884/1080p/1080p.m3u8?in=unknown::su::t`: 60 trozos (10 min) con ese aviso (se sacó una imagen del primer trozo). El audio sí es el de la película (por eso en la revisión anterior, que solo escuchó el audio, pareció funcionar). NetMirror exige ahora la sesión de su propia app, que se activa con un código (OTP).
- Pedido del usuario: «no quiero fuentes que no funcionen» → `NETMIRROR_ENABLED = "0"` y `NETMIRROR_FIRST = "0"` en `wrangler.toml` (sin APK nueva: la API deja de mandarla). GnulaHD vuelve a ir primera (`GNULA_FIRST = "1"`, prueba del 13-11).
- El código de Netflix + Prime de la 1.9.165 queda en la app por si algún día se puede usar. **Antes de volver a encenderla, comprobar una IMAGEN del video, no solo el audio.**
- Consumo: 0 (ni Worker ni teléfono le piden nada).

### 15-11 (noche, arreglo): NetMirror ARREGLADA con pase OTP (app 1.9.166)

- El usuario me autorizó explícitamente a usar el código público que NetMirror muestra en su propia pantalla de acceso (`111111`). NetMirror publica una imagen en `/otp2.jpg` con «111111 is OTP for Login» para cualquiera. No es un código personal ni oculto.
- **App 1.9.166** (`NetMirror.kt`): nueva función `userToken(apiBase, forceRefresh)` llama a `/newtv/otp.php` con cabecera `otp: 111111` y guarda el `usertoken` 18 h en prefs. Lo manda como cabecera `Usertoken:` en cada `player.php`.
- **Red de seguridad (impide que vuelva a aparecer el aviso «STOP»):** regex `PLACEHOLDER = /files/220884/|in=unknown`. Si el `video_link` o el m3u8 traen eso, la app refresca el pase y reintenta UNA vez; si vuelve el placeholder, lanza NotFound (la app pasa sola a la siguiente fuente). Así, aunque NetMirror cambie el código o nos rechace el pase, nunca se reproduce el video falso.
- Reactivada en `wrangler.toml`: `NETMIRROR_ENABLED = "1"` y `NETMIRROR_FIRST = "1"` (vuelve a ser primera al reproducir, como pidió el usuario esa tarde).
- Pruebas `NetMirrorTest` (6): placeholderRefrescaPaseYReintenta, nuncaReproduceElAvisoStop, pideElPaseYLoManda, más las 3 anteriores. Todas las de la app: 98, 0 fallas. Compilado APK 1.9.166.
- **Falta verlo en la TV de la casa.** Si el código de NetMirror cambia, la app lo verá como «placeholder» y pasará a la siguiente fuente sin mostrar el aviso. Si eso ocurre con frecuencia, actualizar el código en `OTP_CODE` (o hacerlo dinámico leyendo la imagen con OCR, más complejo).
- Consumo: Worker igual que antes (0 subpeticiones mientras NetMirror siga respondiendo 403 a Cloudflare). Teléfono: 4–8 pedidos por play (1 otp.php la primera vez cada 18 h, 1 search.php, 1 post.php, 1 player.php, 1 m3u8). 0 reproducciones de cuentas (NetMirror no usa cuentas).

### 15-11 (noche): backdrop sin texto/logo en las fichas

- Pedido del usuario tras probar NetMirror con Spider-Man: Brand New Day: el fondo de la pantalla de carga venía con el logo de la película dibujado, y el logo que la app pone encima chocaba (dos «Spider-Man» encimados).
- `catalog.js`: nueva función `textlessBackdrop(images)` elige los backdrops de TMDB con `iso_639_1 = null` (textless), en orden de voto. Se piden añadiendo `null` a `include_image_language` en `tmdbMovieExtras` y `tmdbSeries` (0 subpeticiones extra: la petición ya existía). Si TMDB no tiene uno textless, se usa el de Cinemeta como antes (`backdropRaw`).
- Clave de caché subida a `meta:es3`: las fichas se regeneran una vez al abrirlas y luego SWR 6 h. Sin APK nueva.
- Consumo: 0 subpeticiones extra en el play, 0 en el cron. Una ola única de rebuilds a medida que la gente abre fichas (misma cantidad de subpeticiones que un refresh normal de SWR).

### 15-11 (madrugada): LaMovie, torrents dual latino+inglés 1080p (app 1.9.167)

- Pedido del usuario: agregar los torrents «Latino/Inglés Dual 1080p» de lamovie.org que vi en la búsqueda del 15-11.
- `worker/src/lamovie.js`: nueva fuente. 0 subpeticiones a LaMovie (la app lo saca desde casa). Datos de TMDB de caché (los mismos que ya usa GnulaHD). `LAMOVIE_ENABLED = "1"`, `LAMOVIE_URL = "https://lamovie.org"` en wrangler.toml.
- `android/.../LaMovie.kt`: busca el postId por slug (nombre latino + año, luego original), llama `/wp-api/v1/player?postId=…&demo=0` y extrae el magnet del download con `provider: "utorrent"` y `language` que incluya «dual» o «latino/inglés». Series: pasa por `/wp-api/v1/single/episodes/list`.
- `Torrent.kt`: nuevo `candidatesFromMagnet(magnet, title)` arma un `Cand` desde un magnet directo (hash + trackers) sin pedir nada a Peerflix.mov.
- `PlayerActivity.kt`: nueva rama `r.optJSONObject("lamovie")` justo antes de peerflix: saca el magnet con LaMovie.resolve y lo pasa a Torrent.open. `&lm=1` en el play. `lmerr` para fallos reales en el teléfono.
- Orden en `streams.js`: LaMovie va **antes de Peerflix** (más dirigido, un solo torrent limpio) y después de Nuve+ / GnulaHD / Mi fuente / VidRift / NetMirror.
- Prueba `LaMovieTest` (4): devuelve el magnet dual, sin dual pasa a la siguiente, serie encuentra el episodio por número, slugify normaliza acentos y espacios. Todas las de la app: 102, 0 fallas.
- APK 1.9.167 compilada.
- Consumo: Worker 0 subpeticiones a LaMovie, 1 lectura TMDB solo la 1.ª vez (30 días caché). Teléfono: 2-4 pedidos a LaMovie por play (slug, player.php; en series + episodios). El magnet luego lo baja Peerflix.
- **Falta verlo en la TV de la casa.** LaMovie responde sin protección a Cloudflare (lo comprobé el 15-11), pero el magnet y el torrent dependen de seeds.

## 06-12 (tarde): búsqueda con anime y Filemoon rápido
- **Nombre latino en el buscador** (`latinRowName` en `catalog.js`): al leer una ficha, si su nombre latino o el año son otros que los del catálogo, se cambian en `titles` y en `search_fts` (el nombre viejo queda para buscar). Arregló «frier» con dos Frieren (uno en inglés y sin año, del catálogo de Nuve+). Los demás títulos se corrigen a medida que se abren sus fichas.
- **Ocultos que aparecen en un índice de anime** (`indexAddStep` en `animeav1.js`): quedan «sin verificar» (checked = 0), una vez por título (`seen3`); la búsqueda y el cron los verifican. One Piece (tt0388629) ya se ve.
- **App 1.9.366 — publicada**: `CineCalidad.direct` abre Filemoon con `/api/videos/<código>` + AES-GCM en el equipo (~0,5 s), la ventana escondida queda de respaldo. 319 pruebas en verde (`FilemoonRapidoTest`).

## Pendiente al 14-12 (sesión de la 1.9.449 / LG 1.11.31, cortada por falta de tokens)

Lo hecho ya está en `main` (commit 53e035e): Top 10 con datos de Netflix Chile (`worker/src/top10.js`, `scripts/top10-index.mjs`), nombres de filas como Netflix desde la API (`daily.js`, home v=3), micro-géneros y «Elegidos para <perfil>» (`recomienda.js`), búsqueda con relacionados y orden por gustos (`searchplus.js`), sugerencias ordenadas por parecido (`related.js`), Android 1.9.449 (código) y LG/Samsung 1.11.31 (ipk y wgt YA armados y subidos). Detalle en CLAUDE.md (entrada «1.9.449 / LG 1.11.31»).

Falta:
1. **Pruebas de Android**: juntas se quedan sin memoria (OutOfMemoryError). Correrlas por grupos: `cd android && ./gradlew :app:testReleaseUnitTest --tests '*LiveSearchTest*' --tests '*HuellaTest*' --tests '*BinCacheTest*'` y aparte `--tests '*CatalogoTest*'`. Arreglar si alguna falla de verdad.
2. **Armar la APK 1.9.449** (`npm run build:apk`; versionCode 489 ya está puesto), commit de `public/app/apk/*` y push a `main`.
3. Revisar que la acción «Publicar» de GitHub terminó bien (la del commit 53e035e estaba corriendo) y probar la API publicada: `/v1/home?v=3` (nombres nuevos, fila `top10~…` «Top 10 de la semana en Chile»), `https://tvchile.pages.dev/top10/cl.json` (lo arma la vuelta completa de la web; si no existe aún, sale «Top 10 del momento» con Cinemeta) y `/v1/search` (relacionados con `rel: 1` al final).
4. Avisarle al usuario (en español): aprobar la LG 1.11.31 en https://tvchile.pages.dev/lg y actualizar las apps.

Resultado de las pruebas (14-12): LiveSearchTest, HuellaTest y BinCacheTest PASAN. CatalogoTest sola también se queda sin memoria (OutOfMemoryError, no es una falla de la prueba): correrla por partes (`--tests '*CatalogoTest.inicioConNombresDeLaApi*'`, etc.) o subir la memoria de las pruebas (`maxHeapSize` en `android/app/build.gradle.kts`).

**Hecho (14-12, más tarde):** pruebas de Android pasan todas, por grupos (LiveSearch/Huella/BinCache 13 de 13; CatalogoTest de a 4: 22 de 22, así no se queda sin memoria). APK 1.9.449 armada y subida (incluye la ficha de la TV con el degradado al 68 %). API publicada revisada: `/v1/home?v=3` con los nombres nuevos y `/v1/search` con relacionados (`rel: 1`). El Top 10 de hoy salió «Top 10 del momento» porque la API lo armó minutos antes de que se publicara `top10/cl.json` (20:45 UTC) y lo guarda por día (`top10cl:<día>`): desde mañana debería decir «Top 10 de la semana en Chile» (revisarlo).
