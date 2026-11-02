# Reglas del proyecto (para humanos e IAs)

Este proyecto corre en planes **gratuitos** (Cloudflare Workers + D1) y usa **cuentas con límite de reproducciones**. Superar un límite significa que el servicio deja de funcionar hasta el día siguiente (o que una cuenta queda bloqueada). Por eso hay una regla por encima de todas:

> **REGLA 1: consumir lo mínimo posible de cada límite.** Todo cambio debe justificar cuántas peticiones, lecturas, escrituras y reproducciones gasta. Si existe una forma de hacer lo mismo gastando menos, se usa esa. Un cambio que aumente el consumo sin necesidad es un error, aunque funcione.

> **REGLA 2: si no hay video reproducible, el título no existe para la API.** Ningún endpoint (catálogo, filas, búsqueda, fichas en listas, descubrimiento) muestra un título que no tenga al menos un enlace verificado que da video real (`titles.ok = 1`). Vale para **todas** las fuentes, también las que no son addons Stremio (embeds como videoapi.la): una fuente nueva debe pasar por la misma verificación (`verify.js`) y nunca se marca un título como reproducible solo porque la fuente "lo tiene" (un embed o una ficha no bastan: hay que comprobar que el video responde). Un enlace caído no cuenta. Si un play falla en todos sus enlaces, el título se oculta al instante. Mostrar algo que no se puede reproducir es un error grave.
> **Excepción: Nuve+** (y cualquier fuente de `QUICK_CHECK_ADDONS`). Sus enlaces siempre funcionan salvo por el límite, y verificarlos gastaría reproducciones (REGLA 1). Lo que está en su catálogo o sale en su buscador se da por reproducible sin pedirle nada por título, como hasta ahora. Esta regla no cambia nada de cómo se trata a Nuve+: no se le agregan verificaciones ni peticiones.
> **Excepción: videoapi.la** (pedido del usuario). Su catálogo público solo lista lo que tiene video; sus filas y su buscador se muestran sin verificar título por título. El play entrega su **enlace directo** (m3u8) para el reproductor de la web, **nunca un iframe/embed**: su reproductor a veces entrega enlaces atados al agente (User-Agent) con que se abrió (`i=0.3`: con otro agente, 403; comprobado el 20-10 desde una misma red; no se probó si además dependen de la IP. Por eso la app de Android los saca y reproduce con el mismo agente de PC) y a veces libres (`i=0.0`), así que se pide de nuevo hasta tener uno libre en un servidor sano (`p3.vimeos.zip` tiene el certificado vencido). Si solo entrega atados (muchos títulos: siempre `i=0.3`), el play devuelve `extract: { player }` y la **extensión de TV Chile** (`extension/`, se instala desde `/extension/` de la web) lo saca desde el navegador del usuario, con su IP; sin la extensión, la web pide instalarla y **no** marca el título como caído. Sus WWE, anime y novelas van por `/e/wwe/`, `/e/anime/` y `/e/novel/` (no `/e/movie/` ni `/e/tv/`): la verificación prueba esas rutas antes de decir que no lo tiene (si no, los marcaba caídos). Su CDN responde 403 a Cloudflare: el Worker no puede verificar el video; lo prueba el navegador, y si ningún enlace reproduce, la web avisa (`/dead`) y el título se oculta al instante. Su enlace nunca le gana a uno de otra fuente (va último, no es respaldo del play).
> **NetMirror** (**apagada desde el 28-10**, pedido del usuario: `NETMIRROR_ENABLED = "0"`) (`netmirror.js`, pedido del usuario, 24-10; espejo de Netflix, no es addon Stremio, sin cuenta ni límite). **Solo cuenta lo que trae audio latino**: un título o episodio existe para la API solo si su m3u8 maestro tiene una pista `LANGUAGE="spa"` (Netflix llama "Spanish" al latino; el de España es `eu_spa` / "European Spanish" y no cuenta). La verificación llega hasta el m3u8 maestro (responde y trae latino), no a los trozos de video; si no reproduce, la web o la app avisan (`/dead`). Necesita un **pase** (cookie `t_hash_t`, ~15 h) que saca solo el cron (`netmirrorStep`); sin pase, todo es "no se sabe" (nunca oculta un título, tampoco en el play). **El pase solo sirve en la región donde se sacó** (24-10: sacado en IAD, rechazado en GIG): todas las peticiones a NetMirror salen del Durable Object `NetMirrorProxy` (este de Norteamérica, `locationHint: "enam"`); nunca llamarlo con `fetch` directo desde el Worker. **Desde el 24-10 NetMirror ya no da el pase a IPs de servidores** (403 en `userver` desde Cloudflare y GitHub; sí a la conexión de una casa, como el plugin de CloudStream): sin pase en la API, el play entrega `netmirror: { base, type, imdb, name, year, season, episode, id?, seasons?, episodeId? }` y la **app de Android 1.5.0+** (`NetMirror.kt`, avisa con `nm=1`) saca el pase, busca el título, pide el m3u8 y revisa el latino desde el teléfono. Si se sabe que NetMirror lo tiene (id guardado), va como una opción más; si no, solo cuando no queda otra. La web no puede (sin pase no hay NetMirror en la web). Sin pase la API no puede verificar títulos nuevos de NetMirror: los ya verificados siguen. Si el pase falla, el cron reintenta con espera creciente (30 min → 6 h). Su CDN exige `Referer: https://net52.cc/`: la app de Android lo manda (`headers` del play); la web solo con la extensión 1.1.0+ (regla `declarativeNetRequest`), que avisa con `ext=1`; sin ella, NetMirror va último y la web pide instalar la extensión. Se verifica solo si ninguna otra fuente confirmó el título (no gasta en lo ya sabido). Nunca se guarda su enlace (lleva token). El dominio cambia de número (`NETMIRROR_URL`).

> **Peerflix** (`peerflix.js` + `Torrent.kt` de la app, pedido del usuario, 02-11): addon Stremio de **torrents**. Solo en la **app de Android** (la web no puede bajar torrents) y solo lo que trae **audio latino**. **No agrega títulos al catálogo** (un torrent no se puede verificar con 1 byte desde el servidor: REGLA 2): solo es una opción más al reproducir lo que ya existe, después de las fuentes configuradas. El Worker **no le pide nada** (0 subpeticiones, 0 lecturas, 0 escrituras): la lista la pide el teléfono. Nunca se guarda (no es una dirección fija). El teléfono **no comparte** (nunca le sube video a nadie) y borra lo bajado al salir.

> **Mi fuente** (`mifuente.js`, pedido del usuario, 30-10): videos propios en buckets R2/B2/S3 o enlaces de video pegados a mano, asignados a un título desde `/mifuente`. Cumple la REGLA 2 sin excepción: un video se acepta solo si responde con video (1 byte) y la verificación del cron lo vuelve a probar cada 7 días; al quitar un video o un bucket, sus títulos se vuelven a verificar en la próxima vuelta (si nadie más los tiene, se ocultan). Su enlace lleva firma: nunca va a `saved_links`. Al reproducir va justo después de Nuve+ y antes que las demás fuentes, sin importar la calidad (pedido del usuario). Consumo: sin buckets, 0 lecturas por play (la lista vive en memoria 5 min); con buckets, 1 lectura por índice y 1 subpetición por play o verificación. Sin límite de reproducciones (de las cuentas de la nube solo cuenta la descarga, que en R2 es gratis).

> **REGLA 3: los IPTV no son video reproducible.** Ningún enlace de IPTV cuenta para mostrar un título, para el play ni para la verificación: no entra a las listas de enlaces, no se verifica, no se guarda (`saved_links`) y no se entrega al reproductor. Un título que solo tenga enlaces IPTV **no se muestra** (REGLA 2). Son IPTV: los paneles Xtream de Addon Latam (IP directa o `sslip.io`, `/live/play/…`, `/movie|series|live/<usuario>/<clave>/<id>`) y los servidores con "iptv" en el nombre (`vod.xuperiptv.com`, `vod-r2.lioniptv.us`…). Se reconocen con `isIptv()` en `health.js`: cualquier código nuevo que liste, verifique, guarde o entregue enlaces debe pasar por ese filtro. Motivo (pedido del usuario, 19-10): son muy inestables y lentos (1 conexión por cuenta, error 509 al volver a abrir, `http` que obliga a usar el proxy). Si aparece otro tipo de IPTV, se agrega a `isIptv()`; nunca se hace una excepción.

## Límites que hay que proteger

| Servicio | Límite gratuito | Qué lo consume |
|---|---|---|
| Cloudflare Workers | 100.000 peticiones/día | cada petición a la API |
| Workers | 10 ms de CPU por petición | parsear JSON grandes, bucles sobre muchos datos |
| Workers | 50 subpeticiones (`fetch`) por petición | llamadas a fuentes, verificaciones, Cinemeta |
| D1 | 5.000.000 filas leídas/día | cada `SELECT` (las filas *recorridas*, no solo las devueltas) |
| D1 | 100.000 filas escritas/día | cada `INSERT`/`UPDATE`/`DELETE` |
| D1 | 5 GB | tamaño de la base |
| Cron Triggers | cada ejecución es una invocación | frecuencia del cron |
| Cuentas de Nuve+ (y similares) | límite de reproducciones por cuenta | **cada verificación de un enlace cuenta como una reproducción** |
| Cinemeta y otras APIs públicas | sin límite publicado: no abusar | cada ficha no cacheada |

## Reglas concretas

### Caché
1. **Siempre caché primero.** Orden: memoria de la instancia → tabla `kv` de D1 → origen. Nunca ir al origen si hay un dato válido.
2. **Stale-while-revalidate**: si el dato venció, se responde con el viejo y se refresca en segundo plano (`ctx.waitUntil`). El usuario nunca espera por un refresco.
3. Los TTL largos son la norma (catálogos 30 min, fichas 6 h, manifests 6 h). Para acortar un TTL hay que justificarlo.
4. No usar la Cache API de Cloudflare (`caches.default`): en `*.workers.dev` no funciona. Usar `kv` de D1 + memoria.

### D1
5. **Leer solo por clave primaria o índice.** Prohibido `SELECT *` sin `WHERE` sobre tablas grandes y prohibido `LIKE '%…%'`: la búsqueda va por la tabla FTS5.
6. **No escribir si nada cambió.** Usar `INSERT OR IGNORE` y escribir solo cuando el estado cambia (ej. una cuenta entra o sale de límite), nunca contadores por petición.
7. Agrupar escrituras con `db.batch()`.
8. Las tareas de limpieza (`DELETE` de caché vencida) van en el cron, no en peticiones de usuarios.

### Fuentes y cuentas
9. **Cada verificación gasta una reproducción.** Solo se verifica al tocar Reproducir, y solo el enlace que se va a reproducir (las alternativas, solo si ese falla); nunca por adelantado ni al abrir una ficha. Las cuentas se usan de a una (la siguiente cuando la anterior llega al límite). El play resuelve todo en una sola vuelta: el respaldo de una fuente sin límite (`PLAY_LIMITED_ADDONS` dice cuáles tienen límite) se verifica al mismo tiempo, y si la preferida avisa límite, da error o tarda más de `FAILOVER_MS` se entrega ese, sin hacer esperar al usuario probando más. Se reutiliza una verificación reciente (`PLAY_REUSE_SECONDS`) en vez de repetirla.
10. Al reproducir se entrega la **URL final ya verificada**, para que el reproductor no vuelva a pasar por la fuente.
11. Si una cuenta avisa límite, **se pausa hasta que se levante** y no se le pide nada más. Nunca reintentar en bucle contra una fuente limitada.
12. Respetar `RateLimit-Remaining`: frenar antes de llegar a cero (`RATE_LIMIT_RESERVE`).
12b. **Enlaces fijos, para siempre y con cualquier fuente.** Si una fuente entrega una dirección de video fija (sin token ni vencimiento), se guarda (`saved_links`) y se sigue usando aunque la fuente se caiga, mientras el video responda; si deja de responder, se borra. Nunca se guardan direcciones `http` (el navegador las bloquea y habría que pasarlas por el proxy), con token, que vencen, que pasan por el servidor del addon o que llevan una cuenta en la ruta (IPTV: `/movie/<usuario>/<contraseña>/…`), ni las de fuentes con límite de reproducciones (`PLAY_LIMITED_ADDONS`). Se guardan al reproducir y, además, el cron los cosecha de a poco para todo el catálogo aunque nadie los haya reproducido (`harvest.js`: verificación de 1 byte, sin bajar video). Funciona solo para cualquier fuente nueva: no hay que programar nada por fuente.
12c. **El play siempre entrega un enlace seguro sin hacer esperar.** Prefiere la mejor fuente (orden de `SOURCES` y luego `SOURCES_EXTRA`), pero verifica en paralelo un respaldo de una fuente sin límite y lo entrega si la preferida avisa límite, da error o tarda más de `FAILOVER_MS`. Nunca se confía a ciegas en una fuente, aunque "siempre funcione".

13b. **El proxy de video (`/v1/media`) es caro**: cada bloque que pide el motor MKV de la web es una petición al Worker (por el proxy los bloques son de 4 MB: una película de 1,3 GB ≈ 325 peticiones; con `<video>` el navegador lo pide de corrido). Solo se usa si el CDN no permite CORS o el video es `http` (la web es https). Antes del proxy: probar la versión `https` del enlace (`health.js`) y, desde un navegador, preferir enlaces https. Nunca hacer pasar el video por la API si el navegador puede leerlo directo, y no reducir el tamaño de bloque del proxy.
13c. El reproductor web (`mkv-player.js`) y sus librerías (libav.js, ffmpeg.wasm) se cargan desde CDNs públicos; no servirlos desde la API. El video va del CDN de la fuente directo al navegador.

### Catálogo (como Stremio)
- El catálogo base es Cinemeta (todo IMDb): filas "populares/destacadas" mostrando solo lo que está en el catálogo, búsqueda en vivo cuando el índice encuentra poco, y el descubrimiento del cron que agrega lo popular que tiene alguna fuente sin límite. No hace falta copiar el catálogo de una fuente: se le pregunta por cada título.
- El recorrido por búsquedas (`SEARCH_CRAWL_MINUTES`) queda apagado: escribía ~700 filas por búsqueda.
- **Solo se muestra lo que se puede reproducir** (REGLA 2; `verify.js`, `ONLY_PLAYABLE`): un título aparece en el catálogo, las filas o la búsqueda solo si está verificado (`titles.ok = 1`); nunca uno sin verificar. Lo de Nuve+ (fuentes de `QUICK_CHECK_ADDONS`) se da por bueno por estar en su catálogo o su buscador, sin pedirle nada por título (su cupo de peticiones es de los play). Lo demás se verifica con fuentes sin límite (lista + 1 byte), al momento en la búsqueda (el Worker se llama a sí mismo por `SELF`, cada llamada con su cupo de 50 subpeticiones) y cada 7 días en el cron. Un play que falla en todos sus enlaces lo oculta al instante.

### Al agregar una fuente o cuenta nueva
- **Toda fuente debe aportar su catálogo reproducible**, no solo servir de respaldo. Esto significa que la verificación (`verify.js`) debe probarla para que los títulos que tenga se marquen `ok = 1` y aparezcan en el catálogo, las filas, la búsqueda y el descubrimiento. Una fuente que solo entrega enlaces al reproducir pero no aporta títulos al catálogo está incompleta.
- **Toda fuente debe aparecer en `/v1/status`** con su nombre, estado y cuentas. Las que no son addons Stremio (como videoapi.la) deben tener su propia entrada en la respuesta de status.
- Revisar primero su manifest y una lista de enlaces (no gastan reproducciones); probar un enlace una sola vez.
- `SOURCES` y `SOURCES_EXTRA` (secretos) no se pueden leer desde Cloudflare. Una fuente **con cuenta o token** nueva va en un secreto; una **sin cuenta ni token** va en `SOURCES_PUBLIC` de `wrangler.toml` (formato `etiqueta=url`, etiqueta sin espacios, separadas por coma). Las cuentas de un mismo addon se agrupan solas.
- Si el addon está detrás de Cloudflare y bloquea IPs de centros de datos, probarlo desde un Worker temporal (y borrarlo después): lo que importa es si responde al Worker.
- La preferencia es el orden: primero `SOURCES`, luego `SOURCES_EXTRA` en su orden. Si la fuente nueva debe ir antes que otra, decirlo y ajustar el orden.
- Si sus cuentas tienen límite de reproducciones, agregar el id de su manifest a `PLAY_LIMITED_ADDONS`. Si sus enlaces siempre funcionan salvo por el límite (como Nuve+), también a `QUICK_CHECK_ADDONS`.
- Si tiene buscador, la búsqueda en vivo lo usa sola; si no tiene límite de reproducciones, el descubrimiento le pregunta por los títulos populares. No hay que copiar su catálogo.
- Sus enlaces fijos se guardan solos (regla 12b).

### Workers
13. Mantener el trabajo por petición pequeño: nada de recorrer todo el índice en memoria ni parsear JSON enormes en cada petición.
14. Contar las subpeticiones: un endpoint no debe acercarse a 50 `fetch`.
15. El cron solo trabaja cuando hay algo pendiente (índice incompleto o vencido); si no, termina tras una lectura.

### Pruebas y desarrollo
16. **No probar contra las fuentes reales en bucle.** Para probar lógica (rotación, señuelos, límites) usar fuentes simuladas locales. Contra las reales: una prueba puntual, nunca scripts repetitivos, ni benchmarks, ni recargas automáticas.
17. Desarrollar con `npm run dev` (simula Workers y D1 en local, sin gastar los límites de Cloudflare).
18. No añadir sondeos periódicos (*polling*) desde las apps: preferir una petición que espere o reintentos con espera creciente y tope.

### Al proponer un cambio
19. Indicar en la descripción del cambio (commit/PR) cómo afecta al consumo: peticiones, lecturas y escrituras de D1, subpeticiones y reproducciones. Si sube, explicar por qué es inevitable.
