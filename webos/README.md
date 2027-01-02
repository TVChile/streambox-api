# App para TV LG (webOS) — documentación del port

Pedido del usuario (08-12): «portear la app a .ipk para una TV LG», partiendo por **En vivo**, documentando todo y
teniendo en cuenta que **se porta TODA la app** (no solo En vivo) y **con exactamente el mismo diseño, no otro**.

## Por qué hay que reescribirla (y no convertirla)

Las TV LG usan **webOS**, que no corre apps de Android. Una app de webOS es una página **HTML + CSS + JavaScript**
empaquetada en un `.ipk`. Por eso la app de Android (Kotlin, ExoPlayer, Glide, TDLib, libtorrent…) no se puede pasar
tal cual: cada pantalla se vuelve a escribir en web, **copiando medidas, colores y comportamiento** de la de Android TV
(`android/app/src/main/java/dev/tvchile/app/tv/` y `res/layout/*tv*`). La API, la guía de Pages y las imágenes son
las mismas: la app de LG no gasta nada nuevo (REGLA 1).

## Cómo se arma y se instala

- Código: esta carpeta (`webos/`). Medidas en «dp de TV» (1 px del CSS = 1 dp de Android); `js/scale.js` hace lo mismo
  que `TvScale.kt` (caben 540 dp de alto y 1200 de ancho; en una TV 1920x1080 el escenario mide 1200x675 ×1,6).
- Armar: `npm run build:ipk` → `public/app/lg/tvchile.ipk` + `version.json` (lo hace `scripts/build-ipk.mjs`, sin las
  herramientas de LG: un `.ipk` es un archivo `ar` con `debian-binary`, `control.tar.gz` y `data.tar.gz` con la app en
  `usr/palm/applications/tv.chile/`). Antes de armar una versión nueva, subir `version` en `appinfo.json`.
- Se publica con la web (`npm run deploy:web` o el flujo de GitHub al cambiar `public/app/`): página
  https://tvchile.pages.dev/lg (con instrucciones) y el archivo `/lg/tvchile.ipk`.
- Instalar: modo desarrollador de LG (app «Developer Mode», cuenta gratis de LG, `ares-install`; la sesión dura hasta
  1000 h en las TV al día, antes 50 h, y al acabarse se borran las apps) o Homebrew Channel en una TV rooteada (no vence).
- **Canal caído y sin internet igual que Android (1.1.3, pedido del usuario 08-12: «tiene que ser 100 % igual a la apk»):** `js/net.js` = `NetWatch.kt` + `OfflineBadge.kt`: si hay internet lo dice el sistema de la TV (`luna://com.palm.connectionmanager/getStatus`, suscrito; en el PC `navigator.onLine`), 0 peticiones. Si un canal falla sin internet no se reintenta ni se da por caído: «Sin conexión a internet» / «<canal> vuelve solo apenas regrese la conexión.» y, cuando el sistema avisa que volvió la conexión, el canal se reabre solo al vivo a los 1,5 s (también si quedó el aviso de caído o con error). Píldora «Sin internet · Reconectando» abajo al centro tras 4 s sin internet (mismas medidas, colores e ícono). Canal caído con internet: «Señal temporalmente caída» + el texto en dos líneas y el audio `media/canal_caido.mp3` a los 20 s y después cada vez el doble desde que termina (hasta 5 min); se corta al cambiar de canal o dejar la app. Probado en Chromium (sin red al abrir, vuelta de la red, canal con 404).
- **Canales FLV en vivo (1.1.2, pedido del usuario 08-12: «no reproduce los canales de Los Simpson ni Futurama, que son .flv»):** el reproductor de la TV no abre FLV en vivo. Ahora `js/player.js` los lee con **mpegts.js** 1.8.2 (`lib/mpegts.js`, licencia Apache 2.0): baja el FLV (H.264 + AAC), lo convierte y se lo pasa al `<video>` por MSE (sin worker, atraso máximo 8 s, alcanza el vivo si se queda atrás). Sirve para Los Simpson, Futurama y El Chavo (`vaughnsoft.net`, CORS abierto; solo responde a agentes de navegador, como el de la TV). Si la TV no tiene MSE, se prueba directo como antes. Probado en Chromium (imagen y avance). 0 Worker/D1.
- **Renovación del modo desarrollador, en silencio (1.4.1, pedido del usuario 08-12: «abrir la app Developer Mode es
  muy invasivo, lo van a ocupar adultos mayores»; reemplaza a la de la 1.1.1, que abría esa app en pantalla):**
  `js/devmode.js` + métodos `devRenew`/`devStatus` del servicio. Como mucho 1 vez al día, 20 s después de abrir la app,
  el servicio pide la renovación por dentro, sin mostrar nada: primero al servicio oficial de la app Developer Mode
  (`luna://com.palmdts.devmode.service/resetSession`, responde `recreated`) y, si webOS no lo deja, lee el código de
  sesión de la TV (`/var/luna/preferences/devmode_enabled`) y le pide a LG lo mismo que el botón «Extend»
  (`developer.lge.com/secure/ResetDevModeSession.dev?sessionToken=…`); cuánto queda, con `devSessionTimeStatus` o
  `CheckDevModeSession.dev`. Nunca sale un aviso solo: en Configuración → Actualizaciones → «Modo desarrollador» se ve
  «Quedan N días» y OK lo renueva al momento (también en silencio). Así lo hacen lg-devmode-forever y
  gabe565/webos-dev-mode. Sin root no hay forma de dejar la .ipk para siempre. **Sin probar en una LG.** Probar en el PC: abrir `webos/index.html` en Chromium (las teclas
  Enter = OK, Esc = Atrás, G = Guía).
- **Si el servicio no puede bajar la versión nueva (1.11.89, 29-12; reporte «bajar: EPROTO»):** la baja la propia app (el navegador de la TV) y se la entrega al servicio en pedazos (`updPut`: comprueba tamaño y SHA-256 igual). Una TV pegada en una versión anterior a la 1.11.89 necesita instalarse a mano una vez. Y el reporte `caido` trae `sonda`: qué responde cada enlace del canal al salir el aviso.
- **Se actualiza sola, EN SILENCIO y sin aprobación (1.11.56, 19-12, pedido del usuario: «que se actualice solo sin molestar al usuario, sin que se dé cuenta incluso» y «en LG sin la aprobación»):** `GET /v1/lgupdate` entrega siempre la versión más nueva (la sección de aprobar de /lg se quitó). `js/updater.js`: al abrir y al volver a la app (como mucho 1 vez cada 6 h) el servicio la baja de fondo (`updDownload`), sin cuadro. Cuando la app queda atrás (`visibilitychange` oculta: Home, otra entrada, apagar la TV, salir con Atrás —`platformBack` la deja atrás—) avisa `updLeft` y el servicio la instala pasados 90 s (mismo `doInstall` de `updInstall`), salvo que la app vuelva (`updBack`) o que webOS diga que la app está al frente (`getForegroundAppInfo` por `luna-send-pub`); si la app se cierra del todo (se corta la suscripción a `start`), al tiro. Mientras instala, una actividad (`activityManager`) mantiene vivo el servicio; el instalador propio tiene 2 min de tope. Una falla queda en `/tmp/tvchile-upd-err.txt` y la app la reporta al volver (`updStatus`, /v1/diag «actualizar»); con 3 fallas en la misma versión deja de intentar en silencio (queda Configuración → «Buscar actualizaciones», que sí pregunta). El pedido del panel /familias también es en silencio. Probado con una TV simulada en node; **sin probar en una LG.** Las TV con 1.11.55 o anterior muestran UNA vez su cuadro «Actualizar ahora». Historia:
- **Se actualiza sola, con aprobación en /lg (1.9.0, pedidos del usuario 09-12: «que se baje automáticamente la ipk nueva y le aparezca el mensaje ya para actualizar», «súper simple para personas que no saben usar tecnología» y «quiero yo en el panel aprobar primero esa versión nueva; si no he aprobado ya 3 seguidas, que se envíe sola igual»):** `npm run build:ipk` deja además `lg/tvchile-<versión>.ipk` y `lg/versions.json` (las últimas 6). En https://tvchile.pages.dev/lg → «Actualizar las TV» se aprueba cada versión (`POST /v1/lgupdate`, `worker/src/lgupdate.js`, kv `lgupdate`). La TV (`js/updater.js`) pregunta `GET /v1/lgupdate` al abrir la app y al volver a ella (como mucho 1 vez cada 6 h): recibe la aprobada o, si hay 3 o más sin aprobar, la más nueva. Si es más nueva que la instalada, el servicio la baja a `/tmp` y comprueba tamaño y SHA-256 (`updDownload`); ya bajada sale un cuadro grande «Hay una versión nueva · Actualizar ahora / Más tarde» (nunca sobre una película: espera a que se cierre el reproductor; «Más tarde» vuelve a preguntar en ~20 h) y «Actualizar ahora» la instala con el instalador del modo desarrollador (`luna://com.webos.appInstallService/dev/install`, el de Homebrew Channel; `updInstall`): «Actualizando… no apagues la TV»; webOS cierra la app al terminar y hay que volver a abrirla. Configuración → «Buscar actualizaciones» hace lo mismo al momento. La 1.9.0 se instala a mano una vez. **Sin probar en una LG.** Consumo: 1 petición a la API cada 6 h por TV (0 lecturas de D1 casi siempre) y ~0,7 MB de Pages por versión.
- Nombre interno `tv.chile` (el mismo `applicationId` de Android) y nombre visible «TV Chile» (la misma excepción de la
  marca blanca que la app de Android).

## Mapa Android → LG

| Android TV | LG (webOS) | Estado |
|---|---|---|
| `TvScale.kt` | `js/scale.js` | Hecho |
| `Api.kt` (config.js, `/v1/live`, lista guardada) | `js/api.js` | Hecho (sin huella ETag: el navegador revalida solo) |
| `Epg.kt` (guía semanal, emparejado por tvg-id / dirección, AHORA/A CONTINUACIÓN) | `js/epg.js` | Hecho (guardada en el equipo, cada 1 h) |
| `LiveActivity.kt` + `activity_tv_live.xml` + `item_live_row2.xml` | `js/live.js` + `css/app.css` | Hecho (ver detalle abajo) |
| `LiveFallback.kt` (respaldos, el que funcionó 3 h) | `js/player.js` | Hecho |
| `Mega.kt`, `LiveResolve.kt`, `SimChannel.kt`, `NetMirror.byId` | `js/resolve.js` + servicio | Hecho (1.1.0, sin probar en una LG) |
| `LiveRewind.kt`, `LiveTimeshift.kt`, `LivePreheat.kt`, `LiveGain` | `service/service.js` + `js/player.js` + `js/live.js` | Hecho (1.1.0, sin probar en una LG) |
| `LiveDrm.kt` (ClearKey con claves, Widevine/PlayReady por servidor) | `js/player.js` con Shaka Player | Hecho (sin probar en una LG) |
| `TvSidebar.kt` (menú lateral) | `js/sidebar.js` + `js/app.js` | Hecho |
| `LiveClock.kt` (reloj, estilo Cristal) | `#liveClock` | Hecho (solo el estilo de fábrica) |
| `TvActivity` (Catálogo), `TvAdapters.kt` | `js/catalog.js` | Hecho (1.2.0) |
| `DetailActivity` (ficha en dos niveles) | `js/detail.js` | Hecho (1.2.0) |
| `SearchActivity` + `SearchKit.kt` (teclado propio) | `js/search.js` | Hecho (1.2.0) |
| `Api.kt` (inicio, fichas, `arrange`), `CatalogUi.kt`, `MyList.kt`, `Because.kt`, `ContinueWatching.kt` | `js/catalog-data.js` | Hecho (1.2.0) |
| `PlayerActivity` (películas y series), `ErrorScreen`, `PauseScreen`, `NextCard` | `js/vod.js` | Hecho (1.3.0, ver abajo) |
| `NetMirror.kt`, `Gnula.kt`, `VidRift.kt`, `Videoapi.kt`, `CineCalidad.direct`, `MovieDays.kt` | `js/resolve.js` (NetMirror) + `js/sources.js` | Hecho (1.3.0, por el servicio) |
| `SettingsActivity` (Configuración) + `LiveClock.kt`, `TextSize.kt`, `PlayerOptions.kt` | `js/settings.js` | Hecho (1.4.0) |
| `Nuve.kt` | `js/sources.js` + servicio (`/f` con `nr=1`) | Hecho (1.10.0, probado con un servidor de mentira) |
| `VideoStart.kt` (comienzo guardado) | `js/prep.js` + servicio (`/pre`) | Hecho (1.10.0) |
| Subtítulos internos de MKV/MP4 (ExoPlayer) | `service/embsubs.js` + `js/subs.js` | Hecho (1.10.0) |
| `Torrent.kt` (libtorrent), `LaMovie.kt` | `service/torrent.js` + `js/sources.js` | Hecho (1.10.0, motor propio, sin compartir) |
| `Telegram.kt` (TDLib) | `service/tg.js` (MTProto propio) + `js/sources.js` | Hecho (1.10.0, **sin probar contra Telegram**) |

### En vivo: lo que ya está igual que en Android

- Abre en el último canal visto, a pantalla completa, imagen estirada, con la franja abajo (sale cuando el canal ya se
  ve, 1.9.154) que se esconde a los 8 s.
- Arriba/abajo y CH+/CH− cambian de canal (abajo = siguiente); izquierda/derecha no hacen nada; números del control
  van directo (0 → canal 1, mayor que el último → el último; con la guía abierta solo marcan el canal en la guía).
- OK: canales recientes (franja arriba, fila abajo con «Guía de TV» primero, completada con los primeros canales,
  sombras suaves, se cierra a los 8 s, el reloj se esconde mientras tanto).
- Guía: fondo negro con la luz suave del canal arriba a la derecha (foto chica del video cada 1,5 s), recuadro de
  arriba con alto fijo, logo blanco al lado de «ESTÁS VIENDO»/«EN VIVO», descripción cortada en el último punto que cabe,
  categorías en píldoras, filas de 3 bloques con el elegido en `#222933` y borde azul, barritas azules en el que suena,
  elegido siempre al centro sin espacio vacío en los extremos y sin animación, vuelta de arriba a abajo, GUÍA lleva a
  las categorías y vuelve, izquierda abre el menú lateral.
- Pantalla de carga (imagen del programa oscurecida y desenfocada, logo blanco que respira, número arriba a la
  izquierda) y canal caído («Señal temporalmente caída», sin abrir la guía).
- Atrás: cierra la guía / recientes / franja; con nada abierto vuelve al Catálogo (si es la base) o pide «Presiona Atrás otra vez para salir».
- Volver a la app tras más de 1 min: el canal se vuelve a abrir al vivo.

### El servicio de la app (`service/`, 1.1.0, 08-12)

El navegador de la TV no deja poner las cabeceras «Referer», «Origin» ni «User-Agent», ni guardar el video ya visto.
Por eso el `.ipk` trae un **servicio de webOS** (`service/service.js`, Node.js de la propia TV, escrito en ES5 porque las
TV viejas traen Node 0.12) que hace de intermediario **solo en la misma TV** (escucha en `127.0.0.1:47811`). La app se
suscribe a `luna://tv.chile.service/start` (`js/local.js`) y, mientras siga suscrita, webOS no lo apaga.
`scripts/build-ipk.mjs` lo pone en `usr/palm/services/tv.chile.service/` y lo anota en `packageinfo.json`.

| Qué | Cómo (servicio + app) | Android |
|---|---|---|
| Cabeceras por canal (24 Horas, ESPN Premium) | `/v`: el video y las listas pasan por el servicio con las cabeceras; las listas se reescriben para que cada trozo también pase | `headers` de `/v1/live` |
| Mega 2, Meganoticias (`mega:`) | `js/resolve.js` `Mega`: llave de la página (`/f`, corta al encontrarla) → token de `api-sitios.megamedia.cl` (antes `api.mega.cl`) (con `Origin`) → m3u8 de mdstrm con `Referer` (enlace 1 h, llave 20 min) | `Mega.kt` (camino rápido) |
| `page:` sin enlace guardado | `PageResolve`: m3u8 escrito en la página o en hasta 2 reproductores (iframes); el que sirvió se guarda sin vencimiento | `LiveResolve.kt` (sin la ventana escondida) |
| Heidi y Mundo Natural (`sim:`) | `Sim`: grilla de Pages, cada TV calcula el capítulo con su reloj; Mundo Natural saca cada capítulo de NetMirror por id (`NetMirror.byId`, pase público) y el servicio deja solo el audio latino y la mejor calidad (`&al=`) | `SimChannel.kt`, `SimMaster.kt` |
| Pausar y retroceder | El reproductor de la TV no deja ir atrás en un canal en vivo, así que el servicio entrega el canal **diferido**: guarda los trozos vistos y, con `/delay` y `/pause`, entrega la lista «de hace N segundos»; en pausa o atrasado sigue bajando lo nuevo (tope 120 MB / 30 min). Barra «A · tres botones grandes» (Volver 30 s, Pausar/Seguir, En vivo y, en simulados, Capítulos) y aviso «En pausa / Atrasado» arriba a la izquierda. Teclas Play/Pausa, Retroceder y Adelantar del control | `LiveRewind.kt`, `LiveTimeshift.kt` |
| Precarga del canal siguiente | Con el canal ya a la vista, cada 20 s el siguiente (en la dirección del zapping) y el anterior: conexión abierta y lista principal lista 60 s (`/warm`) | `LivePreheat.kt`, `LiveMaster.kt` |
| Canales de Mega y `page:` al instante (1.11.117) | Enlaces de Mega siempre al día (`Mega.keep`) y, en el servicio, su lista principal, la de la calidad de partida y el primer trozo en memoria (`/warm` con `c` y `seg`): también al marcarlos en la guía o con números | `LiveHead.kt`, `Mega.kt` |
| Volumen del canal sobre 100 % | Sonido por la página (Web Audio, ganancia + compresor), solo para canales que pasan por el servicio. Si la TV no pasa el sonido por la página (silencio), se recuerda (`gainBroken`) y queda en 100 % | `LiveGain` |

Sin el servicio (PC, o si la TV no lo arranca) todo sigue como en la 1.0: esos canales usan sus respaldos. Probar en
el PC: `node webos/service/service.js` y abrir `index.html` en Chromium (el Chrome nuevo también reproduce HLS solo).
Con `TVCHILE_DEBUG=1` el servicio anota cada lista y trozo que entrega.

**Sin probar todavía en una LG de verdad** (08-12): el servicio (que webOS lo arranque y deje escuchar en 127.0.0.1),
el reproductor de la TV con el canal diferido, y el volumen por Web Audio. Mega/Meganoticias y 24 Horas solo responden
desde Chile. Consumo (REGLA 1): 0 Worker/D1 extra; a los servidores de video, los mismos pedidos (en pausa, antes).

### En vivo: diferencias que quedan (para la próxima)

- `page:` cuyo m3u8 solo aparece al reproducir con JavaScript (Android abre una ventana escondida): en LG no.
- Reserva/vista previa del recuadro (un 2.º video: muchas LG solo decodifican uno a la vez y podría cortar el canal) y
  modo liviano: no. Los logos blancos ya salen en SVG cuando el canal lo tiene (`whiteLogoSvg`).

### En vivo 1.8.0 (09-12, pedido del usuario: «sigue»)

- **Canales bloqueados por país** (`js/liveproxy.js` = `LiveProxy.kt`): a un enlace de un dominio de `hosts` (hoy
  dish.akamaized.net) se le saca el proxy que trajera y se arma una variante por cada proxy de `proxies.json` (Pages,
  revisado cada 12 h y guardado en el equipo); el sistema de respaldos prueba el 1.º y, si no parte, el siguiente.
  Cambiar o sumar un proxy es editar `public/app/proxies.json` (sirve para Android y LG). Sin probar en una LG: si el
  proxy no deja leer al navegador (CORS), Shaka no podrá abrir el `.mpd`.
- **Pausar y retroceder en canales DASH** (`.mpd`, Shaka): el propio manifiesto guarda una ventana hacia atrás
  (`timeShiftBufferDepth`) y Shaka deja moverse dentro de ella (`dashRange` en `player.js`): pausa, «Volver» 30 s y
  «En vivo» (`goToLive`), sin el servicio. Si la ventana del canal es muy corta (< 8 s), no hay pausa.

### Catálogo, ficha y búsqueda (1.2.0, 08-12)

- **Secciones** (`js/app.js`): la base es el Catálogo (de fábrica, desde la 1.11.17) o En vivo (si se elige en Configuración) y las demás van encima (fondo negro). Al salir de En vivo el canal
  queda en pausa y, si se vuelve después de más de 1 min, se abre de nuevo al vivo (como `LiveActivity.onStop`/1.9.160).
  El botón GUÍA (o ROJO) abre la guía desde cualquier sección. Atrás: ficha → de donde se abrió; Catálogo → 1.ª fila y
  después la base; Búsqueda → la base. Tocar en el menú la sección en la que ya se está vuelve a su comienzo.
- **Catálogo** (`js/catalog.js`): mismas filas y nombres que `Api.arrange` (Destacados, Top 10, temas del día…), más
  «Continuar viendo», «Mi lista» y «Porque viste…» del equipo. Portada con fondo a pantalla completa, logo, datos e
  IMDb; se va al bajar a la 2.ª fila (1.9.237). La tarjeta enfocada se abre a lo ancho con imagen y logo juntos
  (1.9.378/380); la fila queda anclada y se desliza por debajo; sin animación con la flecha mantenida. Inicio guardado
  en el equipo con huella (304), fichas pedidas de a 12 con el foco quieto (`/v1/details?ids=`).
  **1.11.53 (17-12, como Android 1.9.488; el usuario: «el catálogo se recarga y se pierde el foco»):** lo que llega de
  fondo (inicio de internet, novedades, cambios de /mifuente o de la familia) ya no rearma el Catálogo mientras se
  navega: tras la primera tecla se guarda y se pone al dejar el Catálogo (`bgRender`, `pending`); antes de tocar nada,
  al instante; y si llegó lo mismo que se ve (`rowsSig`), no se rearma nada.
- **Ficha** (`js/detail.js`): medidas de `disneySizes` (`u(px) = px · alto/600`), fondo desde el 28 % con el degradado
  coseno hasta el 95 %, línea de etiquetas (año, edad, duración/temporadas, IMDb), géneros, sinopsis cortada en una
  frase (nunca «…»), botones REPRODUCIR/CONTINUAR, REINICIAR, TRÁILER (YouTube de la TV) y Mi lista; pestañas
  EPISODIOS · SUGERENCIAS · DETALLES con lo de la pestaña asomándose; nivel 2 con temporadas y episodios o sugerencias.
- **Búsqueda** (`js/search.js`): teclado propio (Ñ, 123, Espacio, Borrar), búsquedas recientes y sugerencias para
  completar bajo el teclado, categorías y «Sugerencias para ti» sin escribir, resultados en 5 columnas todos juntos una
  sola vez, aviso «Mostrando resultados para…» si la API corrigió lo escrito.

**Diferencias con Android que quedan:**
- (Desde la 1.7.0 la búsqueda también pregunta a GnulaHD y NetMirror y están las filas «Películas/Series nuevas»: ver abajo.)
- El fondo de la ficha usa el elegido por la API (`backPick`), si no el de Cinemeta: la LG no analiza imágenes (`BackPick.kt`).
- «Voz»: usar el botón del micrófono del control de LG (escribe en el campo).

### Películas y series (1.3.0, 08-12)

- **Reproductor** (`js/vod.js`): todo se dibuja en una caja de 960x540 (los dp de Android en una TV de 1080p) escalada
  al escenario, así las medidas son las de `player_controls_tv.xml`. Pantalla de carga con el fondo al 60 % y el logo
  que se llena de izquierda a derecha con el avance real (1.9.363); controles «A2» (logo + «T1:E1 · nombre», barra
  azul con lo visto y lo que queda, botones redondos: pausa, −10, +10 | episodios, siguiente, audio y subtítulos,
  velocidad); ±10 s con las flechas (los toques seguidos se juntan en un salto); pantalla de pausa a los 5 s
  (`PauseScreen.kt`); panel de episodios por temporada a la derecha; tarjeta «Siguiente episodio» en los últimos 40 s
  (se llena en los últimos 15 s) y «¿Sigues viendo?» tras 3 seguidos; error como Netflix (`ErrorScreen.kt`, nunca
  nombra fuentes); «Continuar viendo» en el equipo con el mismo formato que Android (`continueWatching`).
- **Fuentes**: el play se pide con `nm=1&gn=1&vr=1&cc=1&va=1&md=1&hs=1` y la elegida y las de la carrera se sacan A LA
  VEZ en la TV (gana la de más arriba que esté lista; si fallan todas, la siguiente opción de la API). NetMirror
  (`js/resolve.js`, Netflix y Prime), GnulaHD (Vidara, Filemoon, Savefiles), VidRift, videoapi.la / Vimeos (GET →
  formulario → POST con `Origin` y la cabecera `X-XVS-Playback` en cada trozo), CineCalidad (solo el camino rápido de
  Filemoon: `/api/videos` + AES-GCM con `crypto.subtle`), MovieDays, los videos guardados en su servidor (REGLA 6) y los
  enlaces directos. Todo lo que pide cabeceras o un POST pasa por el **servicio** (`/f` acepta `b` = cuerpo y `m` =
  método; `/v` con `aq=1` deja todas las calidades). Probado desde la sesión (08-12): GnulaHD, Vimeos y los directos
  salen; con Vimeos la lista y los trozos llegan por el servicio (200).
- **Audio**: la lista principal se lee una vez; se parte en el latino (el que dijo la fuente o el que se llama latino)
  y el panel «Audio» muestra todas las pistas: elegir otra vuelve a abrir la lista con esa (`al`) en el mismo punto.
- `/seen` una vez por título visto; `/dead` solo si TODAS las opciones dijeron «no lo tengo» (una que la LG no sabe
  abrir —Nuve+, torrents, Telegram— o una falla de la TV nunca oculta el título).
- Al abrir una película, En vivo suelta su video (muchas TV tienen un solo decodificador) y al volver se abre de nuevo.

**Diferencias con Android que quedan:**
- Desde la 1.10.0 ya están Nuve+, torrents, Telegram, el comienzo guardado y los subtítulos internos (ver «Todo lo que
  faltaba»). Sigue sin estar la ventana escondida de Filemoon (si el camino rápido no sirve, se pasa a la siguiente
  fuente) ni las descargas.
- Sin el servicio (fuera de la TV) solo se ven los enlaces directos https sin cabeceras.
- Vidara ata el enlace a la IP que lo pidió: desde la sesión (varias IP de salida) su lista da 404; en una casa (una
  sola IP) es como en Android. **Sin probar en una LG de verdad.**

### Adelanto y «Fuente» (1.8.0, 09-12, pedido del usuario: «sigue»)

- **Adelanto** (como `ReadAhead.kt`): las películas y series HLS que se pueden ver de punta a punta (`#EXT-X-ENDLIST`,
  sin `BYTERANGE`) pasan por el servicio con `ra=1` (si el servicio ya mostró que anda en esta TV) y el servicio baja
  hasta 5 trozos a la vez (1.11.65; antes de a uno; 1 si el servidor pide calma) hasta ~90 s por delante, en memoria (tope
  48 MB); lo visto se suelta; si el reproductor pide un trozo que se está bajando, lo espera en vez de pedirlo otra vez;
  al saltar sigue desde el punto nuevo. Probado con un servidor de mentira: tras 6 s había 16 trozos listos y el
  reproductor los recibió en 4 ms. 0 pedidos nuevos (los mismos trozos, antes).
- **«Fuente»** (modo prueba → «Elegir fuente en el reproductor»): botón en los controles con las fuentes que trajo el
  play (la que suena marcada); elegir otra la abre en el mismo minuto. La LG ya las saca todas a la vez: 0 pedidos
  nuevos a la API.

### Subtítulos y arranque más rápido (1.5.0, 08-12, pedido del usuario: «sigue» tras la lista de lo que falta)

- **Subtítulos** (`js/subs.js`, como `PlayerActivity` 1.9.231): el servicio quita los subtítulos de la lista que recibe
  el reproductor de la TV (con ellos algunas no parten), así que la app los lee aparte y los dibuja ella encima del
  video (`#vSubs`). Pistas: las de la lista principal HLS (`TYPE=SUBTITLES`, sin las «forzadas») y las que trae el play
  (`subtitles`, VTT o SRT). Se bajan una vez al elegirlas (los trozos VTT de a 4) y se dibujan cada 0,1 s. Empiezan
  **desactivados**; lo elegido a mano se recuerda con las claves de Android (`subs`, `subsLang`, `subsName`) y en una
  serie solo para esa serie (`trackshow:<id>.…`). Panel «Audio y subtítulos» con todas las pistas (Español
  (Latinoamérica), Español (España), Inglés…); la tecla de subtítulos del control (460) los pone o quita (recordados o
  en español). Estilo por defecto de Android: letra blanca sobre negro, 5,33 % del alto; suben con los controles a la
  vista. Sin probar con NetMirror de verdad: si su lista trae `X-TIMESTAMP-MAP` corrido, podrían salir desfasados.
- **Arranque más rápido** (`js/prep.js`, como `Prep.kt`): 1) al abrir la ficha se pide de fondo el play del botón
  principal y se sacan todas sus opciones a la vez, y de la mejor se lee la lista principal: al tocar Reproducir se
  parte con eso (10 min; si se toca mientras se prepara, se espera esa misma respuesta); 2) el último enlace que se vio
  bien se guarda 3 h por título/episodio (`lastgood`) y salir y volver a entrar parte al instante (una lista HLS se
  comprueba con 1 pedido); si falla, se olvida y se pregunta a la API; REGLA 5: en un título de Mi fuente no se usa lo
  guardado de otra fuente; 3) a 4 min del final se prepara el siguiente episodio. Consumo: 1 play por ficha abierta
  (máx. 1 por título cada 10 min, el mismo que se haría al tocar Reproducir), 0 al volver a ver algo en 3 h.
- De paso: al cerrar un panel (audio, velocidad) los controles no volvían a aparecer; arreglado.

### Búsqueda en las fuentes y novedades (1.7.0, 08-12, pedido del usuario: «sigue»)

- `js/livesearch.js` (= `LiveSearch.kt` + `Novedades.kt`): al buscar, a la vez que la API (`/v1/search?stream=1`), la TV
  le pregunta por el servicio a **GnulaHD** (buscador JSON para el tipo + página de resultados para la marca LAT; también
  la otra forma de la última palabra, «robot» ↔ «robots») y a **NetMirror** (Netflix y Prime, los 3 primeros de cada uno,
  solo con pista latina; `NetMirror.search` en `resolve.js`), sin tildes. Lo que traen se identifica con `POST
  /v1/resolve` (nombre, año, tipo e imagen → IMDb); lo que no alcanza sale igual con id «?…» y se identifica al abrirlo.
  Se muestra todo junto UNA vez: tope 2,5 s; con buenos resultados de la API (6+ y alguno parecido) las fuentes tienen
  0,35 s más; si la API trajo poco, hasta 5 s más; lo que llegue tarde queda guardado 10 min para la misma búsqueda.
  Orden: lo de la API en su orden, lo de las fuentes detrás (lo más parecido primero), la saga en orden de estreno.
- **Novedades**: la portada de GnulaHD («Novedades · Películas/Series», solo LAT) como mucho 1 vez por hora → filas
  «Películas nuevas» y «Series nuevas» después de «Destacados», completadas con lo más nuevo del inicio (año en curso
  primero); con menos de 12 no salen. Guardadas en el equipo (`novedades`), salen al instante.
- Ojo, encontrado al portarlo: NetMirror entrega los idiomas de la ficha como lista (`[{"l":"Spanish","s":"spa"}]`); la
  LG acepta lista y texto.
- Consumo: 0–1 `/v1/resolve` por búsqueda con resultados nuevos de las fuentes; a GnulaHD 2–4 pedidos y a NetMirror
  hasta 8 por búsqueda (como una persona buscando); novedades, 1 pedido a GnulaHD por hora + 1–4 `/v1/resolve`.

### «Omitir intro» (1.6.0, 08-12, pedido del usuario: «sigue»)

- Como `SkipIntro.kt`: en los capítulos de series (con id de IMDb) se consulta UNA vez `/v1/skip?id=&s=&e=&dur=`
  (bases públicas y lo que aprendieron las apps de Android escuchando). Mientras pasa la intro o el resumen sale abajo a
  la derecha el botón blanco «Omitir intro» / «Omitir resumen» (48 de alto, letra negra 17 en negrita, 32 del borde
  derecho y 40 del de abajo; con los controles a la vista sube 150); con el botón a la vista y los controles cerrados,
  OK salta al final de la intro. **Nunca salta solo.** Se va 1,5 s antes del final del tramo, con un panel abierto o en
  la pantalla de pausa. Si se sabe dónde empiezan los créditos (2.ª mitad del capítulo), la tarjeta «Siguiente
  episodio» sale ahí (como Android). Diferencia: la LG no escucha el sonido (la huella de `SkipPrint.kt` necesita el
  audio decodificado), así que no aprende ni reconoce la intro en el momento: solo usa los tiempos de la API. Consumo:
  1 consulta a la API por capítulo; nada a las fuentes.

### Configuración (1.4.0, 08-12)

`js/settings.js`, copia de `tv/SettingsActivity.kt`: sección propia con fondo negro y el menú lateral con
Configuración marcada; categorías a la izquierda (54 dp, 290 de ancho), opciones a la derecha (58 dp) con
«‹ valor ›» (← → u OK) o «… ›» (acciones), la explicación de la opción enfocada abajo, foco blanco con letra negra.
Atrás desde una opción vuelve a las categorías y desde las categorías a la base. Modo prueba escondido: OK 7 veces
seguidas sobre «Versión instalada». Todo se guarda en `localStorage` con los mismos nombres que `player` de Android.

| Categoría | Opciones en LG |
|---|---|
| Dispositivo | Tamaño de letra (Normal / Grande ×1,12 / Muy grande ×1,25): agranda toda letra de las hojas de estilo y lo que la ficha pone por código (`window.TEXT_SCALE`) |
| Imagen y reproductor | Canal detrás de la guía (`guideChannel`, de fábrica No) |
| Películas y series | Imagen: Completa / Estirada / Recortada (`fit`, de fábrica Estirada; `object-fit` del video) |
| Reloj | Mostrar, Estilo (Cristal, Píldora celeste, Contorno, Píldora blanca, Noche azul, Isla con ícono, Clásico), Tamaño (22–46), Transparencia, Sombra (solo Clásico) |
| Modo prueba | Probar VidRift primero (`vrfirst=1` en el play), Mostrar fuentes y servidores (aviso «Fuente: …» al partir) |
| Actualizaciones | Versión instalada, Buscar actualizaciones (la versión más nueva: la baja y ofrece instalarla al momento, `js/updater.js`; sin esto se instala sola al dejar la app), **Modo desarrollador** (solo LG: «Quedan N días», OK lo renueva en silencio, `DevMode.renew`) |

No están en LG (no aplican a webOS): «¿En qué dispositivo estás?» (siempre TV), modo liviano, modo túnel, precarga
del zapping, «Al salir con Home», y del modo prueba Descargar, elegir fuente, HTTP/3 y el monitor de recursos.
Consumo: 0 peticiones salvo «Buscar actualizaciones» (1 a Pages).

## Catálogo opción «A» (1.11.0, 09-12)

Igual que Android 1.9.414: pósters fijos de 143x214 con 16 dp entre ellos, la enfocada crece 10 % (`transform`) con
el anillo blanco, la fila se desliza 190 ms (o salta con la flecha mantenida). Sin la tarjeta ancha (se quitaron
`showWide`, `openCard`, `closeRow`, `preloadNeighbors` y sus estilos). Solo la fila enfocada lleva `will-change`
(`.cTrack.live`). Los pósters se cargan con `loadNear()`: fila enfocada ±2 y hasta 10 tarjetas por delante.

## Canales `page:` con m3u8 de adorno (1.11.2, 09-12)

Como Android 1.9.416: `PageResolve` (`js/resolve.js`) prueba cada m3u8 de la página y usa el primero que de verdad empieza con `#EXTM3U` (TV+ traía primero `rudo.video/rudo.m3u8`, vacío). Probado con la página real de tvmas.tv.

## Fichas más rápidas (1.11.4, 09-12, como Android 1.9.417)

Al mostrar los resultados de la búsqueda y al abrir una ficha se piden juntas (`Cat.prefetch`, 1 pedido de `/v1/details?ids=`) las fichas de los primeros 12 resultados o sugerencias: al abrir una, sale al instante. El fondo de la ficha se pide con `fetchPriority = 'high'` (antes que las carátulas). Sin cambios en el diseño.

## Actualizar sin «No se pudo actualizar» (1.11.3, 09-12)

El servicio de una app del modo desarrollador no tiene permiso para llamar al instalador (`com.webos.appInstallService/dev/install`) por su propio canal: la TV lo rechazaba y salía «No se pudo actualizar». Ahora `updInstall` (`service/service.js`) lo pide como Homebrew Channel sin root: con el comando del sistema `luna-send-pub -i` e id `testing`; si no existe, `luna-send` y por último el canal propio. Cada falla al bajar o instalar va a `/v1/diag?list=1` → `tiempos` (`k: "actualizar"`, `ui: "lg"`) con el error exacto. Probado con un `luna-send-pub` de mentira; **sin probar en una LG**. La 1.11.3 hay que instalarla a mano (las anteriores no pueden actualizarse solas).

## Sin reconexiones automáticas (1.11.8, 11-12, como Android 1.9.423)

Pedido del usuario: «quitarle todas las reconexiones, que solo reconecte cuando se va el internet y vuelve». En
`js/player.js`, `lost()` (un canal que ya se veía y se corta) ya no vuelve a abrir el canal: sin internet espera y
`live.js` lo reabre al volver la conexión (`netBack`); con internet, el reproductor de la TV ya insistió solo y sale
el aviso de canal caído. Única excepción: los canales FLV (Los Simpson, Futurama, El Chavo), porque mpegts.js no sabe
seguir un FLV en vivo cortado (en Android lo hace ExoPlayer sin rearmar nada): ahí se vuelve a pedir, como mucho 2
veces por minuto. Además, los errores «recuperables» de Shaka (`severity` 1) ya no cuentan como corte: los reintenta
Shaka solo. Sigue igual: respaldos al fallar, 20 s sin verse → respaldo o aviso, reabrir al volver a la app tras 1 min.

## Audio de canal caído y reporte de fallas (1.11.9, 11-12)

- El usuario: «al estar en el Catálogo sigue sonando lo de canal en mantenimiento». Si el canal terminaba de fallar
  después de irse a otra sección (p. ej. a los 20 s sin verse), el aviso volvía a armar el audio (solo se miraba si la
  app estaba atrás). Ahora suena solo con En vivo a la vista (`liveShown` en `js/live.js`).
- El usuario: «en la LG no reproduce el capítulo 1 y 2 de La casa de la pradera» (el 1 es Mi fuente por Telegram; el
  2 no está en Mi fuente). La LG no avisaba por qué fallaba un título: cuando nada reproduce, manda 1 reporte
  (`/v1/diag?list=1` → `tiempos`, `k: "reproducir"`, `ok: false`, `ui: "lg"`) con cada opción probada y su error
  (`fallas`). 1 petición por falla.

## Listas comprimidas y fichas sin inglés (1.11.13, 12-12; como Android 1.9.430)

El usuario: «se demora en abrir» (WWE King and Queen of the Ring, Vimeos, 57 s en Android). Las listas de Vimeos traen
1.049 trozos: 384 KB sin comprimir y 4 KB comprimidas. El servicio (`handleV` en `service/service.js`) pedía todo sin
comprimir: ahora una lista (dirección `.m3u8`, sin rango) se pide con `Accept-Encoding: gzip` y el reproductor de la TV
recibe el texto normal (probado con un servidor local). Y la ficha que la API todavía está traduciendo (`pend`) no se
guarda en la TV (`saveDetail`, 1 min en memoria) y, abierta, a los 6 s se pide otra vez y cambian el nombre y la
sinopsis (`detail.js`). Consumo: menos datos al partir; 0–1 pedido más solo en fichas a medio traducir.

## Rescate rápido al partir (1.11.12, 12-12; como Android 1.9.428)

El usuario: «Amenaza explosiva se demora harto… la idea que ninguno tarde tanto». En Android la app esperó 45 s a un
servidor de Vidara que no arrancaba con otra fuente ya lista. En `js/vod.js`: si a los 12 s el enlace no partió y OTRA
opción de la carrera ya está sacada (`readyAlt`: se guarda `x.v` al resolver), se pasa a esa (`rescue`); la lenta queda
de último recurso (`slowBack`, en `allFailed`). Sin `SlowHosts` (los servidores lentos recordados de Android). 0 peticiones.

## Banner de destacados en el Catálogo (1.11.11, 11-12; como Android 1.9.427)

- Pedidos del usuario: «más tipo banner con bordes redondeados», «como DGO», «el banner del hero solo recomienda
  contenido», «los pósters un poco más grandes». La portada que seguía al título enfocado pasó a un banner redondeado
  (908x316, 16 de radio) con los destacados del día (fila «Destacados» del inicio, hasta 8): PELÍCULA/SERIE, logo,
  «2026 [+13] 2 h 37 min [IMDb] 8.4 · Géneros» y «Reproducir»; el siguiente se asoma apagado a la derecha; puntitos.
  El Catálogo parte en el banner (anillo blanco): izquierda/derecha cambian (izquierda en el 1.º → menú), OK reproduce
  (donde quedó si está en «Continuar viendo»), abajo a las filas, arriba desde la 1.ª fila vuelve; avanza solo cada
  8 s. Al bajar se va como antes. Pósters 167x251 (antes 143x214), «Continuar viendo» 446x251, esquinas de 8, fila de
  343. `js/catalog.js` (`bSet`/`bShow`/`bPlay`/`toBanner`), `#catBanner` en `css/app.css`. Consumo: las fichas de los
  destacados en 1 pedido.


## Banner que se desliza y pósters más livianos (1.11.14, 12-12; como Android 1.9.431)

El usuario: «el banner no se desplaza como tal, funciona raro… las imágenes y los pósters tardan un exceso». El banner pasó
a ser una tira de 4 tarjetas (`bBuild` en `js/catalog.js`, estilos `.bCard` en `css/app.css`): k-1 la que se fue (bajo el
borde del menú, apagada hasta el negro), k0 el lugar fijo, k1 la que se asoma (86 %, apagada a la mitad) y k2 la que viene
(fuera de la pantalla). `bMove` corre cada tarjeta un lugar con `transform` (lo hace la tarjeta gráfica) y la que sobra da
la vuelta al otro lado sin animación, ya con el título nuevo (`bBind`): la que entra llega armada. Paso con el control
0,42 s; con la tecla mantenida un paso a la vez de 0,24 s; solo cada 8 s en 0,7 s. El anillo (`#catBanner`) y los
puntitos quedan fijos. La tira (`#catBTrack`) empieza en el borde del menú (x 84) y recorta lo que sale. Los fondos de los
demás destacados se piden con `fetchPriority = 'low'`. Pósters de TMDB en w342 (`posterOf` en `js/catalog-data.js`).
Probado en Chromium (capturas a mitad del paso hacia la derecha y hacia la izquierda). **Sin probar en una LG.**
## Títulos cambiados en la API (1.11.16, 12-12; como Android 1.9.433)

Futurama: el usuario tocó «Robots y abejas» y salió la película de Bender. Su equipo tenía guardada la lista vieja de
capítulos y videoapi.la/AllCalidad tienen esos archivos desordenados (ver CLAUDE.md, «Capítulos que no corresponden»,
2.ª parte). La API pone en `/v1/edits` las series a las que les corrigió la numeración (60 días) y lo cambiado en
/mifuente. La LG antes no lo revisaba: ahora `Cat.editsCheck` (`js/catalog-data.js`) lo pide como mucho 1 vez cada 20 s
(al cargar el inicio y al abrir una ficha) y, de los títulos que cambiaron (la 1.ª vez con esta versión, de todos los de
la lista), borra la ficha guardada y el último enlace bueno (`Prep.forgetTitles`); si la ficha abierta cambió, se abre
de nuevo (`js/detail.js`). Consumo: 1 pedido chico cada 20 s solo mientras se navega (casi siempre 0 lecturas en la API).

## Telegram que nunca entraba (1.11.10, 11-12)

- El usuario: «sigue sin funcionar Telegram desde LG». Se probó `service/tg.js` contra Telegram de verdad desde la
  sesión (por la puerta web de Telegram, la única que deja pasar la red de la sesión; el código de la LG, igual): creaba
  la clave y la API aprobaba el inicio, pero el primer envío con varios mensajes salía rechazado («mensaje rechazado
  64»). CAUSA: `msgId` sumaba el número de mensaje (64 bits) en un solo número de JavaScript, que no lo guarda exacto:
  dos mensajes seguidos salían con el MISMO número. Ahora va en dos mitades y, dentro del contenedor, números y
  secuencias en orden. Probado: entra, encuentra el capítulo 1 de La familia Ingalls (Mi fuente, 500 MB) y baja el
  comienzo (MP4 válido) y un salto a la mitad en ~1 s. La LG nunca había llegado a entrar (no hay sesión de LG en la
  cuenta). 0 peticiones nuevas.

## «Continuar viendo» sin corte a la izquierda (1.11.21, 13-12)

La tarjeta ancha enfocada crece ~13 px por lado y `.cStrip` recortaba a 8 px de la 1.ª tarjeta: se perdía el borde
izquierdo. La franja parte 6 px antes con 6 px de relleno (14 px de aire; la tarjeta anterior sigue fuera).

## La 1.ª fila entera al enfocarla (1.11.20, 13-12; como Android 1.9.437)

Con el banner de 390 px, «Continuar viendo» quedaba cortada abajo. Al enfocar cualquier fila (también la 1.ª) el banner
se va (`setHeroAway(zone === 'rows')` en `catalog.js`) y la fila queda arriba, entera; arriba desde la 1.ª fila vuelve.

## Donde lo dejé y banner más alto (1.11.19, 13-12; como Android 1.9.436)

- Configuración → Dispositivo → «Al abrir la app»: «Donde lo dejé» (de fábrica), «Catálogo» o «En vivo» (`localStorage` `startAt` = last|catalog|live; `lastSection` lo anota `App.go`/`App.back`). La sección principal en que se está es la base (`App.home()`): Atrás desde las demás vuelve a ella y desde ella pide confirmar para salir; con «Donde lo dejé», ir a la otra sección principal cambia la base (En vivo se apaga al dejarlo si no es la base).
- Banner del Catálogo de 908x390 (antes 908x316); títulos de fila de 25 px (antes 22) y la 1.ª fila a ~28 px del banner (`HERO_OFFSET` 394).

## Catálogo de base (1.11.17, 13-12; como Android 1.9.434)

- De fábrica la app abre en el **Catálogo** (no en En vivo) y el Catálogo es la base: Atrás desde Búsqueda, En vivo y
  Configuración vuelve al Catálogo; en el Catálogo, «Presiona Atrás otra vez para salir» (`App.backHome`, `App.home` en
  `js/app.js`). Al dejar En vivo el canal se apaga (`LivePlayer.stop`); al volver por el menú abre el último canal con la guía.
- Configuración → Dispositivo → «Al abrir la app: Catálogo / En vivo» (`localStorage` `liveHome`): con «En vivo», como antes.

## Saltos y adelanto más rápidos (1.11.40, 15-12; REGLA 8, como Android 1.9.477)
- El servicio deja lo recién visto **30 s en memoria** (antes soltaba todo lo de atrás): atrasar un poco sale de ahí.
- Un **salto** (el reproductor pide un trozo que no es el que seguía) corta lo que el adelanto bajaba para el punto viejo
  y le deja la conexión 3 s al reproductor; lo bajado muy adelante del punto nuevo se suelta. `RA_MAX` 64 MB.
- Reporte `saltos` (`js/vod.js`, `seekReport`): cuánto tarda cada salto fuera de lo cargado, por título.
- No se puede (lo decide el reproductor de la TV): saltar al comienzo de trozo. Pendiente si se ve lento: archivos
  directos por varias conexiones en el servicio (hoy pasan tal cual, por los subtítulos internos). Ver `REPRODUCCION.md`.

## Al cambiar la app de Android (REGLA 7)

Todo cambio de la APK se revisa para la LG en el mismo trabajo (ver AGENTS.md, REGLA 7). Lo que quede sin pasar se
anota aquí abajo y se avisa al usuario.

### Probar sin una LG (16-12)

`android/lgprueba` («LG de prueba», ver CLAUDE.md) corre esta misma .ipk en Android, con el servicio en Node de verdad, y se actualiza sola a la versión más nueva publicada. Sirve para revisar una versión sin tener una LG (desde la 1.11.56 las LG ya no esperan aprobación); el video lo reproduce Android, no el reproductor de la TV LG.

### Catálogo «como Netflix» (30-12, publicado en la 1.11.104)

01-01-2027 (1.11.115): con la izquierda mantenida se vuelve hasta la primera tarjeta sin abrir el menú (Catálogo y búsqueda); en la ficha, pasando rápido por las temporadas se arma solo la última (`pickSeason`) y las fotos de los episodios se piden al acercarse (`loadNear`).

01-01-2027 (1.11.114): el Top 10 ya no muestra nombre, datos ni sinopsis abajo (pedido del usuario); `infoFocus` pasó a `rowDim` (solo el título de la fila) y los pasos son más cortos (filas 0,2 s, tarjetas 0,18 s).

30-12, 2.ª vuelta (1.11.104): los datos del título solo en el Top 10; con la flecha mantenida las filas corren parejo bajo un marco fijo (`hold`, `#catFrame` en `catalog.js`); banner con curva más suave y sin corte entre tarjetas; golpecito en los topes.

Como Android (`TopCell.kt`, `RowInfo.kt`, `CwPanel.openTitle`): fila «Top 10» con números gigantes (`js/ranks.js`), datos del
título enfocado debajo de su fila (`#catInfo`, `infoFocus`/`infoFill` en `js/catalog.js`; las 3 filas de abajo se corren 112 px
con `.down`), mantener OK en cualquier título abre su panel (`titlePanel`; por eso la ficha se abre al SOLTAR OK, o a los
0,9 s si la TV no avisa), barra de «Continuar viendo» adentro de la tarjeta y tarjetas que laten la 1.ª vez. Las fichas
sueltas se unen al pedido de varias que ya va (`batch` en `js/catalog-data.js`). Probado en Chromium; sin probar en una LG.

### Pendiente de pasar de Android
- Preparación por partes (Android 1.9.548, `prep=1&stream=1`): la LG espera la respuesta entera de la API (que igual quedó más rápida).
- Sendvid (Android 1.9.508): a veces entrega un video de relleno de 36 KB; Android lo mira antes por el tamaño, la LG no lo ofrece.
- Juegos / Trivia (Android 1.9.405, solo en modo prueba).
- Vidhide (Android 1.9.476, `EmbedHosts.vidhide`): en Android se abre con la ventana escondida (su reproductor nuevo arma el video con código cifrado); la LG no tiene ventana escondida. StreamWish y Voe sí están en la LG (1.11.39).
- Aprender solos otros servidores de «una transmisión a la vez» (`LiveHosts.kt` aprende; la LG solo trae GTD de fábrica).
- Colchón de GTD medido desde el final de la lista (Android 1.9.426, `LiveCushion.kt`: `#EXT-X-SERVER-CONTROL:HOLD-BACK=45` en las listas de GTD). En la LG el reproductor de la TV pide la lista directo; habría que pasarla por el servicio y no se sabe si el reproductor de webOS respeta HOLD-BACK. Hacerlo solo si la LG también se pega con GTD.
- Servidores hermanos de GTD (Android 1.9.425, `LiveEdges.kt`: si tv-cdn02.gtd.cl no contesta, el mismo pedido va a tv-cdn01…08). En la LG el canal de GTD lo pide el reproductor de la TV directo, así que habría que pasarlo por el servicio de la app (más trabajo para el procesador de la TV). Hacerlo solo si la LG también se pega con GTD.

### Todo lo que faltaba (1.10.0, 09-12, pedido del usuario: «No dejes nada fuera, sigue»; la vista previa del canal en el recuadro, no)

- **Nuve+** (`js/sources.js`, copia de `Nuve.kt`). REGLA 4 igual que Android: solo al tocar Reproducir y solo cuando le
  toca en la lista (no parte junto con las demás: si otra fuente lo tiene, a Nuve+ no se le pide nada); nunca al preparar
  la ficha. La lista y UNA redirección (el servicio tiene un modo que no sigue los saltos, `/f?nr=1`, para mirar cada
  uno: límite, aviso, «acceso gratuito en pausa»); el video sacado se reusa 2 h; cuenta con límite descansa 2 h (doblando
  hasta 24 h) y rechazada o en pausa 24 h, y se avisa a la API (`POST /v1/nuve report`); si la TV no puede mostrar el
  enlace (formato), otro de la MISMA lista; sin adelanto (una conexión). Probado con un servidor de mentira (nunca contra
  Nuve+): sigue el salto, reconoce pausa y límite, descansa y da la alternativa. 2 pedidos a Nuve+ por play.
- **Comienzo guardado** (`/pre` del servicio, como `VideoStart.kt`): al abrir la ficha, con el enlace que dejó listo
  Prep, se bajan ~10 s desde donde se va a empezar (o desde donde quedó): HLS con la calidad de partida primero (la más
  alta ≤ 2,8 Mb/s, como `MasterTrim.kt`: el servicio la pone primera en la lista que recibe la TV), su lista, el audio
  latino si va aparte, la clave, el inicio y los trozos (máx. 25 MB); archivo directo, los primeros 4 MB y los últimos
  2 MB (índice). Probado: al reproducir, 0 pedidos afuera para lo guardado.
- **Subtítulos que vienen DENTRO del archivo** (`service/embsubs.js`): los MKV (S_TEXT/UTF8, ASS/SSA, WEBVTT) y MP4
  (tx3g) de Mi fuente y de los torrents pasan por el servicio y de lo que pasa hacia el reproductor se sacan las frases
  (0 pedidos de más, salvo leer la cabecera una vez); salen en el panel «Audio y subtítulos» y se dibujan como los demás.
  Los de imagen (PGS, VobSub) no se pueden dibujar como texto. Probado con un MKV y un MP4 de ffmpeg (también saltando a
  la mitad). Un archivo que no abre por el servicio se prueba directo una vez.
- **Torrents de LaMovie y Peerflix** (`service/torrent.js`, motor propio: la LG no puede usar libtorrent). Trackers UDP y
  HTTP + DHT de solo lectura, la ficha por `ut_metadata`, el comienzo y el final del archivo primero, ventana de 24 MB
  urgente (se pide a dos si se demora) y hasta 96 MB por delante, piezas en MEMORIA (160 MB; la app no tiene disco libre
  en la TV); se prueban 2 a la vez y entran 2 más a los 20 s. **Sin compartir**: no escucha conexiones, nunca manda
  «unchoke», «bitfield» ni «have», ignora los pedidos de piezas (probado con un sembrador local: la TV solo mandó saludo,
  «interesado» y pedidos). Solo latino (como `Torrent.kt.candidates`); LaMovie con el magnet de la API o buscándolo
  (`LaMovie.kt`). Van al final y se abren solo si les toca. En archivos con varios audios (dual) se elige el latino si
  la TV deja (`video.audioTracks`). Al salir del reproductor se borra todo y se desconecta.
- **Mi fuente en Telegram** (`service/tg.js`, MTProto propio por TCP: la LG no puede usar TDLib). Entra solo como
  Android: crea su clave (RSA_PAD + Diffie-Hellman con OpenSSL), pide el inicio con QR y la API lo aprueba con la sesión
  de la casa (`approve`); con verificación en dos pasos usa la contraseña que da la API (SRP). La sesión de cada TV
  queda en el equipo (`tgsess`). Ubica el canal en sus chats (`messages.getDialogs`), el video del mensaje
  (`channels.getMessages`) y lo baja de a 1 MB (`upload.getFile`, 2 por delante; en otro servidor exporta la sesión);
  un video en varias partes (`msgs`) se ve como uno. **No se pudo probar contra Telegram desde la sesión** (el entorno
  no deja conexiones directas ni WebSocket a sus servidores): sí se probaron la clave pública (huella d09d1d85de64fd85),
  las potencias, la factorización, el AES-IGE (igual al de la API) y el armado/lectura con el esquema (capa 198,
  `tl198.txt`). Pendiente: el MKV con las pistas al final (`MkvTracksFix.kt`) no se arregla en la LG (su reproductor
  podría leerlo igual).

**Lo único que no está, y por qué:**
- Vista previa del canal en el recuadro de la guía: el usuario no la quiso (un 2.º video podría cortar el canal).
- La ventana escondida de Filemoon (cuando su camino rápido falla): una app web no puede ver los pedidos de otra
  página. Se pasa a la siguiente fuente.
- «Descargar» (modo prueba de Android): la TV no tiene dónde guardar un video para el usuario.
- Opciones de Configuración que son de Android (dispositivo, modo liviano, túnel, precarga del zapping, PiP).

## Etapas siguientes (toda la app, mismo diseño)

1. **En vivo** — hecho (1.0–1.1.3). Probar en la TV de verdad y ajustar.
2. **Catálogo, ficha y búsqueda** — hecho (1.2.0) (`TvActivity`, `DetailActivity`, `SearchActivity`, `CatalogUi.kt`, `TvAdapters.kt`):
   mismas filas (`Api.arrange`), portada, tarjeta que se abre a lo ancho, ficha en dos niveles, teclado propio.
3. **Reproductor de películas y series** — hecho (1.3.0): muchas fuentes se sacan «desde la casa» (NetMirror, GnulaHD, VidRift,
   CineCalidad, Nuve+ — REGLA 4: solo al tocar Reproducir) y piden cabeceras: van por el **servicio de la app** (ya
   existe desde la 1.1.0: `/f` para pedidos con cabeceras y `/v` para el video). Telegram (TDLib) y torrents probablemente no se puedan en LG.
4. **Configuración** — hecho (1.4.0). Queda: probar todo en una LG de verdad y lo que falte de cada etapa (ver «diferencias»).

## Permiso de la API para la app de LG

La app de LG abre desde un archivo local y el navegador de la TV pide la lista de canales con `Origin: null`. Desde el
08-12 `ALLOWED_ORIGINS` (`wrangler.toml`) incluye `null` (pedido del usuario), así la API la acepta. La guía (Pages) ya
aceptaba cualquier origen.

- **LG 1.11.5 (09-12, como Android 1.9.418):** el audio elegido a mano se recuerda (`audioLang`/`audioName`, por serie con `trackshow:<id>.`); si no es español (p. ej. inglés), manda en los capítulos siguientes sobre la latina que señala la fuente (`pickAudio`/`savedOther` en `js/vod.js`, también en archivos con varios audios).

## Reportes (LG 1.11.22, 13-12)

`js/report.js` manda los mismos reportes que la app de Android (`TimingReport.kt`, `StallReport.kt`, `CrashLog.kt`):
tiempos de `reproducir`, `ficha`, `busqueda`, `canal`, `catalogo` y `arranque` (más `caido` y `actualizar`), las
trabadas viendo una película o serie y los errores de JavaScript sueltos. Se leen en `/v1/diag?list=1` (`tiempos`,
`stalls`, `crashes`), con `ui: "lg"`. Para medir algo nuevo: `Report.add('<tipo>', { ... })`.

## Familias y perfiles (1.11.25, 14-12, como Android 1.9.443)

`js/fam.js` (lógica, igual que `tv/Family.kt`) y `js/famui.js` (pantallas, igual que `family/FamilyActivity.kt`, en una
capa `#fam` con sus propias teclas: flechas al más cercano, OK, Atrás y los números del control). QR con
`lib/qrcode.js` (qrcode-generator 1.4.4, MIT). «Continuar viendo», «Mi lista» y las búsquedas recientes se guardan por
perfil (`Fam.k('continueWatching')` → `continueWatching@<perfil>`); cada cambio va a la API (`Fam.event`, `Fam.cwChanged`).
El inicio se pide con el perfil (`catalog-data.js`). Configuración → «Familia y perfiles». El PIN se pide al abrir. La TV
no escanea: muestra su QR y escribe códigos. Probado en Chromium con una API simulada; **sin probar en una LG**. Detalle y
decisiones en `PERFILES.md`.
**1.11.26:** el perfil arriba en el menú lateral (círculo con su imagen o inicial; al abrirse, su nombre; OK abre
«¿Quién está viendo?») y los toques repetidos ya no crean perfiles repetidos (`act` en `famui.js`), como Android 1.9.444.
**1.11.27:** el perfil va primero en el grupo centrado del menú (no pegado arriba) y al abrirse dice «Mi perfil».
**1.11.28:** títulos ocultos por la API (`/v1/edits` → `hidden`): no se muestran en «Continuar viendo» pero se recuerdan (`Cat.cwVisible`, `cwTrim`), como Android 1.9.446.
**1.11.29:** sin familia (o sin perfil) la TV es su propio perfil `dev` (`Fam.sendId`, `Fam.DEV`): lo que se ve, Mi lista y lo buscado se manda igual (`fam_q:dev`, con `p: "dev"`; no se trae nada de vuelta) y el inicio se pide con `p=dev` + `X-Dev`; la 1.ª vez se manda lo que ya tenía (`seedDevice`, `fam_devSeeded`). Así el inicio se adapta y cambia cada día también sin familia (algoritmo en la API, `recomienda.js`), como Android 1.9.447.

## Sin datos a mitad del video (1.11.54, 17-12, como Android 1.9.489)

El usuario con «Your Honor»: el video partió y a los 14 s el servidor dejó de mandar datos sin dar error; quedó cargando
para siempre. En `js/vod.js` (`watch`, cada 1 s a mitad del video): sin avanzar ni llegar datos (`lastMove`, `lastNet`) en
8 s se reabre el MISMO enlace en el mismo punto (`reopenStalled`); tras reabrir o tras un salto, 12 s. Hasta 2 veces y,
si sigue sin llegar nada, otra fuente en el mismo punto (`linkDead`). Las reaperturas se olvidan tras 30 s de video bien.
Antes: 30 s sin nada y directo a otra fuente (sin otra, el error). Probado en Chromium con un servidor que se queda callado
a mitad del archivo: reabre a los ~8,5 s y el video sigue. **Sin probar en una LG.**
