// Configuración a partir de las variables del Worker (wrangler.toml [vars] + secretos)
const memo = new WeakMap();

export function getConfig(env) {
  if (memo.has(env)) return memo.get(env);
  const num = (name, def) => {
    const v = Number(env[name]);
    return env[name] !== undefined && env[name] !== '' && Number.isFinite(v) ? v : def;
  };
  // "url" o "etiqueta=url", separadas por coma. Varias cuentas del mismo addon se usan de a una.
  const parseSources = (value) =>
    String(value || '')
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
      .map((entry, index) => {
        const m = /^([^=\s/]+)=(https?:\/\/.+)$/.exec(entry);
        const def = m ? { label: m[1], url: m[2] } : { label: null, url: entry };
        // "nombre+latino=url": de esa fuente solo cuentan los enlaces latinos (streamAllowed en health.js)
        if (def.label?.endsWith('+latino')) Object.assign(def, { label: def.label.slice(0, -7), latinoOnly: true });
        // Solo la dirección del addon ("https://videoapi.la"): se le agrega /manifest.json, como hace Stremio
        if (!/\/manifest\.json$/.test(def.url)) def.url = `${def.url.replace(/\/+$/, '')}/manifest.json`;
        return { ...def, index };
      });
  // "nombre=clave" separadas por coma: UN solo secreto (SOURCE_KEYS) con las claves de TODAS las fuentes con
  // token. Así agregar una fuente nueva no obliga a crear otro secreto: solo se le añade una línea aquí.
  const sourceKeys = Object.fromEntries(
    String(env.SOURCE_KEYS || '')
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
      .map((p) => {
        const i = p.indexOf('=');
        return [i < 0 ? p : p.slice(0, i).trim(), i < 0 ? '' : p.slice(i + 1).trim()];
      }),
  );
  const allSources = [...parseSources(env.SOURCES), ...parseSources(env.SOURCES_EXTRA), ...parseSources(env.SOURCES_PUBLIC)];
  const isNuve = (x) => /nuvehub/i.test(x.url);
  const nuveDevice = (env.NUVE_DEVICE ?? '1') !== '0';
  const cfg = {
    sourceKeys, // mapa nombre->clave (SOURCE_KEYS); cada fuente con token lee la suya de aquí
    // El orden es la preferencia: primero SOURCES (Nuve+, la mejor), luego SOURCES_EXTRA (otro secreto:
    // Addon Latam…), que se usan cuando las anteriores no pueden. Las cuentas se agrupan por addon: una
    // cuenta de Nuve+ puesta en SOURCES_EXTRA se suma a las de SOURCES, con su misma preferencia.
    // SOURCES_PUBLIC (wrangler.toml, no secreta): fuentes sin cuenta ni token, al final. Va aparte porque los
    // secretos no se pueden leer desde Cloudflare para agregarles algo sin borrar lo que tienen.
    // Nuve+ "en el dispositivo" (pedido del usuario, 02-11; nuve.js): el Worker NUNCA usa sus cuentas (ni catálogo,
    // ni búsqueda, ni fichas, ni play). Se quitan de la lista y su enlace solo se le pasa a la app de la casa, que
    // le pide los enlaces a Nuve+ al tocar Reproducir (como una persona). NUVE_DEVICE = "0" vuelve a lo de antes.
    sources: nuveDevice ? allSources.filter((x) => !isNuve(x)) : allSources,
    nuveDevice,
    // La cuenta que usa la app: la de SOURCE_KEYS ("nuve=https://…/manifest.json") o, si no, la ÚLTIMA de Nuve+ en
    // SOURCES / SOURCES_EXTRA (una sola cuenta, sin turnos: las demás no se tocan)
    nuveUrl: String(sourceKeys.nuve || allSources.filter(isNuve).at(-1)?.url || '').replace(/\/manifest\.json$/, '').replace(/\/+$/, ''),
    apiKey: env.API_KEY || '', // secreto en la nube: npx wrangler secret put API_KEY
    allowedOrigins: String(env.ALLOWED_ORIGINS || '')
      .split(',')
      .map((s) => s.trim().replace(/\/$/, ''))
      .filter(Boolean),
    sourceTimeoutMs: num('SOURCE_TIMEOUT_MS', 12000),
    checkTimeoutMs: num('CHECK_TIMEOUT_MS', 8000),
    minVideoBytes: num('MIN_VIDEO_MB', 15) * 1048576,
    limitCooldown: num('LIMIT_COOLDOWN', 600) * 1000,
    limitMinPause: num('LIMIT_MIN_PAUSE', 300) * 1000,
    rateLimitReserve: num('RATE_LIMIT_RESERVE', 10),
    sourceMaxFailures: num('SOURCE_MAX_FAILURES', 3),
    sourceCooldown: num('SOURCE_COOLDOWN', 120) * 1000,
    checkCacheTtl: num('CHECK_CACHE_TTL', 600) * 1000,
    streamCacheTtl: num('STREAM_CACHE_TTL', 300) * 1000,
    catalogTtl: num('CATALOG_TTL', 1800) * 1000,
    metaTtl: num('META_TTL', 21600) * 1000,
    manifestTtl: num('MANIFEST_TTL', 21600) * 1000,
    playReuseMs: num('PLAY_REUSE_SECONDS', 120) * 1000,
    indexRefresh: num('INDEX_REFRESH_HOURS', 24) * 3600 * 1000,
    indexPagesPerRun: num('INDEX_PAGES_PER_RUN', 25),
    // Fuentes que solo se recorren buscando (Addon Latam): 1 búsqueda cada N min (~200 títulos, ~700 escrituras)
    // Addons cuyas cuentas tienen límite de reproducciones (cada verificación gasta una): solo se
    // verifican al tocar Reproducir. Los demás (Addon Latam) sirven de respaldo verificado por adelantado.
    // Solo se muestra lo verificado como reproducible (verify.js). "0" lo apaga (muestra todo el catálogo).
    onlyPlayable: (env.ONLY_PLAYABLE ?? '1') !== '0',
    playLimitedAddons: String(env.PLAY_LIMITED_ADDONS ?? 'app.nuvehub.plus').split(',').map((s) => s.trim()).filter(Boolean),
    // Addons cuyos enlaces siempre funcionan salvo por el límite: la verificación solo mira la respuesta de
    // la fuente (límite o redirección al video), sin descargar nada del servidor del video.
    quickCheckAddons: String(env.QUICK_CHECK_ADDONS ?? 'app.nuvehub.plus').split(',').map((s) => s.trim()).filter(Boolean),
    // Si la fuente preferida no responde en este tiempo, el play entrega el respaldo ya verificado
    failoverMs: num('FAILOVER_MS', 2500),
    // Cuánto se espera la lista de enlaces de cada fuente al reproducir (una caída no frena el play)
    listTimeoutMs: num('LIST_TIMEOUT_MS', 5000),
    // Cosecha de enlaces fijos (harvest.js): N películas cada M minutos (0 = desactivada)
    harvestPerRun: num('HARVEST_PER_RUN', 6),
    harvestEveryMinutes: num('HARVEST_EVERY_MINUTES', 5),
    searchCrawlMinutes: num('SEARCH_CRAWL_MINUTES', 0), // 0 = apagado (lo reemplaza discover.js + búsqueda en vivo)
    // Descubrimiento (discover.js): N títulos populares de Cinemeta cada M min, hasta D por tipo (0 = apagado)
    discoverPerRun: num('DISCOVER_PER_RUN', 6),
    discoverEveryMinutes: num('DISCOVER_EVERY_MINUTES', 5),
    discoverDepth: num('DISCOVER_DEPTH', 3000),
    metadataUrl: String(env.METADATA_URL || 'https://v3-cinemeta.strem.io').replace(/\/$/, ''),
    // Fichas en español latino (TMDB). Sin clave se usan solo los datos en inglés de Cinemeta
    tmdbKey: env.TMDB_API_KEY || '', // secreto en la nube: npx wrangler secret put TMDB_API_KEY
    tmdbUrl: String(env.TMDB_URL || 'https://api.themoviedb.org/3').replace(/\/$/, ''),
    tmdbLang: env.TMDB_LANG || 'es-MX',
    tmdbMaxSeasons: num('TMDB_MAX_SEASONS', 10), // ~40 KB por temporada: más se acerca a los 10 ms de CPU
    // Datos extra para el buscador (títulos en español, reparto, géneros, popularidad). Vacío = desactivado
    wikidataUrl: env.WIKIDATA_URL === undefined ? 'https://query.wikidata.org/sparql' : String(env.WIKIDATA_URL),
    enrichPerRun: num('ENRICH_PER_RUN', 100), // ~3-5 ms de CPU por tanda (límite gratuito: 10 ms)
    // videoapi.la: fuente de embed gratuita (HLS). "0" la apaga.
    videoapiEnabled: (env.VIDEOAPI_ENABLED ?? '1') !== '0',
    // NetMirror (netmirror.js): espejo de Netflix, solo lo que trae audio latino. "0" la apaga.
    netmirrorEnabled: (env.NETMIRROR_ENABLED ?? '1') !== '0',
    netmirrorUrl: String(env.NETMIRROR_URL || 'https://net52.cc').replace(/\/$/, ''),
    // NasriPlay (nasriplay.js): API de embeds por TMDB, solo latino, enlace m3u8 directo. "0" la apaga.
    nasriplayEnabled: (env.NASRIPLAY_ENABLED ?? '1') !== '0',
    // La clave va en el secreto único SOURCE_KEYS ("nasriplay=np_live_..."); NASRIPLAY_KEY suelto sigue valiendo
    nasriplayKey: env.NASRIPLAY_KEY || sourceKeys.nasriplay || '',
    // TONPlayer (tonplayer.js): servidores multi-idioma por TMDB. Sin clave, sin cuenta. "0" la apaga.
    tonplayerEnabled: (env.TONPLAYER_ENABLED ?? '1') !== '0',
    // VidRift (vidrift.js): m3u8 con audio dual (latino + inglés), lo saca la app de Android. "0" la apaga.
    vidriftEnabled: (env.VIDRIFT_ENABLED ?? '1') !== '0',
    vidriftUrl: String(env.VIDRIFT_URL || 'https://embed.vidrift.net').replace(/\/$/, ''),
    // "1": VidRift va ANTES que Nuve+ para todos (prueba, pedido del usuario 11-11). Cada equipo también puede pedirlo
    // con vrfirst=1 (Configuración → "Probar VidRift primero")
    vidriftFirst: env.VIDRIFT_FIRST === '1',
    vidriftParent: String(env.VIDRIFT_PARENT || 'https://7movies.ac').replace(/\/$/, ''),
    // GnulaHD (gnula.js, 12-11): latino hasta 1080p. El Worker verifica y la app saca el enlace. "0" la apaga.
    gnulaEnabled: (env.GNULA_ENABLED ?? '1') !== '0',
    // Catálogo de Nuve+ guardado en D1 (nuvecat.js, pedido del usuario 17-11; excepción a la REGLA 4 solo para las listas)
    nuveCatalog: (env.NUVE_CATALOG ?? '1') !== '0',
    // "1": GnulaHD va PRIMERA para todos, antes que Mi fuente, Nuve+ y VidRift (prueba, pedido del usuario 13-11)
    gnulaFirst: env.GNULA_FIRST === '1',
    // NetMirror (Netflix y Prime, lo saca la app) primero al reproducir (pedido del usuario 15-11)
    netmirrorFirst: env.NETMIRROR_FIRST === '1',
    // LaMovie (torrents dual latino+inglés 1080p, la saca la app) (pedido del usuario 15-11)
    lamovieEnabled: (env.LAMOVIE_ENABLED ?? '1') !== '0',
    moviedaysEnabled: (env.MOVIEDAYS_ENABLED ?? '1') !== '0',
    mubiplexEnabled: (env.MUBIPLEX_ENABLED ?? '1') !== '0',
    fuegocineEnabled: (env.FUEGOCINE_ENABLED ?? '1') !== '0',
    // AnimeAV1 (animeav1.js, 02-12): anime en latino y japonés subtitulado. "0" la apaga
    animeav1Enabled: (env.ANIMEAV1_ENABLED ?? '1') !== '0',
    // Índice IMDb → AnimeAV1 en Pages (scripts/anime-index.mjs)
    animeIndexUrl: String(env.ANIME_INDEX_URL || 'https://tvchile.pages.dev/anime').replace(/\/$/, ''),
    // «Omitir intro» (skip.js, 02-12): índice IMDb → MyAnimeList en Pages (scripts/skip-index.mjs) para AniSkip
    skipIndexUrl: String(env.SKIP_INDEX_URL || 'https://tvchile.pages.dev/skip/mal').replace(/\/$/, ''),
    // SkipMe.db: base pública de tiempos (intro/recap/créditos), la misma que usa el plugin de Jellyfin
    // intro-skipper/skipme.db-plugin. URL REAL sacada del DLL oficial del plugin v0.2.6.0: https://database.skipme.deno.net/v3
    // (el db.skipme.workers.dev que se probó primero era un host viejo ya cerrado). Se consulta igual que el plugin:
    // POST /v3/movies (y /v3/shows) por lotes con el User-Agent "SkipMe.db/0.0" (rechaza a otros clientes: por eso el
    // 02-12 respondía «Client not supported»). ENCENDIDA en wrangler.toml ("1", pedido del usuario 03-12); default "0".
    // Estado 03-12 (probado desde la sesión): el servidor responde pero da 500 en todas las consultas (imdb/tmdb/tvdb) —
    // su backend (Deno Deploy) está caído/suspendido, concuerda con el issue #40 del plugin «Functionally Dead?». La
    // integración está CORRECTA y empezará a devolver tiempos sola en cuanto su servidor vuelva; mientras tanto cada
    // capítulo hace 1 subpetición que falla, en paralelo con las otras fuentes, sin romper nada. Ojo con la licencia
    // (NOTICE del plugin): limita los datos a Jellyfin y prohíbe los «skip-segment services» y la recolección automática.
    skipmeEnabled: (env.SKIPME_ENABLED ?? '1') !== '0', // sin variable en wrangler.toml (tope de 64)
    skipmeUrl: String(env.SKIPME_URL || 'https://database.skipme.deno.net/v3').replace(/\/$/, ''),
    lamovieUrl: env.LAMOVIE_URL || 'https://lamovie.org',
    // CineCalidad (cinecalidad.js, 02-12): solo su Filemoon (latino + inglés 1080p), lo saca la app. "0" la apaga
    cinecalidadEnabled: (env.CINECALIDAD_ENABLED ?? '1') !== '0',
    cinecalidadUrl: String(env.CINECALIDAD_URL || 'https://www.cinecalidad.my').replace(/\/$/, ''),
    gnulaUrl: String(env.GNULA_URL || 'https://ww3.gnulahd.nu').replace(/\/$/, ''),
    // Peerflix (peerflix.js): torrents, solo latino y solo en la app de Android (la reproduce el teléfono). "0" la apaga.
    peerflixEnabled: (env.PEERFLIX_ENABLED ?? '1') !== '0',
    peerflixUrl: String(env.PEERFLIX_URL || 'https://peerflix.mov').replace(/\/$/, ''),
  };
  memo.set(env, cfg);
  return cfg;
}
