# Traspaso (18-10-2026)

Nota para seguir el trabajo desde una sesión nueva (en la nube o en otro equipo). Lo permanente está en `CLAUDE.md` y `AGENTS.md`; aquí va el estado del momento y lo pendiente.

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
- **Catálogo de Addon Latam** (`SOURCES_EXTRA`): su catálogo solo muestra 40 estrenos, pero buscando tiene muchísimo más (de una muestra, 55 % de las películas y 85 % de las series no estaban en el catálogo). El cron lo recorre con ~150 búsquedas por tipo, 1 cada `SEARCH_CRAWL_MINUTES` (60 el 18-10; **pasar a 20 desde el 19-10**). Progreso en la tabla `crawl` (`…~search~…`).
- **Enlaces guardados** (`saved_links`, migración 0003): los videos de dirección fija de Addon Latam se guardan y se usan aunque Latam se caiga; se borran si dejan de responder. El play espera como mucho `LIST_TIMEOUT_MS` (5 s) la lista de cada fuente.
- **Cosecha de enlaces fijos** (`harvest.js`): el cron guarda los videos fijos de las películas aunque nadie las haya reproducido (6 cada 5 min; con el cron en */15, 6 cada 15 min). Series: solo al reproducir cada episodio.
- **TEMPORAL:** el cron corre cada 2 min hasta vaciar la cola del buscador. Cuando `/v1/status` diga `searchPending: false`, volver a `*/15` en `wrangler.toml` y publicar.
- En la nube no hay `node_modules`: `npm run deploy` falla con "wrangler: not found". Usar `npx wrangler deploy` (o `npm ci` antes).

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
