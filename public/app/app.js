import { MkvPlayer, canUseMkvPlayer, warmupPlayer, unlockAudio, measuredKbps } from './mkv-player.js';
import { PlayerUI, detectMode } from './player-ui.js';
import { API_BASE, API_KEY } from './config.js';
// StreamBox: app de demo que consume la API /v1
const $ = (sel, el = document) => el.querySelector(sel);

// ---------- API ----------
const store = {
  get(k) { try { return localStorage.getItem(k); } catch { return null; } },
  set(k, v) { try { localStorage.setItem(k, v); } catch { /* sin almacenamiento */ } },
};
const urlKey = new URLSearchParams(location.search).get('key');
if (urlKey) store.set('apiKey', urlKey);
const KEY = API_KEY || urlKey || store.get('apiKey') || '';

// La clave va en la URL y no en una cabecera: así, desde otra web (tvgo.pages.dev), el navegador no
// hace una consulta previa (CORS) por cada búsqueda, que sería una petición extra a la API.
async function api(path) {
  const sep = path.includes('?') ? '&' : '?';
  const res = await fetch(`${API_BASE}/v1${path}${KEY ? `${sep}key=${encodeURIComponent(KEY)}` : ''}`);
  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new Error(body.error?.message || `Error ${res.status}`);
  }
  return res.json();
}

const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const debounce = (fn, ms) => { let t; return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); }; };

function toast(msg) {
  const el = $('#toast');
  el.textContent = msg;
  el.hidden = false;
  clearTimeout(toast.t);
  toast.t = setTimeout(() => (el.hidden = true), 2200);
}

// ---------- Estado ----------
let homeRows = [];
let view = 'home';
const detailsCache = new Map();
const getDetails = (item) => {
  const k = `${item.type}:${item.id}`;
  if (!detailsCache.has(k)) {
    const p = api(`/${item.type === 'series' ? 'series' : 'movies'}/${item.id}`);
    p.catch(() => detailsCache.delete(k));
    detailsCache.set(k, p);
  }
  return detailsCache.get(k);
};

// ---------- Tarjetas y filas ----------
function card(item) {
  const b = document.createElement('button');
  b.className = 'card';
  b.setAttribute('aria-label', `${item.title}${item.year ? ` (${item.year})` : ''}`);
  b.innerHTML = `<span class="fallback">${esc(item.title)}</span>${item.poster ? `<img loading="lazy" decoding="async" alt="" src="${esc(item.poster)}">` : ''}<span class="card-title">${esc(item.title)}</span>`;
  const img = b.querySelector('img');
  if (img) {
    img.onload = () => img.classList.add('loaded');
    img.onerror = () => img.remove();
  }
  b.onclick = () => openDetails(item);
  // Precarga la ficha al pasar el ratón: al hacer clic ya está lista
  b.addEventListener('pointerenter', () => getDetails(item).catch(() => {}), { once: true });
  return b;
}

function rowEl(row) {
  const sec = document.createElement('section');
  sec.className = 'row';
  sec.innerHTML = `
    <div class="row-head"><h2>${esc(row.title)}</h2><button type="button">Ver todo ›</button></div>
    <div class="row-wrap">
      <button class="arrow left" aria-label="Anterior">‹</button>
      <div class="track"></div>
      <button class="arrow right" aria-label="Siguiente">›</button>
    </div>`;
  const track = $('.track', sec);
  row.items.forEach((it) => track.append(card(it)));
  const scroll = (dir) => track.scrollBy({ left: dir * track.clientWidth * 0.85 });
  $('.arrow.left', sec).onclick = () => scroll(-1);
  $('.arrow.right', sec).onclick = () => scroll(1);
  $('.row-head button', sec).onclick = () => openCatalog(row);
  return sec;
}

function skeletonRows() {
  $('#rows').innerHTML = Array.from({ length: 3 }, () => `
    <section class="row"><div class="row-head"><h2 class="skeleton" style="width:180px;height:20px;border-radius:4px"></h2></div>
    <div class="track">${'<div class="card skeleton"></div>'.repeat(9)}</div></section>`).join('');
}

// ---------- Portada ----------
async function renderHero(rows) {
  const hero = $('#hero');
  const pool = rows.flatMap((r) => r.items.slice(0, 8));
  if (!pool.length) { hero.hidden = true; return; }
  const item = pool[Math.floor(Math.random() * Math.min(pool.length, 16))];
  try {
    const d = await getDetails(item);
    hero.style.backgroundImage = d.backdrop ? `url("${d.backdrop}")` : '';
    hero.innerHTML = `
      <div class="hero-content">
        ${d.logo ? `<img class="hero-logo" src="${esc(d.logo)}" alt="${esc(d.title)}">` : `<h1>${esc(d.title)}</h1>`}
        <div class="hero-tags">${[d.year, d.rating && `★ ${d.rating}`, (d.genres || []).slice(0, 3).join(' · ')].filter(Boolean).map((t) => `<span>${esc(t)}</span>`).join('')}</div>
        <p>${esc(d.overview || '')}</p>
        <div class="hero-actions">
          <button class="btn primary" id="heroPlay">▶ Reproducir</button>
          <button class="btn ghost" id="heroInfo">ⓘ Más información</button>
        </div>
      </div>`;
    hero.hidden = false;
    const logo = $('.hero-logo', hero);
    if (logo) logo.onerror = () => logo.replaceWith(Object.assign(document.createElement('h1'), { textContent: d.title }));
    $('#heroInfo').onclick = () => openDetails(item);
    $('#heroPlay').onclick = () => openDetails(item, { autoplay: true });
  } catch {
    hero.hidden = true;
  }
}

// ---------- Vistas ----------
function showRowsView() {
  $('#gridView').hidden = true;
  $('#statusMsg').hidden = true;
  $('#rows').hidden = false;
  const rows = view === 'home' ? homeRows : homeRows.filter((r) => r.type === view);
  document.body.classList.toggle('home-empty', !rows.length);
  $('#rows').replaceChildren(...rows.map(rowEl));
  renderHero(rows);
  window.scrollTo({ top: 0 });
}

function setView(v) {
  view = v;
  document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.dataset.view === v));
  closeSearch();
  showRowsView();
}

function showGrid(title, items, { append = false } = {}) {
  $('#hero').hidden = true;
  $('#rows').hidden = true;
  $('#statusMsg').hidden = true;
  $('#gridView').hidden = false;
  $('#gridTitle').textContent = title;
  if (!append) $('#grid').replaceChildren();
  items.forEach((it) => $('#grid').append(card(it)));
}

async function openCatalog(row) {
  let page = 1;
  showGrid(row.title, []);
  const more = $('#gridMore');
  const load = async () => {
    more.disabled = true;
    try {
      const data = await api(`/catalogs/${encodeURIComponent(row.id)}?page=${page}`);
      showGrid(row.title, data.items, { append: page > 1 });
      more.hidden = !data.hasMore;
      page++;
    } catch (e) {
      toast(e.message);
    }
    more.disabled = false;
  };
  more.onclick = load;
  await load();
  window.scrollTo({ top: 0 });
}

// ---------- Búsqueda ----------
const searchBox = $('#search');
const searchInput = $('#searchInput');
function closeSearch() {
  searchInput.value = '';
  searchBox.classList.remove('open');
}
$('#searchToggle').onclick = () => {
  searchBox.classList.add('open');
  searchInput.focus();
};
searchInput.addEventListener('blur', () => { if (!searchInput.value) searchBox.classList.remove('open'); });
searchInput.addEventListener('keydown', (e) => { if (e.key === 'Escape') { closeSearch(); showRowsView(); } });
searchInput.addEventListener('input', debounce(async () => {
  const q = searchInput.value.trim();
  if (!q) return showRowsView();
  const type = view === 'home' ? '' : `&type=${view}`;
  try {
    const { results, corrected } = await api(`/search?q=${encodeURIComponent(q)}&limit=60${type}`);
    if (searchInput.value.trim() !== q) return;
    $('#gridMore').hidden = true;
    // Si la API corrigió un error de escritura, se dice qué se buscó en realidad
    const title = corrected ? `Mostrando resultados para "${corrected}"` : `Resultados para "${q}"`;
    if (results.length) showGrid(title, results);
    else {
      showGrid(title, []);
      $('#grid').innerHTML = `<p style="color:var(--muted)">No encontramos nada con ese nombre.</p>`;
    }
  } catch (e) {
    toast(e.message);
  }
}, 160));

// ---------- Ficha ----------
const modal = $('#modal');
let current = null; // { item, details, episode, streams }

function openModal() {
  modal.hidden = false;
  document.body.classList.add('locked');
  history.pushState({ layer: 'modal' }, '');
}
function closeModal(fromHistory = false) {
  if (modal.hidden) return;
  modal.hidden = true;
  document.body.classList.remove('locked');
  current = null;
  cancelPreload(); // ya no se va a reproducir: se libera lo precargado
  if (!fromHistory && history.state?.layer === 'modal') history.back();
}
modal.addEventListener('click', (e) => { if (e.target.closest('[data-close]')) closeModal(); });

function metaLine(d) {
  const parts = [];
  if (d.rating) parts.push(`<span class="rating">★ ${esc(d.rating)}</span>`);
  if (d.year) parts.push(`<span>${esc(d.year)}</span>`);
  if (d.runtime) parts.push(`<span>${esc(d.runtime)}</span>`);
  if (d.type === 'series' && d.seasons?.length) parts.push(`<span>${d.seasons.length} temporada${d.seasons.length > 1 ? 's' : ''}</span>`);
  parts.push(`<span class="pill">${d.type === 'series' ? 'Serie' : 'Película'}</span>`);
  return parts.join('');
}

async function openDetails(item, { autoplay = false } = {}) {
  current = { item, details: null, target: null };
  const token = current;
  openModal();
  $('#mHero').style.backgroundImage = '';
  $('#mTitle').textContent = item.title;
  $('#mLogo').hidden = true;
  $('#mMeta').innerHTML = '';
  $('#mOverview').textContent = '';
  $('#mSide').innerHTML = '';
  $('#mSeries').hidden = true;
  $('#mPlay').disabled = true;
  $('#mHint').textContent = '';
  $('.modal-card').scrollIntoView({ block: 'start' });

  let d;
  try {
    d = await getDetails(item);
  } catch (e) {
    $('#mOverview').textContent = 'No se pudo cargar la ficha.';
    return;
  }
  if (current !== token) return;
  current.details = d;

  $('#mHero').style.backgroundImage = d.backdrop ? `url("${d.backdrop}")` : (d.poster ? `url("${d.poster}")` : '');
  $('#mTitle').textContent = d.title;
  if (d.logo) {
    const logo = $('#mLogo');
    logo.onerror = () => (logo.hidden = true);
    logo.src = d.logo;
    logo.alt = d.title;
    logo.hidden = false;
  }
  $('#mMeta').innerHTML = metaLine(d);
  $('#mOverview').textContent = d.overview || '';
  $('#mSide').innerHTML = [
    d.cast?.length && `<div><b>Reparto:</b> ${esc(d.cast.slice(0, 5).join(', '))}</div>`,
    d.genres?.length && `<div><b>Géneros:</b> ${esc(d.genres.join(', '))}</div>`,
    d.directors?.length && `<div><b>Dirección:</b> ${esc(d.directors.join(', '))}</div>`,
    d.trailer && `<div><a href="${esc(d.trailer)}" target="_blank" rel="noopener" style="color:var(--accent-2)">Ver tráiler ↗</a></div>`,
  ].filter(Boolean).join('');

  if (d.type === 'series' && d.seasons?.length) {
    $('#mSeries').hidden = false;
    const sel = $('#mSeason');
    sel.innerHTML = d.seasons.map((s) => `<option value="${s.number}">Temporada ${s.number}</option>`).join('');
    sel.onchange = () => renderEpisodes(Number(sel.value));
    renderEpisodes(d.seasons[0].number);
    setPlayTarget(episodeTarget(d, d.seasons[0].episodes[0]));
  } else {
    setPlayTarget({ path: `/movies/${d.id}`, label: d.title });
  }
  if (autoplay) play(current.target);
}

const episodeTarget = (d, ep) => ({
  path: `/series/${d.id}`,
  episode: ep,
  label: `${d.title} · T${ep.season}:E${ep.episode} ${ep.title}`,
});

// El botón Reproducir apunta a un título/episodio; la API elige servidor y calidad
function setPlayTarget(target) {
  current.target = target;
  const btn = $('#mPlay');
  btn.disabled = false;
  btn.onclick = () => play(target);
  $('#mHint').textContent = target.episode ? `T${target.episode.season}:E${target.episode.episode} · ${target.episode.title}` : '';
  // Mientras se lee la ficha: la API deja el enlace listo y se precargan los primeros segundos,
  // así al tocar Reproducir arranca al instante
  warmupPlayer();
  schedulePreload(target);
}

// ---------- Precarga (play instantáneo) ----------
let preload = null; // { key, at, r (respuesta de prepare), p (motor con los primeros segundos) }
let preloadTimer = 0;
// prepare gasta 1 reproducción de la cuenta: solo si el usuario se queda en la ficha o el episodio,
// no al pasar de largo (antes, recorrer fichas agotaba el límite de Nuve+)
const PRELOAD_DELAY_MS = 2500;

function schedulePreload(target) {
  clearTimeout(preloadTimer);
  preloadTimer = setTimeout(() => preloadTarget(target), PRELOAD_DELAY_MS);
}

async function preloadTarget(target) {
  const key = playPath(target);
  if (preload?.key === key) return;
  cancelPreload();
  const entry = (preload = { key, at: Date.now() });
  try {
    const r = await api(`${preparePath(target)}?${deviceParams(0)}`);
    if (preload !== entry || !player.hidden) return;
    entry.r = r;
    // Precarga de ~6 s (pocos MB). No con ahorro de datos.
    const mkv = !r.contentType || /matroska|x-mkv/i.test(r.contentType);
    if (!mkv || !canUseMkvPlayer() || navigator.connection?.saveData) return;
    const p = await MkvPlayer.open(video, r.url, { proxyUrl: r.proxyUrl ? new URL(r.proxyUrl, API_BASE || location.origin).href : null, preload: true });
    if (preload !== entry || !player.hidden) return p.destroy();
    entry.p = p;
  } catch {
    if (preload === entry) preload = null;
  }
}

function cancelPreload() {
  clearTimeout(preloadTimer);
  if (preload?.p) {
    preload.p.destroy();
    if (player.hidden) video.removeAttribute('src');
  }
  preload = null;
}

// Toma la precarga si es de este título y sigue vigente
function takePreload(target) {
  const pre = preload;
  preload = null;
  const fresh = pre?.r && pre.key === playPath(target) && Date.now() - pre.at < (pre.r.validForSec || 120) * 1000;
  if (fresh) return pre;
  if (pre?.p) pre.p.destroy();
  return null;
}

const preparePath = (t) => (t.episode ? `${t.path}/prepare/${t.episode.season}/${t.episode.episode}` : `${t.path}/prepare`);
const playPath = (t) => (t.episode ? `${t.path}/play/${t.episode.season}/${t.episode.episode}` : `${t.path}/play`);

function renderEpisodes(seasonNumber) {
  const d = current.details;
  const season = d.seasons.find((s) => s.number === seasonNumber);
  const list = $('#mEpisodes');
  list.innerHTML = '';
  for (const ep of season.episodes) {
    const li = document.createElement('li');
    li.innerHTML = `
      <button class="episode">
        <span class="num">${ep.episode}</span>
        <span class="thumb-wrap">
          ${ep.thumbnail ? `<img class="thumb" loading="lazy" alt="" src="${esc(ep.thumbnail)}" onerror="this.style.visibility='hidden'">` : '<span class="thumb"></span>'}
          <span class="thumb-play" aria-hidden="true">▶</span>
        </span>
        <span><div class="ep-title">${esc(ep.title)}</div><div class="ep-overview">${esc(ep.overview || '')}</div></span>
      </button>`;
    const btn = $('button', li);
    btn.setAttribute('aria-label', `Reproducir episodio ${ep.episode}: ${ep.title}`);
    btn.onclick = () => {
      document.querySelectorAll('.episode.active').forEach((e) => e.classList.remove('active'));
      btn.classList.add('active');
      setPlayTarget(episodeTarget(d, ep));
      play(current.target);
    };
    list.append(li);
  }
}

// ---------- Reproductor ----------
// Controles según el dispositivo (PC, celular o TV); el motor de MKV es el mismo para todos
const ui = new PlayerUI($('#player'), {
  mode: detectMode(),
  onClose: () => closePlayer(),
  onVideoError: (msg) => fallback(msg),
});
const player = ui.root;
ui.onUnmute = () => {
  unlockAudio();
  mkvPlayer?.resync();
};
const video = ui.video;
document.documentElement.dataset.ui = ui.mode;
let directUrl = '';
let session = null; // { target, attempt }
let mkvPlayer = null; // motor de MKV activo
// Calidad máxima: 4K solo si la pantalla lo aprovecha Y el navegador confirma que decodifica 4K
// con fluidez (se comprueba por códec: un equipo puede con H265 en 1080p y no en 4K).
// En celulares y pantallas normales, 1080p (menos datos y batería).
const BIG_SCREEN = Math.max(screen.width, screen.height) * (window.devicePixelRatio || 1) >= 3000;
const MAXQ = BIG_SCREEN ? 2160 : 1080;
let UHD = ''; // códecs que este dispositivo reproduce fluidos en 4K (los envía a la API)
if (BIG_SCREEN && navigator.mediaCapabilities) {
  const tests = { h265: 'video/mp4; codecs="hvc1.2.4.L153.B0"', av1: 'video/mp4; codecs="av01.0.12M.10"', h264: 'video/mp4; codecs="avc1.640033"' };
  Promise.all(
    Object.entries(tests).map(async ([name, contentType]) => {
      const info = await navigator.mediaCapabilities
        .decodingInfo({ type: 'media-source', video: { contentType, width: 3840, height: 2160, bitrate: 20000000, framerate: 24 } })
        .catch(() => null);
      return info?.supported && info.smooth ? name : null;
    }),
  ).then((ok) => (UHD = ok.filter(Boolean).join(',')));
}

// Códecs que este dispositivo puede reproducir: la API elige un enlace compatible
const CODECS = (() => {
  const v = document.createElement('video');
  const MS = window.ManagedMediaSource || window.MediaSource;
  const can = (types) => types.some((t) => v.canPlayType(t) !== '' || MS?.isTypeSupported?.(t));
  return [
    can(['video/mp4; codecs="avc1.640028"']) && 'h264',
    can(['video/mp4; codecs="hvc1.1.6.L120.90"', 'video/mp4; codecs="hev1.1.6.L120.90"']) && 'h265',
    can(['video/mp4; codecs="av01.0.08M.08"', 'video/webm; codecs="av01.0.08M.08"']) && 'av1',
  ].filter(Boolean).join(',');
})();

function play(target) {
  unlockAudio(); // debe ocurrir dentro del toque/clic del usuario (requisito de celulares y TVs)
  if (player.hidden) {
    document.body.classList.add('locked');
    history.pushState({ layer: 'player' }, '');
  }
  ui.open(target.label);
  const pre = takePreload(target);
  const s = (session = { target, attempt: pre?.r.attempt || 0 });
  if (!pre) return loadAttempt(s);
  // Ya preparado al abrir la ficha: no hace falta volver a pedir a la API
  s.remaining = pre.r.remaining;
  directUrl = pre.r.url;
  if (pre.p) usePlayer(s, pre.p);
  else startPlayback(s, pre.r);
}

// Parámetros del dispositivo para prepare/play: con ellos la API elige el enlace
function deviceParams(attempt) {
  const kbps = measuredKbps();
  return `codecs=${CODECS}&maxq=${MAXQ}${UHD ? `&uhd=${UHD}` : ''}${kbps ? `&kbps=${kbps}` : ''}&attempt=${attempt}`;
}

async function loadAttempt(s) {
  stopPlayer();
  try {
    const r = await api(`${playPath(s.target)}?${deviceParams(s.attempt)}`);
    if (session !== s) return;
    s.remaining = r.remaining;
    directUrl = r.url;
    startPlayback(s, r);
  } catch (e) {
    if (session === s) ui.showError(s.attempt ? 'Ninguna fuente se pudo reproducir en este dispositivo.' : e.message, directUrl);
  }
}

// MKV (lo habitual en las fuentes): lo reproduce el motor, que reempaqueta el video para el navegador
// y decodifica el audio que el navegador no soporta (EAC3…). Si no es MKV o el motor no aplica,
// se usa el <video> directamente.
async function startPlayback(s, r) {
  const mkv = !r.contentType || /matroska|x-mkv/i.test(r.contentType);
  if (mkv && canUseMkvPlayer()) {
    try {
      const p = await MkvPlayer.open(video, r.url, { proxyUrl: r.proxyUrl ? new URL(r.proxyUrl, API_BASE || location.origin).href : null });
      if (session !== s) return p.destroy();
      return usePlayer(s, p);
    } catch (err) {
      console.warn('[reproductor]', err);
      if (session !== s) return;
      // El dispositivo no soporta este video: se pasa a la siguiente alternativa
      if (/no reproduce|no soportado/.test(err.message)) return fallback(err.message);
    }
  }
  ui.attach(null);
  video.src = r.url;
  video.play().catch(() => {});
}

// Conecta un motor (recién abierto o precargado al abrir la ficha) y arranca
async function usePlayer(s, p) {
  mkvPlayer = p;
  p.onStatus = (msg) => { if (session === s) ui.setStatus(msg); };
  p.onError = (err) => { if (session === s) fallback(err.message); };
  p.onRebuffer = () => onRebuffer(s);
  ui.attach(p);
  // Cambio de enlace a mitad de la película: se sigue en el mismo punto
  if (s.resumeAt > 1) video.currentTime = s.resumeAt;
  s.resumeAt = 0;
  await p.ready(); // ~2 s listos de video y audio (con precarga ya están: arranque inmediato)
  if (session === s) video.play().catch(() => {});
}

function stopPlayer() {
  mkvPlayer?.destroy();
  mkvPlayer = null;
  ui.attach(null);
  video.removeAttribute('src');
}

// Si el enlace elegido no se puede reproducir aquí, se pasa al siguiente sin preguntar
// Si la red no alcanza (3 recargas en un minuto) y hay otra opción, se pasa a la siguiente
// (normalmente de menor calidad) en el mismo punto, como hacen Netflix o YouTube.
function onRebuffer(s) {
  if (session !== s || s.switching || !(s.remaining > 0)) return;
  const now = Date.now();
  s.rebuffers = (s.rebuffers || []).filter((t) => now - t < 60000);
  s.rebuffers.push(now);
  if (s.rebuffers.length < 3) return;
  s.switching = true;
  s.rebuffers = [];
  toast('Conexión lenta: ajustando la calidad');
  s.resumeAt = video.currentTime;
  s.attempt++;
  loadAttempt(s).finally(() => (s.switching = false));
}

function fallback(reason) {
  const s = session;
  if (!s || player.hidden) return;
  if (s.remaining > 0) {
    s.attempt++;
    s.resumeAt = video.currentTime; // si falla a mitad de la película, se sigue en el mismo punto
    ui.setStatus('Cambiando de servidor…');
    loadAttempt(s);
  } else {
    stopPlayer();
    ui.showError(reason, directUrl);
  }
}

function closePlayer(fromHistory = false) {
  if (player.hidden) return;
  session = null;
  mkvPlayer?.destroy();
  mkvPlayer = null;
  ui.close();
  directUrl = '';
  if (modal.hidden) document.body.classList.remove('locked');
  if (!fromHistory && history.state?.layer === 'player') history.back();
}

// ---------- Navegación ----------
window.addEventListener('popstate', () => {
  if (!player.hidden) return closePlayer(true);
  if (!modal.hidden) return closeModal(true);
});
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape') return;
  if (!player.hidden) {
    if (ui.mode !== 'tv') closePlayer(); // en TV la tecla Atrás la maneja el reproductor
    return;
  }
  else if (!modal.hidden) closeModal();
});
document.querySelectorAll('[data-view]').forEach((el) =>
  el.addEventListener('click', (e) => { e.preventDefault(); setView(el.dataset.view); }),
);
const nav = $('#nav');
window.addEventListener('scroll', () => nav.classList.toggle('solid', window.scrollY > 40), { passive: true });

// ---------- Inicio ----------
// La web y las respuestas de la API quedan guardadas en el navegador (sw.js): las próximas veces abre al instante
if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});

(async () => {
  skeletonRows();
  try {
    ({ rows: homeRows } = await api('/home?limit=24'));
    showRowsView();
  } catch (e) {
    $('#rows').innerHTML = '';
    const msg = $('#statusMsg');
    msg.hidden = false;
    msg.textContent = `No se pudo conectar con la API: ${e.message}`;
  }
  // Precarga del reproductor mientras el usuario elige qué ver, así el primer play es casi inmediato.
  // No se hace con ahorro de datos activado. Solo descarga de CDNs: no gasta límites de la API.
  if (!navigator.connection?.saveData) {
    const idle = window.requestIdleCallback || ((fn) => setTimeout(fn, 1500));
    idle(() => warmupPlayer(), { timeout: 4000 });
  }
})();
