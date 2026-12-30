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
        // "nombre+play=url" (17-12): solo al reproducir. No hace aparecer títulos (verificación, búsqueda, catálogos,
        // descubrimiento y cosecha no la usan): es una opción más en lo que otra fuente ya confirmó (REGLA 2)
        if (def.label?.endsWith('+play')) Object.assign(def, { label: def.label.slice(0, -5), playOnly: true });
        if (def.label?.endsWith('+latino')) Object.assign(def, { label: def.label.slice(0, -7), latinoOnly: true });
        if (def.label?.endsWith('+play')) Object.assign(def, { label: def.label.slice(0, -5), playOnly: true });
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
  // 03-12: tope de 64 variables del plan gratis → las fuentes vienen encendidas de fábrica; wrangler.toml solo nombra
  // las apagadas (FUENTES_APAGADAS) y las primeras (FUENTES_PRIMERO). Una variable vieja (X_ENABLED / X_FIRST) manda.
  const words = (v) => new Set(String(v || '').split(',').map((x) => x.trim().toLowerCase()).filter(Boolean));
  const fuentesOff = words(env.FUENTES_APAGADAS);
  const fuentesFirst = words(env.FUENTES_PRIMERO);
  const on = (name, legacy) => (env[legacy] != null && env[legacy] !== '' ? env[legacy] !== '0' : !fuentesOff.has(name));
  const first = (name, legacy) => (env[legacy] != null && env[legacy] !== '' ? env[legacy] === '1' : fuentesFirst.has(name));
  const nuveDevice = on('nuve-device', 'NUVE_DEVICE');
  const cfg = {
    sourceKeys, // mapa nombre->clave (SOURCE_KEYS); cada fuente con token lee la suya de aquí
    // 14-12 (pedido del usuario: «pausar videoapi.la solo en Dexter»): fuentes pausadas en un título, sin apagarlas en
    // los demás. FUENTES_PAUSADAS_EN = "fuente:tt…,fuente:tt…" (el id de la fuente como en el play: videoapi.la,
    // gnula, netmirror…). Mapa id del título (sin temporada ni capítulo) → ids de fuentes
    // 14-12 (pedido del usuario): títulos sacados de la API por un rato. TITULOS_OCULTOS = "tt…,tt…" (solo el aviso a las
    // apps en /v1/edits, para Continuar viendo; ocultarlo en el catálogo va por migración: ver CLAUDE.md, «Dexter oculto»)
    hiddenTitles: String(env.TITULOS_OCULTOS || '').split(',').map((x) => x.trim()).filter(Boolean),
    pausedIn: String(env.FUENTES_PAUSADAS_EN || '').split(',').map((x) => x.trim()).filter(Boolean).reduce((m, x) => {
      const at = x.lastIndexOf(':'); if (at <= 0) return m;
      const src = x.slice(0, at).trim(), tt = x.slice(at + 1).trim();
      if (src && tt) m.set(tt, [...(m.get(tt) || []), src]);
      return m;
    }, new Map()),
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
    videoapiEnabled: on('videoapi', 'VIDEOAPI_ENABLED'),
    // NetMirror (netmirror.js): espejo de Netflix, solo lo que trae audio latino. "0" la apaga.
    netmirrorEnabled: on('netmirror', 'NETMIRROR_ENABLED'),
    netmirrorUrl: String(env.NETMIRROR_URL || 'https://net52.cc').replace(/\/$/, ''),
    // NasriPlay (nasriplay.js): API de embeds por TMDB, solo latino, enlace m3u8 directo. "0" la apaga.
    nasriplayEnabled: on('nasriplay', 'NASRIPLAY_ENABLED'),
    // La clave va en el secreto único SOURCE_KEYS ("nasriplay=np_live_..."); NASRIPLAY_KEY suelto sigue valiendo
    nasriplayKey: env.NASRIPLAY_KEY || sourceKeys.nasriplay || '',
    // TONPlayer (tonplayer.js): servidores multi-idioma por TMDB. Sin clave, sin cuenta. "0" la apaga.
    tonplayerEnabled: on('tonplayer', 'TONPLAYER_ENABLED'),
    // VidRift (vidrift.js): m3u8 con audio dual (latino + inglés), lo saca la app de Android. "0" la apaga.
    vidriftEnabled: on('vidrift', 'VIDRIFT_ENABLED'),
    vidriftUrl: String(env.VIDRIFT_URL || 'https://embed.vidrift.net').replace(/\/$/, ''),
    // "1": VidRift va ANTES que Nuve+ para todos (prueba, pedido del usuario 11-11). Cada equipo también puede pedirlo
    // con vrfirst=1 (Configuración → "Probar VidRift primero")
    vidriftFirst: first('vidrift', 'VIDRIFT_FIRST'),
    vidriftParent: String(env.VIDRIFT_PARENT || 'https://7movies.ac').replace(/\/$/, ''),
    // GnulaHD (gnula.js, 12-11): latino hasta 1080p. El Worker verifica y la app saca el enlace. "0" la apaga.
    gnulaEnabled: on('gnula', 'GNULA_ENABLED'),
    // Catálogo de Nuve+ guardado en D1 (nuvecat.js, pedido del usuario 17-11; excepción a la REGLA 4 solo para las listas)
    nuveCatalog: on('nuve-catalogo', 'NUVE_CATALOG'),
    // Catálogo de Netflix y Prime a D1 vía TMDB (netmirrorcat.js, 11-12): la app los reproduce por NetMirror desde la
    // casa (el Worker no alcanza NetMirror). Se apaga con «netmirror-catalogo» en FUENTES_APAGADAS
    netmirrorCatalog: on('netmirror-catalogo', 'NETMIRROR_CATALOG'),
    // "1": GnulaHD va PRIMERA para todos, antes que Mi fuente, Nuve+ y VidRift (prueba, pedido del usuario 13-11)
    gnulaFirst: first('gnula', 'GNULA_FIRST'),
    // NetMirror (Netflix y Prime, lo saca la app) primero al reproducir (pedido del usuario 15-11)
    netmirrorFirst: first('netmirror', 'NETMIRROR_FIRST'),
    // LaMovie (torrents dual latino+inglés 1080p, la saca la app) (pedido del usuario 15-11)
    lamovieEnabled: on('lamovie', 'LAMOVIE_ENABLED'),
    moviedaysEnabled: on('moviedays', 'MOVIEDAYS_ENABLED'),
    mubiplexEnabled: on('mubiplex', 'MUBIPLEX_ENABLED'),
    // archive.org (archive.js, 14-12): última opción de servidor al reproducir, no aporta títulos. «archive» en FUENTES_APAGADAS la apaga
    archiveEnabled: on('archive', 'ARCHIVE_ENABLED'),
    fuegocineEnabled: on('fuegocine', 'FUEGOCINE_ENABLED'),
    // VerCineCalidad (vercine.js, 05-12): UFOLoad, latino + inglés 1080p. Se apaga con «vercine» en FUENTES_APAGADAS
    vercineEnabled: on('vercine', 'VERCINE_ENABLED'),
    vercineCatalog: env.VERCINE_CATALOG !== '0', // 26-12: suma su catálogo por IMDb (vercineStep)
    // Pro Flixs (proflix.js, 13-12): blog de estrenos con Pixeldrain (MKV latino 1080p directo). Índice en Pages
    // (scripts/proflix-index.mjs). Se apaga con «proflix» en FUENTES_APAGADAS
    proflixEnabled: on('proflix', 'PROFLIX_ENABLED'),
    proflixIndexUrl: String(env.PROFLIX_INDEX_URL || 'https://tvchile.pages.dev/proflix').replace(/\/$/, ''),
    vercineUrl: String(env.VERCINE_URL || 'https://www.vercinecalidad.one').replace(/\/$/, ''),
    // Índice nombre + año → página del sitio, en Pages (scripts/vercine-index.mjs)
    vercineIndexUrl: String(env.VERCINE_INDEX_URL || 'https://tvchile.pages.dev/vercine').replace(/\/$/, ''),
    // AnimeAV1 (animeav1.js, 02-12): anime en latino y japonés subtitulado. "0" la apaga
    animeav1Enabled: on('animeav1', 'ANIMEAV1_ENABLED'),
    // Índice IMDb → AnimeAV1 en Pages (scripts/anime-index.mjs)
    animeIndexUrl: String(env.ANIME_INDEX_URL || 'https://tvchile.pages.dev/anime').replace(/\/$/, ''),
    // LatAnime (latanime.js, 06-12): anime latino. El Worker resuelve y verifica Byse; el resto lo saca la app.
    // Se apaga con «latanime» en FUENTES_APAGADAS.
    latanimeEnabled: on('latanime', 'LATANIME_ENABLED'),
    // Índice IMDb → LatAnime en Pages (scripts/latanime-index.mjs)
    recUrl: String(env.REC_URL || 'https://tvchile.pages.dev/rec').replace(/\/$/, ''), // índice de gustos y significado (30-12, gustos.js / semantico.js)
    latanimeIndexUrl: String(env.LATANIME_INDEX_URL || 'https://tvchile.pages.dev/latanime').replace(/\/$/, ''),
    // AnimeNeon (animeneon.js, 06-12): anime latino y japonés subtitulado, Filemoon por código (índice en Pages,
    // scripts/animeneon-index.mjs). Se apaga con «animeneon» en FUENTES_APAGADAS
    animeneonEnabled: on('animeneon', 'ANIMENEON_ENABLED'),
    // Desde el 26-12 también aporta catálogo (pedido del usuario: «que las fuentes den todo de sí… todo su catálogo»; el
    // 06-12 había pedido solo video). ANIMENEON_CATALOG = "0" lo apaga
    animeneonCatalog: env.ANIMENEON_CATALOG !== '0',
    animeneonIndexUrl: String(env.ANIMENEON_INDEX_URL || 'https://tvchile.pages.dev/animeneon').replace(/\/$/, ''),
    // Fuentes de anime por índice (animesitios.js, 06-12): JKAnime y MonosChinos, Filemoon/Savefiles por código (índice
    // en Pages, scripts/anime-sitios-index.mjs). Cada una se apaga con su nombre en FUENTES_APAGADAS. Aportan catálogo
    // (ANIME_SITES_CATALOG = "0" las deja solo como video)
    animeSites: { jkanime: on('jkanime', 'JKANIME_ENABLED'), monoschinos: on('monoschinos', 'MONOSCHINOS_ENABLED'), retrotve: on('retrotve'), doramasflix: on('doramasflix') },
    animeSitesCatalog: env.ANIME_SITES_CATALOG !== '0',
    animeSitesIndexBase: String(env.ANIME_SITES_INDEX_URL || 'https://tvchile.pages.dev').replace(/\/$/, ''),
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
    skipmeEnabled: on('skipme', 'SKIPME_ENABLED'),
    skipmeUrl: String(env.SKIPME_URL || 'https://database.skipme.deno.net/v3').replace(/\/$/, ''),
    lamovieUrl: env.LAMOVIE_URL || 'https://lamovie.org',
    // CineCalidad (cinecalidad.js, 02-12): solo su Filemoon (latino + inglés 1080p), lo saca la app. "0" la apaga
    cinecalidadEnabled: on('cinecalidad', 'CINECALIDAD_ENABLED'),
    cinecalidadUrl: String(env.CINECALIDAD_URL || 'https://www.cinecalidad.my').replace(/\/$/, ''),
    // AllCalidad (allcalidad.js, 12-12): sitio latino (tema gomovies) que RESPONDE a servidores; el Worker busca y saca
    // el código de Vimeos por su API JSON, la app lo reproduce (como «LaMovie en línea»). Latino Full HD, películas,
    // series y animes. Se apaga con «allcalidad» en FUENTES_APAGADAS
    allcalidadEnabled: on('allcalidad', 'ALLCALIDAD_ENABLED'),
    allcalidadUrl: String(env.ALLCALIDAD_URL || 'https://allcalidad.re').replace(/\/$/, ''),
    // Aporta catálogo nuevo (cron): emparejar por nombre+año e IMDb. ALLCALIDAD_CATALOG = "0" la deja solo como video
    allcalidadCatalog: env.ALLCALIDAD_CATALOG !== '0',
    // CineCalidad.am (cinecalidadam.js, 15-12, pedido del usuario): otro sitio CineCalidad que RESPONDE al Worker; su
    // video está en Vimeos (lo abre la app, como AllCalidad). Se apaga con «cinecalidadam» en FUENTES_APAGADAS
    cinecalidadAmEnabled: on('cinecalidadam'),
    cinecalidadAmUrl: String(env.CINECALIDADAM_URL || 'https://www.cinecalidad.am').replace(/\/$/, ''),
    // PlayLatinSRC (playlatinsrc.js, 15-12, pedido del usuario): API de embeds por IMDb (Dropload/SuperVideo). El
    // Worker saca el enlace; solo las apps (pueden poner el User-Agent y el Referer). «playlatinsrc» en FUENTES_APAGADAS
    playlatinsrcEnabled: on('playlatinsrc'),
    playlatinsrcUrl: String(env.PLAYLATINSRC_URL || 'https://playlatinsrc.co').replace(/\/$/, ''),
    // embed69 (embed69.js, 15-12, pedido del usuario): embeds por IMDb (StreamWish/Vidhide/Voe), los abre la app.
    // «embed69» en FUENTES_APAGADAS la apaga
    embed69Enabled: on('embed69'),
    embed69Url: String(env.EMBED69_URL || 'https://embed69.org').replace(/\/$/, ''),
    gnulaUrl: String(env.GNULA_URL || 'https://ww3.gnulahd.nu').replace(/\/$/, ''),
    // Peerflix (peerflix.js): torrents, solo latino y solo en la app de Android (la reproduce el teléfono). "0" la apaga.
    peerflixEnabled: on('peerflix', 'PEERFLIX_ENABLED'),
    peerflixUrl: String(env.PEERFLIX_URL || 'https://peerflix.mov').replace(/\/$/, ''),
  };
  memo.set(env, cfg);
  return cfg;
}
