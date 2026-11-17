# EPG — Guía de TV (programación de los canales en vivo)

Sub-proyecto **dentro de este mismo repo** (no es un Worker aparte, así no gasta nada de los
límites de Cloudflare: REGLA 1). Junta la programación ("qué están dando ahora y qué sigue") de
varias fuentes y la deja como **archivos estáticos** en `public/app/epg/`, que Cloudflare Pages
sirve gratis desde `https://tvchile.pages.dev/epg/…`.

Conecta con la sección **"En vivo"** de la app/web: cada canal en vivo (de `/v1/live`) se empareja
con un canal de la guía por su `tvg-id` o por un trozo de su dirección (ver `channels.json`), y la
app rellena "AHORA" y "A CONTINUACIÓN" con datos reales en vez de "En directo".

## Cómo funciona

- `sources/<nombre>.js` — una **fuente**. Exporta `fetchSource()` que devuelve los canales con su
  parrilla por día de la semana (hora de Chile). Hoy:
  - `mega` (Mega y Mega 2, del HTML público de https://www.mega.cl/programacion/): parrilla **semanal**. OJO: cada
    columna es un día de transmisión (de la mañana a la madrugada siguiente): lo que viene después de medianoche va al
    día siguiente (08-11: antes la madrugada del lunes quedaba en la del domingo). Desde el 08-11 es **respaldo** de
    pantallazo para Mega y Mega 2 (pantallazo trae inicio y fin exactos y los especiales del día, como la Teletón).
  - `pantallazo` (TVN, Chilevisión, Canal 13, TV+, 24 Horas, T13, TV Chile, Bío Bío TV, CHV Noticias,
    TV Senado, Cámara de Diputados, y respaldo de Mega/Mega 2): lee la API JSON que usa su propia página
    (`https://pantallazo.cl/programacion-tv/<ruta>/?epg_json=<slug>`), con ~3 días, inicio y fin exactos,
    **descripción** e imagen. Una descarga por canal; se refresca con el cron (2 veces al día).
  - `tivify` (Love The Planet y DW en español, de la guía anónima de tivify.tv: un JSON por día en
    `https://mediasync.tvup.cloud/media/carrier/<carrier>/epg/<año>/<mes>/<día>.json`, con todos sus
    canales; 3 días, sinopsis larga, temporada/episodio, imágenes). 3 descargas grandes (~10-16 MB) por vuelta.
  - `epgcl` (**fuente integral**, pedido del usuario 07-11: guía XMLTV pública
    https://raw.githubusercontent.com/Puticastillo/EPGCL/main/Publico/guia-de-programacion.xml.gz, ~650
    canales de Chile —nacionales, regionales, cable, los «13 …» y «Mega …» de streaming— y de Latinoamérica;
    1 descarga de ~6 MB por vuelta, se actualiza a diario): inicio y fin exactos, descripción e imagen (sin
    `fallback.jpg` ni el texto «La información de este programa no se encuentra disponible»). Se guardan 4 días.
    Trae Meganoticias, Megatiempo, 13 Viajes y 13 Cultura (OJO: «13 Cultura» y «13C» son canales distintos).
    Ids: los que ya trae otra fuente usan el mismo (ALIAS); los demás, el nombre en minúsculas con guiones
    (`meganoticias`, `13-viajes`, `la-red`: igual que los slugs de mi.tv, así se complementan). Se saltan los
    de adultos (XXX…) y los de relleno. Va antes que mi.tv (trae la hora de fin real).
  - `tuves` (TuVes, pedido del usuario 08-11: https://www.tuves.cl/guia-de-programacion/, que en realidad trae la
    guía de reportv.com.ar, alineación 2354): ~115 canales (cable —HBO, ESPN, Discovery, Universal…— y los chilenos),
    ~2 días con título, imagen y nombre del episodio; 1 pedido por canal (POST `/finder/channel`) + 1 para la lista.
    Sin hora de fin (es el inicio del siguiente). Ids: alias para los que ya trae otra fuente; los demás, el nombre con
    guiones sin HD/SD (`espn`, `hbo`…). Se saltan los de adultos y las versiones SD/HD repetidas. Va antes que mi.tv.
  - `mitv` (**fuente integral**, pedido del usuario 07-11: TODOS los canales de Chile de https://mi.tv/cl, hoy
    ~143 con programación, para que cualquier canal que se agregue después ya tenga guía): la lista sale de su
    mapa del sitio y la programación del trozo de HTML que su página pide por canal y día
    (`/cl/async/channel/<slug>/<día>/<desfase>`): hoy y mañana, con capítulo, sinopsis e imagen (sin la
    genérica `fallback_`). Los que ya trae otra fuente usan su mismo id (mi.tv de respaldo); los demás, el slug
    de mi.tv (`la-red`, `cnn-chile`…), que sirve directo como tvg-id. 1 + 2 descargas (~25 KB) por canal.
    Revisado el 07-11 para los canales sin guía: ADN, 13 Viajes, Meganoticias, Mega Tiempo y TeleClásica no
    están en mi.tv, GatoTV ni pantallazo; guia.zappingtv.com solo abre desde Chile y directv.cl pide CAPTCHA.
  - `movistar` (**Movistar TV Chile**, ContentAPI de Telefónica, pedido del usuario 08-11). **La fuente más rica:**
    ~144 canales (nacionales y mucho cable) con parrilla de **varios días**, inicio/fin exactos, título,
    **descripción completa, imagen del programa y logo del canal**. API REST pública sin cuenta ni token
    (`contentapi-cl.cdn.telefonica.com/26/default/es-CL`): canales (`/contents/all?contentTypes=LCH`) + programación
    (`/schedules?liveChannelPids=…&startTime&endTime`, epoch en segundos). Va **alta** en `sources` (tras pantallazo):
    es principal en casi todo el cable, y en los nacionales dona imagen/descripción. Cabeceras Referer/Origin de
    movistartv.cl. Las variantes HD/SD se funden en un id. Consumo: ~1 + lotes de 10 canales (ventana de 72 h por
    lote; la API da 400 con lotes grandes y ventanas largas) ≈ 20 pedidos por vuelta. Géneros/elenco llegan como PIDs
    (2.ª llamada): no se piden. Método de referencia: docdemo404/epg-chile.
  - `epgshare` (**EPGShare**, guía XMLTV pública `epgshare01.online`, archivo de Chile CL1, pedido del usuario 08-11):
    ~85 canales chilenos (nacionales y cable) con 3–4 días, título, y descripción/imagen donde las trae. Igual que
    EPGCL (XMLTV `.gz`, 1 descarga). Complementa cobertura; se empareja por nombre con los canales existentes.
  - `plex` (**Plex**, canales gratis de Plex, pedido del usuario 09-11: guía para **Grjngo**, cuyo video sale de
    `plex.wurl.tv`). Plex no tiene guía pública sin cuenta (su sesión anónima crea un usuario en plex.tv: no se usa);
    se lee la guía XMLTV que publica i.mjh.nz (Matt Huisman) en GitHub con todos sus canales, por región:
    `https://i.mjh.nz/Plex/<región>.xml.gz`. **Solo canales en español**: todos los de `mx` y `es`, y de `us` los que
    se ven en español por el nombre (ahí está «Grjngo - Películas Del Oeste»; el «Western Movies» es en inglés). Hoy
    ~329 canales, ~3 días, inicio y fin exactos, título y descripción (sin imagen del programa). Repetidos entre
    regiones se juntan. Ids `plex-<nombre>`; Grjngo usa `grjngo` y se empareja solo por su dirección (`urlHas`).
    3 descargas (~4 MB) por vuelta.
  - `samsung` (**Samsung TV Plus España**, pedido del usuario 09-11): guía XMLTV pública de i.mjh.nz
    (`https://i.mjh.nz/SamsungTVPlus/es.xml.gz`, ~180 KB): ~189 canales en español con título, descripción e
    **imagen de cada programa**, pero solo ~5–8 programas hacia adelante (alcanza: se rearma cada 3 h). Ids
    `samsung-<nombre>`; el Grjngo de Samsung (respaldo del de Plex) es `grjngo-samsung` y se empareja por su dirección
    (`Samsung-es_GrjngoPeliculasDelOeste`). 1 descarga por vuelta.
  - `maraton` (**canales 24/7 de Los Simpson y Futurama**, vaughnsoft.net; pedido del usuario 09-11). No tienen guía en
    ninguna parte, pero el video muestra arriba «[92/360] 5x11 Homero detective 00:16:58/00:21:56». En cada vuelta (en
    GitHub, con ffmpeg + Tesseract, que instala `publicar.yml`) se sacan 3 imágenes por canal y se lee ese texto en 2
    versiones de cada una; gana lo que más se repite (la posición se valida con el total 360/133). La lista va EN
    ORDEN y sin pausas (comprobado el 09-11): con la lectura se sabe el capítulo de ahora (inicio y fin exactos) y los
    siguientes, con la duración aprendida de cada capítulo o la típica del canal. Nombre, descripción e imagen: de la
    página pública de cada temporada en themoviedb.org en **es-MX** (nombre, sinopsis corta e imagen; sin clave;
    se guarda en el estado y se renueva 1 vez por semana). La lista del canal va en el **orden de TMDB**: Futurama
    numera como TMDB (su temporada 6 son los capítulos de 2010, SIN las 4 películas que IMDb/Cinemeta ponen ahí), y la
    API solo traía en latino las 10 primeras temporadas. La posición se alinea con el «temporada x capítulo» leído (si
    el canal salta, se corrige solo); si TMDB no responde, la ficha de la API (`/v1/series/<imdb>`). Lo aprendido se guarda en `/epg/maraton-state.json` (publicado con la web) y se
    relee en la vuelta siguiente. Sin lectura de los últimos 3 días, el canal queda sin guía. Se empareja por la
    dirección (`live_simpson_maniahd193`, `live_futurama_mania_`). Ojo: el repositorio es privado (2.000 minutos de
    Actions al mes): por eso se lee cada 3 h con la guía y no cada 1 h en un proceso aparte.
  - `fijo` (**guías fijas**, pedido del usuario 09-11): para canales 24/7 de los que no se puede saber qué va. Hoy el
    Chavo del 8 (vaughnsoft `live_mega_chavo`, respaldo bozztv `giatv-211465`): el video no trae texto y su página solo
    dice «serie completa las 24 horas». La guía dice solo «El Chavo del 8», en bloques de 1 hora, sin descripción ni
    imagen. 0 descargas.
  - `adn` (**ADN**, un solo canal: ADN TV = la radio ADN en video, mismo contenido; pedido del usuario 08-11).
    ADN TV no estaba en ninguna otra fuente. La programación sale de la **API que usa la propia página**
    https://www.adnradio.cl/programacion/ para armar cada día (`/pf/api/v3/content/fetch/radio-api-program-schedules`,
    `radioStationId` `022000`): día completo con inicio y fin exactos, sin huecos (lo que no tiene programa propio viene
    como "Actualidad, Deportes, Noticias", igual que en la página) y la descripción de cada programa. Se piden 7 días
    (uno por cada día de la semana): 7 descargas de ~2 KB por vuelta, con `curl` (el WAF del sitio rechaza el fetch de
    Node por su huella TLS). La imagen que trae es la genérica de la radio: no se usa. (Hasta el 08-11 se leía el
    horario en texto de cada programa: dejaba huecos y la app mostraba un programa ya terminado.) Se empareja
    por `tvgId`/`urlHas` de `adnradio` (match en channels.json) o se conecta desde /epg.
  - `zapping` (**Zapping**, OTT chileno, pedido del usuario 08-11). Usa el **API JSON `nowplaying`** (host
    charly.zappingtv.com): entrega por canal el programa anterior, el actual y los siguientes, con inicio/fin exactos,
    título e imagen (ventana corta: **ahora + próximos**, no una parrilla de varios días), indexado por el «alias»
    del canal (slug tipo `tvn`, `hbofamily`, `cnnchile`); vía cl-apig trae el lineup **chileno** (~180 canales). 1
    pedido por vuelta. Va **última** en `sources` (complemento): para los canales que ya trae otra fuente dona la
    imagen del programa en curso; para los que ninguna otra tiene (mucho cable: HBO, ESPN, CNN, Disney…), llena
    AHORA / A CONTINUACIÓN alrededor de la hora del build (se republica cada 3 h). Los **nombres** salen del alias
    (diccionario `NAMES` + `prettify`), porque la lista con nombres (`channelswithurl`) sin cuenta solo da el lineup
    gratis de Ecuador; los nacionales se emparejan por `ALIAS` con su canal ya existente (y su nombre lo pone la
    fuente principal). **OJO — geo-bloqueo / por qué este método:** la guía web
    `guia.zappingtv.com` (que sí trae ~30 h con descripción) BLOQUEA POR PAÍS y, peor, los frontales regionales
    (`cl/br/ec-apig.zappingtv.com`) devuelven **502** para ese host web (sirven el API JSON, no el sitio): confirmado
    en el build del 08-11, por eso NO se raspa su HTML. El API JSON SÍ se alcanza por esos frontales con
    `curl --connect-to` (conserva Host y SNI; TLS validado; sin token), método de la referencia pública
    SPxMM3R1/lista-m3u; si el build corriera desde Chile, también sirve el acceso directo. **No se pudo probar al
    escribirla** (el entorno de la sesión bloquea ese enrutamiento); la prueba es el log del build en Actions
    («[epg] Zapping: …», con líneas «Zapping/diag» para afinar el emparejamiento). Si no responde, build.js la omite
    y mantiene la guía anterior.
- **Varias fuentes para un mismo canal se complementan.** Si dos fuentes traen el mismo canal (mismo
  id), la primera de `sources` es la **principal** (pone los horarios) y las demás son **respaldo**:
  completan lo que le falte a cada programa (imagen, descripción; se empareja por título parecido a
  menos de 2 h) y los días que la principal no trae. Si la principal falla, el respaldo entra
  completo. Hoy: Mega y Mega 2 = mega.cl (semana completa) + pantallazo (descripciones, y respaldo
  si mega.cl se cae).
- **Sin imágenes que no son del programa** (`images.js`): mega.cl (fondos genéricos azules/rosados reusados en
  programas distintos, archivos de menos de 5 KB o direcciones que dan 404: se baja cada imagen en chico),
  pantallazo (su logo "fallback", también con el nombre del programa: se compara la cabecera de cada imagen
  con la del logo) y Tivify (la genérica del canal, `/canales/generic_…`). Lo que falte (imagen o
  descripción) lo completa el respaldo, primero el mismo día y si no el mismo programa en otro día.
- **Imágenes genéricas: último recurso** (pedido del usuario, 08-11). Una imagen puesta a programas que no tienen nada
  que ver (p. ej. el rollo de cine `?epg_img=imgcine` que pantallazo pone a toda película de Canal 13, o las
  `fallback_…` de mi.tv) se marca `weak` en `build.js` (`markGeneric`; mi.tv las marca solo). No se quita: si
  ninguna fuente trae otra, se usa; pero si otra fuente trae una del programa (p. ej. el póster de EPGCL), gana esa,
  aunque venga de una fuente de respaldo. Las series que repiten imagen con el capítulo en el título («FBI • …»,
  «9-1-1 • …») no cuentan como genéricas.
- **Mismo canal con ids distintos** (`unify` en `channels.json`, 09-11, pedido del usuario): cada fuente le pone su
  id a un canal (13 Rec: `rec` en Movistar, `13-rec` en EPGCL, `rec-tv` en TuVes/mi.tv/Zapping) y así no se
  complementaban. `unify` dice qué id pasa a cuál (`"rec": "rec-tv"`); `build.js` los junta en uno solo antes de
  armarlo y deja el id viejo como tvg-id (lo que estaba conectado con el viejo sigue emparejando). Los tvg-id del canal
  son ahora los de todas sus fuentes juntos (antes solo los de la primera).
- `channels.json` — qué fuentes están activas (`sources`, en orden de prioridad) y cómo emparejar cada canal de la guía con
  los canales de `/tv` (`match`: por `tvgId` o por `urlHas`, un trozo de la dirección del canal).
- `build.js` — corre todas las fuentes, calcula la hora de **fin** de cada programa (el inicio del
  siguiente) y escribe los archivos de salida. Si una fuente no responde, la omite y deja la guía
  anterior (nunca tira el proceso ni tumba el despliegue de la web).

## Salida (en `public/app/epg/`)

- `index.json` — lo que baja la app (un archivo por canal al abrir En vivo): **solo** los canales de
  `channels.json` y los que empareja algún canal de `/tv` (build.js lee `GET /v1/live`: 1 petición por
  refresco; si falla, mantiene los del index anterior). `{ updated, sources, channels: [{ id, name, source,
  tz, url, tvgId[], urlHas[], logo? }] }`. **En la web publicada, `/epg/index.json` lo arma al momento una
  Pages Function** (`pages/functions/epg/index.json.js`, 07-11): `all.json` filtrado con los canales de
  `/v1/live` de ese instante, así un canal recién conectado tiene guía al volver a abrir la app (sin esperar
  el refresco ni APK nueva). Si falla, entrega este archivo fijo. Consumo: 1 invocación por apertura de En
  vivo y ≤ 1 petición a la API por minuto (memoria de 60 s).
- `all.json` — igual, con **todos** los canales de la guía y `inApp` (si está en index.json). Lo usa la
  página https://tvchile.pages.dev/epg (catálogo con buscador; baja la programación solo de los que usas).
- `<id>.json` — un canal: `{ id, name, source, tz, updated, grid: { "1".."7": [programas] } }`
  donde `1`=Lunes … `7`=Domingo (día ISO) y cada programa es
  `{ start, stop, title, image }` con `start`/`stop` en `HH:MM` (24 h, hora de Chile).
  `stop` menor que `start` = termina de madrugada del día siguiente.

## Cómo la lee el cliente (app/web)

La parrilla es **semanal** (se repite por día de la semana), así que no hay que regenerarla cada
hora: el cliente toma el **día de la semana** y la **hora de ahora** en la zona del canal
(`America/Santiago`) y busca el programa en curso (`start ≤ ahora < stop`, con el salto de
madrugada) y el siguiente. Así la barra de avance y "A continuación" salen sin pedir nada al Worker.

## Publicación y refresco

- Se regenera **en cada publicación de la web** (`scripts/deploy-web.mjs` llama a `build.js` antes de
  copiar), y además el workflow `publicar.yml` la refresca solo **2 veces al día** (cron) publicando
  la web. No usa el Worker, D1 ni cuentas de fuentes: solo 1 descarga HTTP a la fuente por vuelta.
- Probar/generar a mano: `npm run epg:build` (escribe en `public/app/epg/`).

## Agregar una fuente nueva

1. Crear `sources/<nombre>.js` que exporte `fetchSource()` devolviendo
   `[{ id, name, tz, grid: { "1":[{start,title,image?}], … } }]` (solo la hora de inicio; `build.js`
   calcula el fin).
2. Agregar `"<nombre>"` a `sources` en `channels.json` y, si hace falta, el emparejamiento en `match`.

No hay que tocar `build.js` ni la app: toma las fuentes de `channels.json`.

## Copias de imágenes y logos en Pages (17-11)

`mirror.js` copia las imágenes de los programas de los canales de la app (WebP ≤ 960x540) a `/epg/img/` y los logos
por dirección de `/tv` (WebP sin pérdida ≤ 512 px) a `/epg/logo/`, con el nombre `<SHA-1 de la dirección, 16 letras>.webp`.
La guía apunta a las copias; la app arma la dirección del logo con la misma huella (`LogoMirror.kt`). Las copias se
guardan entre vueltas con `actions/cache` y, si faltan, se rebajan de Pages. La vuelta del cron solo publica si cambió
lo de hoy o mañana (`fingerprint.json`) o si lo publicado tiene más de 6 h.
