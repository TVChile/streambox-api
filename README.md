# StreamBox API

API REST para apps cliente (Android, web) que junta varias fuentes, **elige sola el mejor enlace que funciona** y esquiva enlaces caídos y videos señuelo. Corre gratis en **Cloudflare Workers + D1**, sin depender de ningún equipo encendido.

> ⚠️ **Antes de tocar el código, lee [AGENTS.md](AGENTS.md).** La regla principal del proyecto es consumir lo mínimo posible de los límites gratuitos de Cloudflare y de las cuentas de las fuentes.

---

## Desarrollo local (simula Cloudflare en tu PC)

```bash
npm install
cp .dev.vars.example .dev.vars   # y pon tus URLs de manifest en SOURCES
npm run dev
```

- API: `http://localhost:8787/v1/`
- App demo: `http://localhost:8787/app/`
- La base D1 local vive en `.wrangler/` y no gasta límites de Cloudflare.

El índice de búsqueda lo construye el cron. En local se dispara a mano: cada ejecución recorre unos 2.500 títulos del catálogo y añade a 100 de ellos los datos del buscador (títulos en español, reparto, géneros…). Hay que repetirlo hasta que `/v1/status` diga `searchPending: false`:

```bash
npm run cron:local
```

## Subir a Cloudflare (gratis)

1. Crea una cuenta en cloudflare.com e inicia sesión desde el proyecto:
   ```bash
   npx wrangler login
   ```
2. Crea la base de datos y copia el `database_id` que devuelve en `wrangler.toml`:
   ```bash
   npx wrangler d1 create streambox
   ```
3. Crea las tablas en la nube:
   ```bash
   npm run db:migrate:remote
   ```
4. Guarda las cuentas como secreto (pega la misma línea de `SOURCES` que tienes en `.dev.vars`):
   ```bash
   npx wrangler secret put SOURCES
   ```
5. Despliega:
   ```bash
   npm run deploy
   ```

Queda en `https://streambox-api.<tu-subdominio>.workers.dev`. El catálogo queda indexado en unos 45 minutos y el buscador se completa poco a poco (100 títulos cada 15 minutos, primero los más recientes; unas 18 horas para 7.000 títulos, solo la primera vez). Después el cron solo procesa los títulos nuevos, una vez al día.

Fichas en español latino (título, sinopsis, géneros y capítulos): secreto `TMDB_API_KEY`, una clave gratis de themoviedb.org (`npx wrangler secret put TMDB_API_KEY`). Sin ella, las fichas salen con los datos en inglés de Cinemeta. El tráiler es el latino si TMDB lo tiene; si no, el original en inglés (nunca el de España).

Fuentes de respaldo (p. ej. Addon Latam): secreto `SOURCES_EXTRA`, mismo formato que `SOURCES` (`npx wrangler secret put SOURCES_EXTRA`). El orden es la preferencia: primero `SOURCES` (Nuve+), luego `SOURCES_EXTRA`. Se reproduce de la mejor fuente que funcione en el dispositivo (aunque otra tenga más calidad); si sus cuentas están en límite o el enlace falla, se pasa sola a la siguiente.

La API pide clave: secreto `API_KEY` (`npx wrangler secret put API_KEY`). Las apps la envían en la cabecera `X-Api-Key` (o `?key=`). En local no hay clave.

Además, desde el navegador solo la pueden usar las webs de `ALLOWED_ORIGINS` (`wrangler.toml`); una web ajena recibe 403 sin gastar nada. Las apps Android/TV no se ven afectadas.

### Web pública (Cloudflare Pages)

La app web se publica aparte, en la raíz de **https://tvchile.pages.dev** (tráfico estático gratis):

```bash
npm run deploy:web
```

Copia `public/app` y escribe su `config.js` con la URL de la API y la clave de `.web.vars` (archivo local, no se sube a git: `API_BASE`, `API_KEY`, `PAGES_PROJECT`). La clave va en la URL de cada petición para que el navegador no haga consultas previas (CORS) que duplicarían las peticiones a la API.

---

## Endpoints

Todas las respuestas son JSON. Los errores tienen la forma `{ "error": { "code", "message" } }`.

### Explorar

| Ruta | Devuelve |
|---|---|
| `GET /v1/home?limit=20` | Filas para la pantalla de inicio: `{ rows: [{ id, type, title, items }] }` |
| `GET /v1/catalogs` | `{ catalogs: [{ id, type, title }] }` |
| `GET /v1/catalogs/:id?page=1` | `{ id, page, hasMore, items }` |
| `GET /v1/search?q=batman&type=movie&limit=30` | `{ query, corrected, results }` |

Cada *item* es `{ id, type, title, year, poster }`.

**Buscador.** Pensado para escribir como habla la gente; la app solo manda lo que se escribe:

| Escribe | Encuentra |
|---|---|
| `el padrino`, `volver al futuro`, `la casa de papel` | el título aunque la fuente lo tenga en inglés (o al revés) |
| `harry poter`, `jarri poter`, `bengadores`, `sherk` | errores de escritura y "de oído". `corrected` trae lo que se buscó en realidad (`"harry potter"`) para mostrar *Mostrando resultados para…*; es `null` si no hubo corrección |
| `spiderman`, `xmen`, `rocky 2` / `rocky ii` | palabras juntas o separadas, números y romanos |
| `tom cruise`, `nolan`, `batman nolan` | reparto famoso, dirección y creadores, solos o junto al título |
| `terror`, `comedias romanticas`, `marvel`, `pixar`, `netflix`, `doramas`, `series turcas` | géneros, sagas, estudios, cadenas, idioma y país |
| `peliculas de terror`, `la oficina temporada 3`, `batman 1989` | intención: prioriza películas/series y el año |
| `harry p` | la palabra que se está escribiendo (sirve para buscar mientras se teclea) |

Los resultados se ordenan por parecido con el título y por popularidad.

### Ficha

| Ruta | Devuelve |
|---|---|
| `GET /v1/movies/:id` | `{ id, type, title, year, poster, backdrop, logo, overview, genres, rating, runtime, cast, directors, trailer }` |
| `GET /v1/series/:id` | Lo mismo más `seasons: [{ number, episodes: [{ season, episode, title, overview, thumbnail, released }] }]` |

### Reproducir

La app **no elige servidor ni calidad**: pide reproducir y la API decide.

| Ruta | Uso |
|---|---|
| `GET /v1/movies/:id/prepare` | Llamar cuando el usuario se queda en la ficha (unos segundos): deja lista la lista de enlaces para que el play no la espere. **No gasta reproducciones** (no verifica nada). Responde `{ ready, links }`. |
| `GET /v1/series/:id/prepare/:season/:episode` | Lo mismo para un episodio. |
| `GET /v1/movies/:id/play` | Mejor enlace para una película. |
| `GET /v1/series/:id/play/:season/:episode` | Mejor enlace para un episodio. |

Parámetros de `play`:
- `codecs=h264,h265,av1`: códecs de video que soporta el dispositivo.
- `maxq=1080`: calidad máxima deseada (en celulares conviene 1080). Lo que la supera queda como última opción.
- `kbps=8000`: velocidad de descarga medida por el cliente. Se prefieren los enlaces cuya tasa de bits entra en esa red (con 25 % de margen), para que no se trabe.
- `attempt=N`: siguiente alternativa si la anterior no se pudo reproducir o la red no alcanza.
- `redirect=1`: responde con `302` al video en vez de JSON.

```json
{
  "url": "https://…", "headers": null,
  "quality": "1080p", "codec": "H265", "hdr": "SDR", "contentType": "video/x-matroska",
  "sizeBytes": 3394392534, "durationSec": 9120, "bitrateKbps": 2978,
  "video": { "codec": "H265", "width": 1920, "height": 800 },
  "audioTracks": [
    { "lang": "eng", "codec": "EAC3", "channels": 6, "name": null, "default": true },
    { "lang": "spa", "codec": "EAC3", "channels": 6, "name": "Latino", "default": false }
  ],
  "subtitles": [{ "lang": "spa", "codec": "SRT", "name": null }],
  "preferredAudio": 1,
  "attempt": 0, "remaining": 1,
  "alternatives": [{ "attempt": 1, "quality": "720p", "codec": "H265", "bitrateKbps": 1400, "verified": true }]
}
```

- `durationSec`, `bitrateKbps`, `video`, `audioTracks` y `subtitles` salen del encabezado del archivo, que la API ya lee al verificar el enlace: no cuestan descargas ni reproducciones extra.
- `preferredAudio`: índice de la pista recomendada (español; si hay varias, "Latino" o la marcada por defecto).
- `alternatives`: las demás opciones, en orden. Para cambiar, pide `play` con su `attempt`.

**Cómo elige**: primero lo que el dispositivo puede reproducir, sin pasar de `maxq`, luego lo que entra en su red (`kbps`), luego la mejor calidad, luego lo ya verificado y rápido. Antes de devolver un enlace comprueba que da video real. Si está caído, es un señuelo o la cuenta llegó a su límite, pasa al siguiente, y a otra cuenta si hace falta.

## Guía para clientes (para que todos funcionen igual de bien)

Cualquier cliente (web, Android, TV) debe seguir estas reglas. El reproductor web ya las cumple (`public/app/mkv-player.js` y `player-ui.js`).

| Objetivo | Qué hacer |
|---|---|
| Primer play rápido | Llamar a `prepare` cuando el usuario lleva ~2,5 s en la ficha (no gasta reproducciones). El enlace se verifica al tocar Reproducir (~1-2 s). Arrancar con ~2 s cargados, no esperar más. |
| No trabarse nunca | Búfer de 30 a 90 s por delante. Si se queda sin datos, esperar ~5 s antes de seguir (no reanudar con medio segundo). |
| Red insuficiente | Enviar `kbps` medido. Si hay 3 recargas en un minuto y `remaining > 0`, pedir `attempt + 1` y seguir en el mismo segundo. |
| Error al reproducir | Pedir `attempt + 1` y seguir en el mismo segundo, sin mostrar el error al usuario. Solo si no quedan alternativas, mostrar el error. |
| Saltos instantáneos | Saltar al keyframe más cercano; tras un salto, seguir con ~1 s listo. |
| Idioma | Seleccionar `preferredAudio` (español). Permitir cambiarlo desde un menú de audio. |
| Sin selectores técnicos | No mostrar servidores, códecs ni calidades: lo decide la API. |
| Consumo mínimo | No sondear la API en bucle; una petición por acción del usuario (ver AGENTS.md). |

### Android y Android TV (ExoPlayer / Media3)

ExoPlayer reproduce MKV y H265 de forma nativa. Para EAC3/AC3/DTS en todos los dispositivos, agrega el decodificador FFmpeg de Media3 (hay compilaciones listas, como `org.jellyfin.media3:media3-ffmpeg-decoder`).

```kotlin
// Búfer: arranque rápido, colchón grande y recarga sin tirones
val loadControl = DefaultLoadControl.Builder()
    .setBufferDurationsMs(
        30_000,  // mínimo por delante
        90_000,  // máximo por delante
        1_500,   // para empezar a reproducir (~2 s)
        5_000,   // tras quedarse sin datos
    )
    .setPrioritizeTimeOverSizeThresholds(true)
    .build()

val renderers = DefaultRenderersFactory(context)
    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER) // EAC3/DTS vía FFmpeg

val player = ExoPlayer.Builder(context, renderers)
    .setLoadControl(loadControl)
    .setSeekParameters(SeekParameters.CLOSEST_SYNC) // saltos instantáneos
    .build()

player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
    .setPreferredAudioLanguage("es")
    .build()

// Play: la API elige; el cliente informa qué puede reproducir y su velocidad
val kbps = bandwidthMeter.bitrateEstimate / 1000
val r = api.get("/v1/movies/$id/play?codecs=$codecs&maxq=$maxq&kbps=$kbps&attempt=$attempt")
player.setMediaItem(MediaItem.fromUri(r.url))
player.prepare()
player.seekTo(resumeMs)
player.play()

// Error o 3 recargas en un minuto: siguiente alternativa en el mismo punto
// if (r.remaining > 0) { attempt++; resumeMs = player.currentPosition; volver a pedir play }
```

- **`codecs`**: consulta `MediaCodecList` (por ejemplo, si hay decodificador `video/hevc`, incluye `h265`).
- **`maxq`**: 1080 en teléfonos; 2160 solo en TV 4K.
- **En TV**: navegación con el control remoto (flechas, OK, Atrás), foco siempre visible y botones grandes, como en el modo TV del reproductor web.

### Web

Los enlaces son MKV, con video H265/AV1 y audio EAC3 (Dolby), que los navegadores no abren solos. La app trae su propio reproductor (`public/app/mkv-player.js`), que funciona sin servidor:

1. Lee el MKV por partes con peticiones `Range` (bloques de 1 MB, 6 en paralelo) usando [libav.js](https://github.com/Yahweasel/libav.js) en un worker. El archivo se descarga una sola vez.
2. **Video**: lo reempaqueta a MP4 fragmentado sin recodificar (`fmp4.js`) y lo entrega al `<video>` con Media Source. H264 y AV1 funcionan en todos los navegadores modernos; H265 donde el dispositivo lo decodifica por hardware (la mayoría de los Android y muchos PCs).
3. **Audio**: elige la pista en español y la decodifica. EAC3/AC3/DTS con [ffmpeg.wasm](https://github.com/ffmpegwasm/ffmpeg.wasm) (31 MB desde unpkg, una sola vez, precargado al abrir la app); AAC/Opus con WebCodecs. Se reproduce con Web Audio sincronizado con el video (desfase medido: menos de 60 ms). Si el decodificador falla o se cuelga, se reinicia solo.
4. **Controles según el dispositivo** (`player-ui.js`): PC (ratón y teclado), celular (táctil, siempre en horizontal) y TV (control remoto). Se detecta solo; se puede forzar con `?ui=pc|mobile|tv`.

Si el CDN de la fuente no permite que el navegador lea el archivo (CORS), el reproductor usa `proxyUrl`, un proxy firmado de la API (`/v1/media/…`). Cuesta una petición al Worker por cada bloque, así que solo se usa como último recurso.

### Estado

`GET /v1/status`: tamaño del índice y estado de cada cuenta (en pausa, segundos restantes, último error).

---

## Arquitectura y consumo

| Pieza | Dónde | Cómo ahorra límites |
|---|---|---|
| API | Worker (`worker/src/`) | caché en memoria + D1 con *stale-while-revalidate*; respuestas con `Cache-Control` para que las apps no repitan peticiones |
| Caché | tabla `kv` de D1 | lectura por clave; escritura solo al refrescar |
| Búsqueda | FTS5 en D1 (`search.js`) | una consulta por búsqueda (dos si la primera no encuentra nada), máximo 200 filas leídas, empezando por las más populares (la popularidad va en el `rowid`); el vocabulario para corregir errores se lee una vez por instancia; resultados repetidos desde memoria |
| Índice | cron cada 15 min | por partes; con el índice completo termina tras una lectura; se renueva cada 24 h y solo escribe títulos nuevos |
| Catálogo como Stremio | `catalog.js`, `live.js`, `discover.js` | filas "populares/destacadas" de Cinemeta filtradas a lo que está en el catálogo (1 página + 1 lectura por clave, en caché 30 min); búsqueda en vivo en Cinemeta y en los buscadores de las fuentes solo si el índice da menos de 8 resultados y la búsqueda tiene 3+ letras (hasta 4 subpeticiones, en memoria; lo que trae una fuente entra al catálogo); descubrimiento en el cron: 6 títulos populares de Cinemeta cada 5 min, se pregunta a las fuentes sin límite y los que tienen entran al catálogo con su enlace fijo |
| Datos del buscador | cron + Wikidata (`enrich.js`) | una sola vez por título: 1 consulta a Wikidata cada 100 títulos nuevos, una fila de índice por título; si Wikidata falla 3 veces seguidas se indexa solo con el título. `WIKIDATA_URL = ""` lo desactiva |
| Fichas en latino | TMDB (`catalog.js`) | solo al armar una ficha que no está en caché (6 h): 2 subpeticiones en películas (ficha y tráiler) y 2 en series (el tráiler va junto con los capítulos) (hasta `TMDB_MAX_SEASONS` temporadas en una sola); 1 más si no hay sinopsis latina (se prueba la de España). Sin lecturas ni escrituras extra de D1: va en la misma caché de la ficha |
| Enlaces guardados | tabla `saved_links` (`streams.js`) | los videos con dirección fija (sin token ni vencimiento) de fuentes sin límite se guardan al verificarlos (`INSERT OR IGNORE`, 1 escritura la primera vez) y se siguen ofreciendo aunque la fuente se caiga; 1 lectura por clave en cada play; se borran si dejan de responder |
| Cosecha de enlaces fijos | cron (`harvest.js`) | `HARVEST_PER_RUN` películas cada `HARVEST_EVERY_MINUTES` (6 cada 5 min): 1 lista por fuente sin límite y hasta 2 verificaciones de 1 byte; salta las que ya tienen guardado; recorre el catálogo y repite a los 30 días; nunca toca fuentes con límite |
| Estado de cuentas | tabla `accounts` | se escribe solo cuando una cuenta entra en pausa |
| Verificación | `health.js` | solo el enlace que se va a reproducir (alternativas solo si falla), reutilizada `PLAY_REUSE_SECONDS`; el reproductor recibe la URL final |
| App demo | `public/` (assets) | archivos estáticos: no cuentan como peticiones al Worker |
| Caché del navegador | `public/app/sw.js` (service worker) | la web y las respuestas de inicio, catálogos, fichas y búsqueda quedan en el navegador: abren al instante y no se piden a la API mientras valga su `Cache-Control`; vencidas se muestran igual y se refrescan en segundo plano. `prepare`, `play` y el video nunca pasan por ahí |

La configuración está en `wrangler.toml` (`[vars]`), y los tokens en el secreto `SOURCES`.
