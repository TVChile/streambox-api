import { MkvPlayer, canUseMkvPlayer, warmupPlayer, unlockAudio, measuredKbps, audioScore } from './mkv-player.js';
import { PlayerUI, detectMode } from './player-ui.js';
import { API_BASE, API_KEY } from './config.js';
import { initTv } from './tv.js';
import { chooseDevice } from './device.js';
// App web (marca blanca: sin nombre ni logo) que consume la API /v1
const $ = (sel, el = document) => el.querySelector(sel);

// ---------- API ----------
const store = {
  get(k) { try { return localStorage.getItem(k); } catch { return null; } },
  set(k, v) { try { localStorage.setItem(k, v); } catch { /* sin almacenamiento */ } },
};
const urlKey = new URLSearchParams(location.search).get('key');
if (urlKey) store.set('apiKey', urlKey);
const KEY = API_KEY || urlKey || store.get('apiKey') || '';

// Primera vez: se pregunta el dispositivo (TV, celular o computador) antes de armar la pantalla (device.js)
if (!new URLSearchParams(location.search).get('ui') && !['tv', 'mobile', 'pc'].includes(store.get('ui'))) {
  await chooseDevice(detectMode());
}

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

// Respuesta en partes (una línea JSON por parte): cada parte se muestra apenas llega
async function apiLines(path, onPart) {
  const sep = path.includes('?') ? '&' : '?';
  const res = await fetch(`${API_BASE}/v1${path}${KEY ? `${sep}key=${encodeURIComponent(KEY)}` : ''}`);
  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new Error(body.error?.message || `Error ${res.status}`);
  }
  if (!res.body?.getReader) return (await res.text()).split('\n').filter(Boolean).forEach((l) => onPart(JSON.parse(l)));
  const reader = res.body.getReader();
  const dec = new TextDecoder();
  let buf = '';
  for (;;) {
    const { done, value } = await reader.read();
    if (value) buf += dec.decode(value, { stream: true });
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const l = buf.slice(0, i);
      buf = buf.slice(i + 1);
      if (l) onPart(JSON.parse(l));
    }
    if (done) break;
  }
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
// lazyImg: la portada se pone después (TV: tv.js la pone cuando la tarjeta se acerca a la pantalla)
function card(item, { lazyImg = false } = {}) {
  const b = document.createElement('button');
  b.className = 'card';
  b.dataset.key = `${item.type}:${item.id}`;
  b.setAttribute('aria-label', `${item.title}${item.year ? ` (${item.year})` : ''}`);
  b.innerHTML = `<span class="fallback">${esc(item.title)}</span>${item.poster ? `<img loading="lazy" decoding="async" alt="" ${lazyImg ? 'data-src' : 'src'}="${esc(item.poster)}">` : ''}<span class="card-title">${esc(item.title)}</span>`;
  const img = b.querySelector('img');
  if (img) {
    img.onload = () => img.classList.add('loaded');
    img.onerror = () => img.remove();
  }
  b.onclick = () => openDetails(item);
  b.addEventListener('focus', () => tv?.cardFocused(item));
  // Precarga la ficha al pasar el ratón: al hacer clic ya está lista
  b.addEventListener('pointerenter', () => getDetails(item).catch(() => {}), { once: true });
  return b;
}

const TV_FIRST_IMGS = 8;
function rowEl(row) {
  if (row.cw) return cwRowEl(row);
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
  // TV: solo las primeras portadas de cada fila; las demás, a medida que se avanza (dibujar 24 por fila trababa)
  row.items.forEach((it, i) => track.append(card(it, { lazyImg: Boolean(tv) && i >= TV_FIRST_IMGS })));
  // En la TV (sin flechas ni "Ver todo" a la vista) la fila termina con una tarjeta "Ver todo", como en Nuvio
  if (tv) {
    const all = document.createElement('button');
    all.className = 'card see-all';
    all.innerHTML = '<svg viewBox="0 0 24 24"><path d="M5 12h14M13 6l6 6-6 6"/></svg>Ver todo';
    all.onclick = () => openCatalog(row);
    track.append(all);
  }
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

// ---------- Continuar viendo ----------
// Lo que se dejó a medias, guardado en este dispositivo (localStorage): no gasta peticiones, lecturas ni
// escrituras de la API. Web: el avance se guarda mientras se ve; app de Android: lo manda el reproductor nativo
// al cerrarse (onNativeProgress). Una película terminada sale de la lista; un episodio terminado deja el siguiente.
const CW_STORE = 'continueWatching';
const CW_MAX = 20;
const CW_MIN_S = 60; // menos de 1 minuto visto no cuenta
const CW_DONE = 0.92; // desde el 92 % (créditos) se da por visto
const RESUME_BACK_S = 10; // se sigue 10 s antes de donde quedó, para retomar el hilo
let nativeTarget = null; // lo que se mandó a reproducir a la app de Android

function cwList() {
  try {
    const l = JSON.parse(store.get(CW_STORE) || '[]');
    return Array.isArray(l) ? l.filter((e) => e?.item?.id) : [];
  } catch {
    return [];
  }
}
const cwItem = (it) => ({ id: it.id, type: it.type === 'series' ? 'series' : 'movie', title: it.title, year: it.year, poster: it.poster });
const cwEp = (ep) => ep && { season: ep.season, episode: ep.episode, title: ep.title || '' };

function nextEpisode(d, ep) {
  const all = (d.seasons || []).filter((s) => s.number > 0).flatMap((s) => s.episodes || []);
  const i = all.findIndex((e) => e.season === ep.season && e.episode === ep.episode);
  return i >= 0 && all[i + 1] ? cwEp(all[i + 1]) : null;
}

function cwRecord(t, pos, dur) {
  if (!t?.item) return;
  dur = Number.isFinite(dur) && dur > 0 ? dur : 0;
  const key = `${t.item.type}:${t.item.id}`;
  const prev = cwList().find((e) => e.key === key);
  const sameEp = prev && !prev.upNext && prev.ep?.season === t.episode?.season && prev.ep?.episode === t.episode?.episode;
  if (!dur && sameEp) dur = prev.dur || 0;
  const list = cwList().filter((e) => e.key !== key);
  let entry = null;
  if (dur && pos >= dur * CW_DONE) {
    if (t.next) entry = { ep: t.next, pos: 0, dur: 0, upNext: true };
  } else if (pos >= CW_MIN_S || sameEp) {
    // Algo nuevo entra desde el minuto visto; lo que ya estaba se actualiza siempre (aunque se haya retrocedido)
    entry = { ep: cwEp(t.episode) || null, pos: Math.round(pos), dur: Math.round(dur) };
  } else return;
  if (entry) list.unshift({ key, item: t.item, ...entry, t: Date.now() });
  store.set(CW_STORE, JSON.stringify(list.slice(0, CW_MAX)));
}

// El reproductor de la app de Android avisa dónde quedó (segundos) al salir, con el título y episodio (info).
// Sin info (app 1.3.0) no se usa: esa versión mandaba el punto de la vez anterior. Desde la 1.6.0 la app pasa
// sola al episodio siguiente: entonces avisa de otro episodio de la misma serie (con su nombre en epTitle)
window.onNativeProgress = (pos, dur, info) => {
  const t0 = nativeTarget;
  if (!t0 || !info || info.path !== t0.path) return;
  const sameEp = (info.season ?? null) === (t0.episode?.season ?? null) && (info.episode ?? null) === (t0.episode?.episode ?? null);
  if (!sameEp && !(t0.episode && info.season != null)) return;
  nativeTarget = null;
  const ep = sameEp ? null : { season: info.season, episode: info.episode, title: info.epTitle || '' };
  const t = ep ? { ...cwTarget({ item: t0.item, ep }), next: null } : t0;
  const save = () => { cwRecord(t, pos, dur); refreshCw(); };
  // El que sigue (para dejarlo en "Continuar viendo" si lo terminó): la ficha suele estar en la caché
  if (ep) getDetails(t0.item).then((d) => (t.next = nextEpisode(d, ep))).catch(() => {}).finally(save);
  else save();
};

function cwRow() {
  const items = cwList().filter((e) => view === 'home' || e.item.type === view).map((e) => ({ ...e.item, cw: e }));
  return items.length ? { id: 'cw', title: 'Continuar viendo', items, cw: true } : null;
}

const fmtLeft = (sec) => {
  const m = Math.max(1, Math.round(sec / 60));
  return m >= 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m}m`;
};

function cwCard(item) {
  const e = item.cw;
  const b = document.createElement('button');
  b.className = 'card wide';
  const imgs = [/^tt\d+$/.test(item.id) && `https://images.metahub.space/background/small/${item.id}/img`, item.poster].filter(Boolean);
  const badge = e.upNext ? 'Siguiente episodio' : e.dur ? `${fmtLeft(e.dur - e.pos)} restantes` : '';
  const sub = e.ep ? `T${e.ep.season}:E${e.ep.episode}` : '';
  b.setAttribute('aria-label', `Continuar ${item.title}${sub ? ` ${sub}` : ''}`);
  b.innerHTML = `${imgs.length ? `<img decoding="async" alt="" src="${esc(imgs[0])}">` : ''}
    ${badge ? `<span class="cw-badge">${badge}</span>` : ''}
    <span class="cw-title">${esc(item.title)}${sub ? ` <small>${sub}</small>` : ''}</span>
    ${e.dur ? `<span class="cw-bar"><i style="width:${Math.min(100, (e.pos / e.dur) * 100).toFixed(1)}%"></i></span>` : ''}`;
  const img = b.querySelector('img');
  if (img) {
    let i = 0;
    img.onload = () => img.classList.add('loaded');
    img.onerror = () => (++i < imgs.length ? (img.src = imgs[i]) : img.remove());
  }
  b.onclick = () => resume(e);
  b.addEventListener('focus', () => {
    if (!tv) return;
    tv.cardFocused(item);
    // Si el control se queda en la tarjeta, la API deja lista la lista de enlaces (no gasta reproducciones):
    // al tocarla, el video carga antes. Igual que al quedarse en una ficha
    schedulePrepare(cwTarget(e));
  });
  b.addEventListener('blur', () => clearTimeout(prepareTimer));
  return b;
}

function cwRowEl(row) {
  const sec = document.createElement('section');
  sec.className = 'row cw';
  sec.innerHTML = '<div class="row-head"><h2>Continuar viendo</h2></div><div class="row-wrap"><div class="track"></div></div>';
  $('.track', sec).append(...row.items.map(cwCard));
  return sec;
}

// Sigue donde quedó (o empieza el episodio siguiente), sin pasar por la ficha
const cwTarget = ({ item, ep }) => (ep
  ? { path: `/series/${item.id}`, episode: ep, label: `${item.title} · T${ep.season}:E${ep.episode}${ep.title ? ` ${ep.title}` : ''}`, item }
  : { path: `/movies/${item.id}`, label: item.title, item });

function resume(e) {
  const { item, ep } = e;
  const t = cwTarget(e);
  // El episodio que sigue (para dejarlo en la lista al terminar): la ficha suele estar ya en la caché
  if (ep) getDetails(item).then((d) => (t.next = nextEpisode(d, ep))).catch(() => {});
  play(t, e.upNext ? 0 : Math.max(0, e.pos - RESUME_BACK_S));
}

// Al volver del reproductor: la fila se actualiza (lo recién visto queda primero)
function refreshCw() {
  if ($('#rows').hidden) return;
  const old = $('#rows .row.cw');
  const row = cwRow();
  const el = row && cwRowEl(row);
  const hadFocus = old?.contains(document.activeElement);
  if (old && el) old.replaceWith(el);
  else if (old) old.remove();
  else if (el) $('#rows').prepend(el);
  document.body.classList.toggle('home-empty', !$('#rows .row'));
  if (tv && el && (hadFocus || (modal.hidden && !$('#rows').contains(document.activeElement)))) tv.focus($('.card', el));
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
  const cw = cwRow();
  const rows = [...(cw ? [cw] : []), ...(view === 'home' ? homeRows : homeRows.filter((r) => r.type === view))];
  document.body.classList.toggle('home-empty', !rows.length);
  $('#rows').replaceChildren(...rows.map(rowEl));
  window.scrollTo({ top: 0 });
  if (tv) tv.home(rows);
  else renderHero(rows);
}

function setView(v) {
  view = v;
  document.querySelectorAll('.tab, .sb-item[data-view]').forEach((t) => t.classList.toggle('active', t.dataset.view === v));
  $('#sidebar .sb-item[data-act="search"]').classList.remove('active');
  closeSearch();
  showRowsView();
}

// reuse: la lista nueva reutiliza las tarjetas que ya están (búsqueda en 2 partes): no se recargan las
// portadas ni salta la pantalla, solo se suman o reordenan los títulos
function showGrid(title, items, { append = false, reuse = false } = {}) {
  tv?.leaveHome();
  $('#hero').hidden = true;
  $('#rows').hidden = true;
  $('#statusMsg').hidden = true;
  $('#gridView').hidden = false;
  $('#gridTitle').textContent = title;
  const grid = $('#grid');
  if (reuse) {
    const old = new Map([...grid.querySelectorAll('.card')].map((el) => [el.dataset.key, el]));
    return grid.replaceChildren(...items.map((it) => old.get(`${it.type}:${it.id}`) || card(it)));
  }
  if (!append) grid.replaceChildren();
  items.forEach((it) => grid.append(card(it)));
}

async function openCatalog(row) {
  let page = 1;
  showGrid(row.title, []);
  const more = $('#gridMore');
  const load = async () => {
    more.disabled = true;
    try {
      const data = await api(`/catalogs/${encodeURIComponent(row.id)}?page=${page}${disabledParam()}`);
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
  if (tv) tv.focusFirst();
}

// ---------- Búsqueda ----------
const searchBox = $('#search');
const searchInput = $('#searchInput');
function closeSearch() {
  searchInput.value = '';
  searchBox.classList.remove('open');
  if (tv && document.activeElement === searchInput) searchInput.blur();
}
$('#searchToggle').onclick = () => {
  searchBox.classList.add('open');
  searchInput.focus();
};
// Menú (barra lateral en la TV, barra inferior en el celular): "Buscar" abre el buscador en una pantalla propia
$('#sidebar .sb-item[data-act="search"]').onclick = () => {
  document.querySelectorAll('.tab, .sb-item').forEach((t) => t.classList.toggle('active', t.dataset.act === 'search'));
  if (searchInput.value.trim()) return searchInput.focus();
  showGrid('Buscar', []);
  $('#grid').innerHTML = '<p class="grid-note" style="color:var(--muted)">Escribe el nombre de una película o serie.</p>';
  $('#gridMore').hidden = true;
  searchBox.classList.add('open');
  searchInput.focus();
};
$('#sidebar .sb-item[data-act="sources"]').onclick = () => openDrawer();
searchInput.addEventListener('blur', () => { if (!searchInput.value && !tv) searchBox.classList.remove('open'); });
searchInput.addEventListener('keydown', (e) => { if (e.key === 'Escape') { closeSearch(); showRowsView(); } });
searchInput.addEventListener('input', debounce(async () => {
  const q = searchInput.value.trim();
  if (!q) return showRowsView();
  const type = view === 'home' ? '' : `&type=${view}`;
  const stale = () => searchInput.value.trim() !== q;
  try {
    // La API responde en partes: primero lo del índice (al instante) y, si hace falta, lo de la búsqueda en
    // vivo (Cinemeta, TMDB, fuentes) un momento después, en la misma petición
    let shown = 0;
    await apiLines(`/search?q=${encodeURIComponent(q)}&limit=60${type}${disabledParam()}&stream=1`, (part) => {
      if (stale()) return;
      $('#gridMore').hidden = true;
      if (part.query !== undefined) {
        // Si la API corrigió un error de escritura, se dice qué se buscó en realidad
        showGrid(part.corrected ? `Mostrando resultados para "${part.corrected}"` : `Resultados para "${q}"`, part.results);
        shown = part.results.length;
      } else if (part.replace) {
        // Lista completa ya ordenada por parecido: lo nuevo queda donde corresponde, no al final
        showGrid($('#gridTitle').textContent, part.results, { reuse: true });
        shown = part.results.length;
      } else {
        showGrid($('#gridTitle').textContent, part.results, { append: true });
        shown += part.results.length;
      }
      $('#grid .grid-note')?.remove();
      const note = part.more ? 'Buscando más…' : shown ? '' : 'No encontramos nada con ese nombre.';
      if (note) $('#grid').insertAdjacentHTML('beforeend', `<p class="grid-note" style="color:var(--muted)">${note}</p>`);
    });
  } catch (e) {
    toast(e.message);
  }
}, 160));

// ---------- Ficha ----------
const modal = $('#modal');
let current = null; // { item, details, episode, streams }

let focusBeforeModal = null;
function openModal() {
  focusBeforeModal = document.activeElement;
  modal.hidden = false;
  document.body.classList.add('locked');
  history.pushState({ layer: 'modal' }, '');
  // TV: el foco entra a la ficha al instante (si no, el control seguía moviéndose por las filas de atrás)
  if (tv) $('.modal-card').focus({ preventScroll: true });
}
function closeModal(fromHistory = false) {
  if (modal.hidden) return;
  modal.hidden = true;
  document.body.classList.remove('locked');
  current = null;
  clearTimeout(prepareTimer);
  if (tv && focusBeforeModal?.isConnected) tv.focus(focusBeforeModal);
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
  if (modal.hidden) openModal(); // Reintentar abre la ficha sobre la misma
  modal.scrollTop = 0;
  $('#mHero').style.backgroundImage = '';
  $('#mTitle').textContent = item.title;
  $('#mLogo').hidden = true;
  $('#mMeta').innerHTML = '';
  $('#mOverview').textContent = '';
  $('#mSide').innerHTML = '';
  $('#mSeries').hidden = true;
  $('#mPlay').disabled = true;
  $('#mPlay').textContent = '▶ Reproducir';
  $('#mHint').textContent = '';
  $('.modal-card').scrollIntoView({ block: 'start' });

  let d;
  try {
    d = await getDetails(item);
  } catch (e) {
    if (current !== token) return;
    $('#mOverview').textContent = 'No se pudo cargar la ficha.';
    // Con el control no hay nada más que tocar: el botón queda para reintentar
    const btn = $('#mPlay');
    btn.textContent = 'Reintentar';
    btn.disabled = false;
    btn.onclick = () => openDetails(item, { autoplay });
    if (tv) btn.focus({ preventScroll: true });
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
    // TV: botones en vez de la lista desplegable (con el control, la lista no se puede abrir bien)
    const chips = $('#mSeasonChips');
    sel.hidden = Boolean(tv);
    chips.hidden = !tv;
    chips.innerHTML = tv ? d.seasons.map((s, i) => `<button class="chip${i ? '' : ' active'}" data-season="${s.number}">T${s.number}</button>`).join('') : '';
    chips.onclick = (e) => {
      const b = e.target.closest('.chip');
      if (!b) return;
      chips.querySelectorAll('.chip.active').forEach((c) => c.classList.remove('active'));
      b.classList.add('active');
      renderEpisodes(Number(b.dataset.season));
    };
    // El episodio donde vas (Continuar viendo); si no, el primero
    const cw = cwFor(item);
    const all = d.seasons.flatMap((s) => s.episodes || []);
    const at = cw?.ep && all.find((e) => e.season === cw.ep.season && e.episode === cw.ep.episode);
    const ep = at || d.seasons[0].episodes[0];
    if (at && d.seasons.some((s) => s.number === at.season)) {
      sel.value = String(at.season);
      chips.querySelectorAll('.chip').forEach((c) => c.classList.toggle('active', c.dataset.season === String(at.season)));
    }
    renderEpisodes(at ? at.season : d.seasons[0].number);
    if (at) $(`#mEpisodes .episode[data-ep="${at.episode}"]`)?.classList.add('active');
    setPlayTarget(episodeTarget(d, ep), cwStart(item, ep));
  } else {
    setPlayTarget({ path: `/movies/${d.id}`, label: d.title }, cwStart(item));
  }
  if (autoplay) play(current.target);
}

// Lo que quedó en "Continuar viendo" de este título, y desde qué segundo seguir (0: desde el principio)
const cwFor = (item) => cwList().find((e) => e.key === `${item.type === 'series' ? 'series' : 'movie'}:${item.id}`);
function cwStart(item, ep = null) {
  const e = cwFor(item);
  if (!e || e.upNext || !e.pos) return 0;
  if (ep ? e.ep?.season !== ep.season || e.ep?.episode !== ep.episode : e.ep) return 0;
  return Math.max(0, e.pos - RESUME_BACK_S);
}

const episodeTarget = (d, ep) => ({
  path: `/series/${d.id}`,
  episode: ep,
  next: nextEpisode(d, ep),
  label: `${d.title} · T${ep.season}:E${ep.episode} ${ep.title}`,
});

// El botón Reproducir apunta a un título/episodio; la API elige servidor y calidad
// start: segundos donde quedó (botón "Continuar")
function setPlayTarget(target, start = 0) {
  target.item = cwItem(current.item);
  current.target = target;
  const btn = $('#mPlay');
  btn.disabled = false;
  btn.textContent = start ? '▶ Continuar' : '▶ Reproducir';
  btn.onclick = () => play(target, start);
  const active = document.activeElement;
  if (tv && (!modal.contains(active) || active === $('.modal-card'))) btn.focus({ preventScroll: true });
  $('#mHint').textContent = target.episode ? `T${target.episode.season}:E${target.episode.episode} · ${target.episode.title}` : '';
  // Motor del reproductor web (no gasta nada de la API). En la app de Android no: reproduce con el nativo, y
  // bajar y preparar ~35 MB de programas de video trababa todo en los TV
  if (!androidApp) warmupPlayer({ audio: WARM_AUDIO });
  schedulePrepare(target);
}

// ---------- Precarga (sin gastar reproducciones) ----------
// Si el usuario se queda en la ficha o el episodio, la API deja lista la lista de enlaces (no cuenta como
// reproducción), así el play no la espera. El enlace se verifica (1 reproducción) solo al tocar Reproducir.
let prepareTimer = 0;
const PREPARE_DELAY_MS = 2500;

function schedulePrepare(target) {
  clearTimeout(prepareTimer);
  const dp = getDisabled();
  const dpStr = dp.size ? `?disabled=${[...dp].map(encodeURIComponent).join(',')}` : '';
  prepareTimer = setTimeout(() => api(`${preparePath(target)}${dpStr}`).catch(() => {}), PREPARE_DELAY_MS);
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
      <button class="episode" data-ep="${ep.episode}">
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
      const start = cwStart(current.item, ep);
      setPlayTarget(episodeTarget(d, ep), start);
      play(current.target, start);
    };
    list.append(li);
  }
}

// ---------- Reproductor ----------
// Controles según el dispositivo (PC, celular o TV); el motor de MKV es el mismo para todos
const ui = new PlayerUI($('#player'), {
  mode: detectMode(),
  onClose: () => closePlayer(),
  // El <video> no abrió el archivo: antes de cambiar de servidor se prueba con el motor (MP4 con HEVC, AC3…)
  onVideoError: (msg) => (session?.engineLater ? switchToEngine(session, 'Preparando el video…') : fallback(msg)),
  onQuality: (q) => changeQuality(q),
  onAudio: (t) => session && (session.wantAudio = saveAudio(t)),
  onPickDeclared: (t) => pickDeclaredAudio(t),
});
const player = ui.root;
ui.onUnmute = () => {
  unlockAudio();
  mkvPlayer?.resync();
};
const video = ui.video;
document.documentElement.dataset.ui = ui.mode;
// TV: navegación con el control y diseño estilo Nuvio (tv.js); en el PC y el celular no se carga nada de esto
const tv = ui.mode === 'tv'
  ? initTv({
    getDetails,
    // Capa activa: el panel de fuentes, la ficha o la página
    scope: () => (drawer.classList.contains('open') ? drawer : !modal.hidden ? modal : document.body),
    onBack: () => {
      if (drawer.classList.contains('open')) return closeDrawer(), true;
      if (!modal.hidden) return closeModal(), true;
      if (!$('#gridView').hidden) return setView(view), true;
      return false;
    },
  })
  : null;
let directUrl = '';
let session = null; // { target, attempt }
let mkvPlayer = null; // motor de MKV activo
let hlsPlayer = null; // hls.js activo (HLS en navegadores sin soporte propio)
const HLS_JS = 'https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.13/hls.min.js';
let hlsLib = null;
const loadHls = () =>
  (hlsLib ??= new Promise((ok, fail) => {
    const tag = document.createElement('script');
    tag.src = HLS_JS;
    tag.onload = () => ok(window.Hls);
    tag.onerror = () => ((hlsLib = null), fail(new Error('No se pudo cargar hls.js')));
    document.head.append(tag);
  }));
// Calidad máxima: siempre 1080p (720p con red 2G/3G o ahorro de datos), salvo que el usuario elija otra en
// el menú del reproductor (Calidad). 4K solo se ofrece si el navegador confirma que lo decodifica con
// fluidez; la elección se recuerda en este equipo.
const TOUCH = window.matchMedia?.('(pointer: coarse)').matches || /Mobile|iPhone|iPod|iPad/i.test(navigator.userAgent);
const NET = navigator.connection;
// (downlink no sirve: el navegador lo topa en 10 Mbps y lo estima a grandes rasgos)
const SLOW_NET = Boolean(NET?.saveData || /(^|slow-)2g|3g/.test(NET?.effectiveType || ''));
const QUALITY_STEPS = [2160, 1080, 720, 480];
// Motor de audio (ffmpeg, ~31 MB, para EAC3/AC3/DTS, muy común en estrenos latinos): se precarga en PC/TV, y en
// celulares con Wi-Fi o si ya se bajó antes (entonces sale de la caché del navegador, sin gastar datos).
// Así esas películas no esperan 31 MB al tocar Reproducir.
const WARM_AUDIO = !SLOW_NET && (!TOUCH || NET?.type === 'wifi' || store.get('ffmpeg') === '1');
const QUALITY_LABELS = { 2160: '4K', 1080: '1080p', 720: '720p', 480: '480p' };
const chosenQ = Number(store.get('maxq')) || 0; // elegida en el reproductor (0 = automática)
let MAXQ = QUALITY_STEPS.includes(chosenQ) && chosenQ !== 2160 ? chosenQ : SLOW_NET ? 720 : 1080;
let UHD = ''; // códecs que este dispositivo reproduce fluidos en 4K (los envía a la API)
// Solo las calidades que tiene ESTE título (el enlace elegido y sus alternativas), y 4K si además el equipo
// lo reproduce. Con una sola (o ninguna conocida) no se ofrece elegir
const stepOf = (q) => QUALITY_STEPS.find((x) => q >= x) || 480;
const offerQualities = () => {
  const avail = session?.avail;
  const steps = (UHD ? QUALITY_STEPS : QUALITY_STEPS.slice(1)).filter((q) => avail?.has(q));
  ui.setQualities(steps.length > 1 ? steps.map((q) => ({ q, label: QUALITY_LABELS[q] })) : [], session?.maxq || MAXQ);
};
// Calidades que trae la respuesta del play (se suman a las ya vistas en esta sesión)
function learnQualities(s, r) {
  s.avail ||= new Set();
  for (const q of [r.quality, ...(r.alternatives || []).map((a) => a.quality)]) {
    const n = parseInt(q, 10);
    if (n) s.avail.add(stepOf(n));
  }
  offerQualities();
}
if (navigator.mediaCapabilities) {
  const tests = { h265: 'video/mp4; codecs="hvc1.2.4.L153.B0"', av1: 'video/mp4; codecs="av01.0.12M.10"', h264: 'video/mp4; codecs="avc1.640033"' };
  Promise.all(
    Object.entries(tests).map(async ([name, contentType]) => {
      const info = await navigator.mediaCapabilities
        .decodingInfo({ type: 'media-source', video: { contentType, width: 3840, height: 2160, bitrate: 20000000, framerate: 24 } })
        .catch(() => null);
      return info?.supported && info.smooth ? name : null;
    }),
  ).then((ok) => {
    UHD = ok.filter(Boolean).join(',');
    if (UHD && chosenQ === 2160) MAXQ = 2160; // 4K elegido antes en este equipo
    offerQualities();
  });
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

// App Android (android/): reproduce con su reproductor nativo (ExoPlayer: MKV, HEVC, AC3 por hardware, sin CORS)
const androidApp = window.TVChileAndroid;

// Fondo y logo del título para la pantalla de carga del reproductor nativo: los de la ficha abierta o, sin ella
// (Continuar viendo), los de images.metahub.space por su id de IMDb. Sin pedir nada a la API
function playArt(target) {
  const item = target.item || current?.item;
  const d = current?.details && item && current.details.id === item.id ? current.details : null;
  const tt = /^tt\d+$/.test(item?.id || '') ? item.id : '';
  return {
    backdrop: d?.backdrop || (tt ? `https://images.metahub.space/background/medium/${tt}/img` : '') || '',
    logo: d?.logo || (tt ? `https://images.metahub.space/logo/medium/${tt}/img` : '') || '',
    name: d?.title || item?.title || '',
  };
}

// Series: los episodios desde el actual (hasta 300), para que la app de Android pase sola al siguiente.
// La ficha ya está abierta o en la caché (Continuar viendo la pide antes): no gasta peticiones a la API
async function nativeEpisodes(target) {
  if (!target.episode || !target.item) return {};
  const d = current?.details?.id === target.item.id ? current.details
    : await Promise.race([getDetails(target.item), new Promise((ok) => setTimeout(ok, 2500))]).catch(() => null);
  if (!d?.seasons) return {};
  const all = d.seasons.filter((s) => s.number > 0).flatMap((s) => s.episodes || []);
  const i = all.findIndex((e) => e.season === target.episode.season && e.episode === target.episode.episode);
  if (i < 0) return {};
  return { show: d.title, episodes: all.slice(i, i + 300).map((e) => [e.season, e.episode, e.title || '']) };
}

async function playNative(target, start) {
  nativeTarget = target;
  const eps = await nativeEpisodes(target);
  androidApp.play(JSON.stringify({
    ...eps,
    api: API_BASE || location.origin,
    key: KEY,
    path: target.path,
    ...(target.episode ? { season: target.episode.season, episode: target.episode.episode } : {}),
    title: target.label,
    disabled: [...getDisabled()].sort().join(','),
    start, // segundos: sigue donde quedó (Continuar viendo)
    ...playArt(target), // fondo y logo para la pantalla de carga (como Stremio)
  }));
}

function play(target, start = 0) {
  if (androidApp?.play) {
    playNative(target, start);
    return;
  }
  unlockAudio(); // debe ocurrir dentro del toque/clic del usuario (requisito de celulares y TVs)
  if (player.hidden) {
    document.body.classList.add('locked');
    history.pushState({ layer: 'player' }, '');
  }
  ui.open(target.label);
  loadAttempt((session = { target, attempt: 0, maxq: MAXQ, resumeAt: start, wantAudio: savedAudio() }));
  offerQualities();
}

// Parámetros del dispositivo para prepare/play: con ellos la API elige el enlace
function deviceParams(attempt, maxq = MAXQ) {
  const kbps = measuredKbps();
  // np=1: la web sabe sacar NasriPlay desde el navegador (el servidor no alcanza nsrplay; su API permite CORS)
  return `codecs=${CODECS}&maxq=${maxq}${UHD && maxq > 1080 ? `&uhd=${UHD}` : ''}${kbps ? `&kbps=${kbps}` : ''}${extHasReferer() ? '&ext=1' : ''}&np=1&attempt=${attempt}${disabledParam()}`;
}

async function loadAttempt(s) {
  stopPlayer();
  s.engineLater = null; // apaga el detector de audio del enlace anterior
  try {
    const r = await api(`${playPath(s.target)}?${deviceParams(s.attempt, s.maxq)}`);
    if (session !== s) return;
    s.remaining = r.remaining;
    s.lastR = r; // para reconectar al mismo enlace si se corta a mitad de la película
    learnQualities(s, r);
    s.quality = parseInt(r.quality, 10) || 0;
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
  if (r.embed) return showEmbed(r);
  // videoapi.la sin enlace libre: lo saca la extensión desde este navegador (con la IP del usuario)
  if (r.extract) {
    if (!(await extensionReady())) return askExtension();
    ui.setStatus('Preparando el video…');
    const res = await extractWithExtension(r.extract.player);
    if (session !== s) return;
    if (!res.url) return fallback('No se pudo abrir el video de videoapi.la');
    r = { ...r, url: res.url, sideSubs: res.subs || r.sideSubs, contentType: 'application/vnd.apple.mpegurl', extract: null };
    s.lastR = r;
  }
  // NasriPlay: el servidor no alcanza nsrplay; se saca aquí, desde el navegador (su API permite CORS). El enlace
  // de vimeos es libre (i=0.0): se reproduce directo, sin extensión ni cabeceras.
  if (r.nasriplay) {
    ui.setStatus('Preparando el video…');
    const url = await resolveNasriplay(r.nasriplay).catch(() => null);
    if (session !== s) return;
    if (!url) return fallback('NasriPlay no tiene este título');
    r = { ...r, url, contentType: 'application/vnd.apple.mpegurl', nasriplay: null };
    s.lastR = r;
  }
  // NetMirror: su servidor de video exige un Referer que la web no puede poner; lo pone la extensión (1.1.0+).
  // La API lo deja al final si no la hay: llegar aquí sin ella es que no queda otra opción
  if (r.needsExtension) {
    if (!(await extensionReady(true))) return askExtension();
    const res = await extensionCall('nm-headers', { headers: r.headers });
    if (session !== s) return;
    if (res.error) return fallback('La extensión no pudo preparar el video');
  }
  const mkv = !r.contentType || /matroska|x-mkv/i.test(r.contentType);
  const mp4 = /mp4|quicktime|m4v/i.test(r.contentType || '') || /\.(mp4|m4v|mov)(\?|$)/i.test(r.url);
  // Un http dentro de la web (https) lo bloquea el navegador: va por el proxy
  const blocked = location.protocol === 'https:' && r.url.startsWith('http:') && r.proxyUrl;
  // MKV y MP4 directos: el motor (todas las pistas de audio, en cualquier formato: AC3, EAC3, DTS…). Un MP4 que
  // va por el proxy usa el <video> (pide el archivo de corrido: pocas peticiones al Worker) y, si no suena, el motor
  if ((mkv || (mp4 && !blocked)) && !r.engineFailed && canUseMkvPlayer() && (await openEngine(s, r))) return;
  if (session !== s) return;
  ui.attach(null);
  // HLS (m3u8): Safari y Chrome de Android lo reproducen solos; los demás navegadores, con hls.js (se carga
  // solo cuando hace falta, desde cdnjs)
  const hls = /mpegurl/i.test(r.contentType || '') || /\.m3u8(\?|$)/i.test(r.url);
  if (hls && !video.canPlayType('application/vnd.apple.mpegurl') && r.url.startsWith('https:')) {
    try {
      const Hls = await loadHls();
      if (session !== s) return;
      if (Hls?.isSupported()) {
        // 15-12 (REGLA 8): más colchón por delante (60 s, antes 30 de fábrica) para no trabarse; lo visto queda 5 min
        // (atrasar al instante); el primer trozo se pide mientras se prepara; parte suponiendo 4 Mb/s (como Android)
        hlsPlayer = new Hls({
          maxBufferLength: 60, maxMaxBufferLength: 600, maxBufferSize: 90 * 1000 * 1000, backBufferLength: 300,
          startFragPrefetch: true, abrEwmaDefaultEstimate: 4_000_000,
        });
        // Varias pistas de audio (idiomas): van al menú; se empieza en español si la hay
        let chosen = false;
        hlsPlayer.on(Hls.Events.AUDIO_TRACKS_UPDATED, (_, d) => {
          const tracks = d.audioTracks || [];
          const want = s.wantAudio;
          const es = tracks.length ? tracks.reduce((b, t, i) => (audioScore(t, want) > audioScore(tracks[b], want) ? i : b), 0) : -1;
          if (!chosen && es >= 0 && es !== hlsPlayer.audioTrack) hlsPlayer.audioTrack = es;
          chosen = true;
          ui.renderTracks();
        });
        // Subtítulos de la lista: al menú, desactivados hasta elegir uno
        hlsPlayer.subtitleDisplay = false;
        hlsPlayer.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => { hlsPlayer.subtitleTrack = -1; ui.renderTracks(); });
        hlsPlayer.on(Hls.Events.AUDIO_TRACK_SWITCHED, () => ui.renderTracks());
        ui.setHls(hlsPlayer);
        ui.setSideSubs(r.sideSubs);
        ui.setOutside(outsideSubs(s, r, hlsPlayer));
        // Un corte de red o un trozo que no se decodifica no hace cambiar de servidor: se reintenta 2 veces
        let recovers = 0;
        hlsPlayer.on(Hls.Events.ERROR, (_, d) => {
          if (!d.fatal || session !== s) return;
          if (recovers++ < 2 && d.type === Hls.ErrorTypes.MEDIA_ERROR) return hlsPlayer.recoverMediaError();
          if (recovers <= 2 && d.type === Hls.ErrorTypes.NETWORK_ERROR && d.details !== 'manifestLoadError') return hlsPlayer.startLoad();
          fallback('No se pudo reproducir este video');
        });
        hlsPlayer.loadSource(r.url);
        hlsPlayer.attachMedia(video);
        resumeNative(s);
        video.play().catch(() => {});
        return;
      }
    } catch (err) {
      console.warn('[hls]', err);
    }
  }
  // Con <video> el navegador pide el proxy de corrido (pocas peticiones al Worker, no una por bloque)
  // MP4/MOV y otros: primero el <video> del navegador (lo más liviano). Si no decodifica su audio (AC3/EAC3/DTS:
  // se vería sin sonido) o no abre el archivo, el motor lo reproduce en el mismo punto, con el audio decodificado
  ui.setSideSubs(r.sideSubs);
  s.engineLater = !hls && !mkv && !r.engineFailed && canUseMkvPlayer() ? r : null;
  // Chrome no informa las pistas del <video>: el menú muestra las que leyó la API; elegir otra pasa al motor
  if (!hls && canUseMkvPlayer() && !r.engineFailed && r.audioTracks?.length) {
    // Suena la pista principal del archivo; si la que corresponde (la elegida antes o español latino) es otra,
    // el motor la pone desde ya
    const tracks = r.audioTracks;
    const main = Math.max(0, tracks.findIndex((t) => t.default));
    ui.setDeclaredAudio(tracks, main);
    const best = tracks.reduce((b, t, i) => (audioScore(t, s.wantAudio) > audioScore(tracks[b], s.wantAudio) ? i : b), main);
    if (tracks.length > 1 && best !== main) pickDeclaredAudio(tracks[best]);
  }
  video.src = blocked ? new URL(r.proxyUrl, API_BASE || location.origin).href : r.url;
  resumeNative(s);
  video.play().catch(() => {});
  if (s.engineLater) watchAudio(s, s.engineLater);
}

// Subtítulos de afuera calzados solos (28-12, subsync.js): solo con hls.js (se leen los trozos de sonido)
function outsideSubs(s, r, player) {
  const S = window.SubSync;
  const id = /tt\d+/.exec(s.target.path || '')?.[0];
  const ep = s.target.episode;
  const key = S?.keyOf(ep ? 'series' : 'movie', id, ep?.season, ep?.episode);
  if (!key) return null;
  const text = (u) => fetch(u).then((x) => (x.ok ? x.text() : Promise.reject(new Error(x.status))));
  const subtr = (b) => fetch(`${API_BASE}/v1/subtr${KEY ? `?key=${encodeURIComponent(KEY)}` : ''}`, { method: 'POST', body: JSON.stringify(b) }).then((x) => x.json());
  const calm = () => { const t = video.currentTime; for (let i = 0; i < video.buffered.length; i++) if (video.buffered.start(i) <= t + 1 && video.buffered.end(i) > t) return video.buffered.end(i) - t > 12 || video.buffered.end(i) > video.duration - 2; return false; };
  return {
    has: async () => { await S.list(key); await S.askTr(key, video.duration, (t) => subtr(t ? { check: true, texts: t } : { check: true }).then((r) => r.on === true)); return S.langs(key); },
    warm: () => S.warm(key),
    get: async (lang, show, alive) => {
      await S.find({ key, lang, url: r.url, master: await text(r.url), audio: player.audioTracks?.[player.audioTrack]?.name, duration: video.duration, copy: r.sourceId || new URL(r.url).host,
        shared: (k) => api(`/subfit?v=3&k=${encodeURIComponent(k)}`).then((x) => x.fits),
        share: (b) => { fetch(`${API_BASE}/v1/subfit?v=3${KEY ? `&key=${encodeURIComponent(KEY)}` : ''}`, { method: 'POST', body: JSON.stringify(b) }).catch(() => {}); },
        pos: () => video.currentTime,
        translate: (t) => subtr({ title: s.target.item?.title || s.target.label || '', texts: t }),
        text, bytes: (u) => fetch(u).then((x) => (x.ok ? x.arrayBuffer() : Promise.reject(new Error(x.status)))), allow: calm, alive, show: (g) => show(g && g.cues.map((c) => ({ start: c.s, end: c.e, get text() { return c.t; } }))) });
    },
  };
}

// Al reconectar o cambiar de enlace, el <video> nativo (y HLS) sigue en el mismo punto, como el motor
function resumeNative(s) {
  const at = s.resumeAt;
  s.resumeAt = 0;
  if (!(at > 1)) return;
  const go = () => session === s && (video.currentTime = at);
  if (video.readyState >= 1) go();
  else video.addEventListener('loadedmetadata', go, { once: true });
}

// Reproductor de la fuente en un iframe (videoapi.la: su video solo se puede cargar desde su propio reproductor)
let embedFrame = null;
function showEmbed(r) {
  ui.attach(null);
  ui.hideLoading();
  embedFrame = document.createElement('iframe');
  embedFrame.className = 'pl-embed';
  embedFrame.src = r.url;
  embedFrame.allow = 'autoplay; fullscreen; encrypted-media; picture-in-picture';
  embedFrame.allowFullscreen = true;
  embedFrame.referrerPolicy = 'origin';
  player.classList.add('pl-embedded');
  player.append(embedFrame);
}
function removeEmbed() {
  embedFrame?.remove();
  embedFrame = null;
  player.classList.remove('pl-embedded');
}

// ---------- Extensión del navegador (extension/) ----------
// La web no puede leer el reproductor de videoapi.la (otro sitio, sin CORS) y el enlace que saca la API queda atado
// a Cloudflare. La extensión lo saca desde este navegador. Se anuncia sola al cargar la página (content.js).
let extVersion = null;
const extWaiters = new Map();
window.addEventListener('message', (e) => {
  if (e.source !== window || e.data?.source !== 'tvchile-ext') return;
  if (e.data.type === 'ready') extVersion = e.data.version;
  if (e.data.type === 'va-result' || e.data.type === 'nm-result') extWaiters.get(e.data.id)?.(e.data);
});
window.postMessage({ source: 'tvchile', type: 'ping' }, location.origin);
// ¿Está instalada? (responde al instante; se espera un momento por si la página recién cargó)
// referer: además, que sea una versión que pone el Referer de NetMirror (extension/rules.json)
async function extensionReady(referer = false) {
  const ok = () => (referer ? extHasReferer() : Boolean(extVersion));
  if (ok()) return true;
  window.postMessage({ source: 'tvchile', type: 'ping' }, location.origin);
  await new Promise((r) => setTimeout(r, 400));
  return ok();
}
const EXT_REFERER = [1, 1, 0];
function extHasReferer() {
  const v = String(extVersion || '').split('.').map(Number);
  for (let i = 0; i < 3; i++) if ((v[i] || 0) !== EXT_REFERER[i]) return (v[i] || 0) > EXT_REFERER[i];
  return Boolean(extVersion);
}
function extensionCall(type, data) {
  const id = Math.random().toString(36).slice(2);
  return new Promise((resolve) => {
    const timer = setTimeout(() => (extWaiters.delete(id), resolve({ error: 'tiempo de espera' })), 15000);
    extWaiters.set(id, (res) => (clearTimeout(timer), extWaiters.delete(id), resolve(res)));
    window.postMessage({ source: 'tvchile', type, id, ...data }, location.origin);
  });
}
const extractWithExtension = (player) => extensionCall('va-extract', { player });

// NasriPlay: pide las fuentes a nsrplay desde el navegador (CORS permitido) y devuelve el enlace m3u8 latino
// directo (prefiere el libre i=0.0), o null si no lo tiene.
async function resolveNasriplay(np) {
  const base = String(np.api || '').replace(/\/+$/, '');
  const path = np.type === 'series'
    ? `/api/v1/embed/sources/tv/${np.tmdb}/${np.season}/${np.episode}`
    : `/api/v1/embed/sources/movie/${np.tmdb}`;
  const res = await fetch(`${base}${path}`, { headers: { 'X-API-Key': np.key, Accept: 'application/json' } });
  if (!res.ok) return null;
  const data = await res.json().catch(() => null);
  const latino = ((data && data.servers) || []).filter((s) => s.directUrl && /latino/i.test(s.language || ''));
  return (latino.find((s) => /[?&]i=0\.0(?:&|$)/.test(s.directUrl)) || latino[0])?.directUrl || null;
}

// Sin la extensión: se pide instalarla (el título no se marca como caído: su video existe)
function askExtension() {
  stopPlayer();
  ui.showError(
    TOUCH
      ? 'Este título se ve en el computador, con la extensión gratuita (los navegadores de celular no admiten extensiones).'
      : extVersion
      ? 'Para ver este título actualiza la extensión gratuita (descárgala de nuevo). Después recarga la página.'
      : 'Para ver este título instala la extensión gratuita (1 minuto). Después recarga la página.',
    null,
    TOUCH ? null : { label: 'Instalar la extensión', href: '/extension/' },
  );
}

// Abre el motor (MKV y MP4): true si quedó reproduciendo
async function openEngine(s, r) {
  try {
    const p = await MkvPlayer.open(video, r.url, {
      proxyUrl: r.proxyUrl ? new URL(r.proxyUrl, API_BASE || location.origin).href : null,
      preferAudio: s.wantAudio, // el idioma elegido antes (otra calidad u otro servidor)
      maxConnections: r.maxConnections || 0, // IPTV: 1 conexión a la vez (con más, 509 y se corta)
    });
    if (session !== s) return p.destroy(), true;
    await usePlayer(s, p);
    return true;
  } catch (err) {
    console.warn('[reproductor]', err);
    if (session !== s) return true;
    r.engineFailed = true;
    // Su audio no se puede decodificar aquí (ej. AAC sin WebCodecs): el <video> del navegador lo intenta
    if (/^Audio /.test(err.message)) return false;
    // El dispositivo no soporta este video: se pasa a la siguiente alternativa
    if (/no reproduce|no soportado/.test(err.message)) return fallback(err.message), true;
    return false;
  }
}

// ¿El <video> del navegador está sin audio? (audio que no sabe decodificar, o archivo sin audio). null = no se sabe
function missingAudio(v) {
  if (typeof v.mozHasAudio === 'boolean') return !v.mozHasAudio; // Firefox
  if (typeof v.webkitAudioDecodedByteCount === 'number') return v.webkitAudioDecodedByteCount === 0; // Chrome, Edge, Safari
  if (v.audioTracks && typeof v.audioTracks.length === 'number') return v.audioTracks.length === 0;
  return null;
}

// Tras 2 s de video se mira si hay audio; si no, se pasa al motor (decodifica AC3/EAC3/DTS) en el mismo punto
// Atado a su enlace (r): al cambiar de calidad o de servidor (misma sesión) se apaga, no mira el video nuevo
function watchAudio(s, r) {
  let from = null;
  const check = () => {
    if (session !== s || s.engineLater !== r) return video.removeEventListener('timeupdate', check);
    if (from === null) from = video.currentTime;
    if (video.currentTime - from < 2) return;
    video.removeEventListener('timeupdate', check);
    if (missingAudio(video)) switchToEngine(s, 'Cargando el audio…');
    else s.engineLater = null;
  };
  video.addEventListener('timeupdate', check);
}

// Audio elegido a mano: se recuerda en este equipo para todo lo que se vea (los subtítulos los recuerda el motor)
const AUDIO_STORE = 'audioPref';
function saveAudio(t) {
  if (t) store.set(AUDIO_STORE, JSON.stringify({ lang: t.lang || '', title: t.title || '' }));
  return t;
}
function savedAudio() {
  try {
    const t = JSON.parse(store.get(AUDIO_STORE) || 'null');
    return t && typeof t === 'object' ? t : undefined;
  } catch { return undefined; }
}

// La pista que está sonando, para seguir con ella al cambiar de calidad o de servidor (aunque no se haya
// elegido a mano)
function keepAudio(s) {
  const t = mkvPlayer?.as || (hlsPlayer && hlsPlayer.audioTracks?.[hlsPlayer.audioTrack]) || ui.declared?.[ui.declaredActive];
  if (t) s.wantAudio = { lang: t.lang, title: t.title || t.name };
}

// Una pista que el <video> no deja elegir: el motor la reproduce en el mismo punto
function pickDeclaredAudio(t) {
  const s = session;
  if (!s || !t || !s.lastR) return;
  s.wantAudio = saveAudio({ lang: t.lang, title: t.name });
  s.engineLater = s.lastR;
  switchToEngine(s, 'Cambiando el audio…', { backToNative: true });
}

// backToNative: si el motor no puede, se vuelve al <video> en el mismo punto (al elegir pista: mejor seguir
// con la que había que cambiar de servidor). Sin él (video sin sonido o que no abre), al siguiente servidor
async function switchToEngine(s, status, { backToNative = false } = {}) {
  const r = s.engineLater;
  s.engineLater = null;
  const at = video.currentTime || s.pos || 0;
  s.resumeAt = at;
  ui.setStatus(status);
  stopPlayer();
  if ((await openEngine(s, r)) || session !== s) return;
  if (backToNative) {
    s.resumeAt = at;
    toast('Esa pista de audio no se puede reproducir en este dispositivo');
    return startPlayback(s, r);
  }
  fallback('Este dispositivo no soporta el formato de este video.');
}

// Conecta el motor recién abierto y arranca
async function usePlayer(s, p) {
  mkvPlayer = p;
  p.onStatus = (msg) => { if (session === s) ui.setStatus(msg); };
  p.onError = (err) => { if (session === s) fallback(err.message); };
  p.onRebuffer = () => onRebuffer(s);
  ui.attach(p);
  // Cambio de enlace a mitad de la película: se sigue en el mismo punto
  if (s.resumeAt > 1) video.currentTime = s.resumeAt;
  s.resumeAt = 0;
  await p.ready(); // ~2 s listos de video y audio
  if (session === s) video.play().catch(() => {});
}

function stopPlayer() {
  removeEmbed();
  ui.setHls(null);
  mkvPlayer?.destroy();
  mkvPlayer = null;
  hlsPlayer?.destroy();
  hlsPlayer = null;
  ui.attach(null);
  video.removeAttribute('src');
}

// Si el enlace elegido no se puede reproducir aquí, se pasa al siguiente sin preguntar
// Si la red no alcanza (3 recargas en un minuto) y hay otra opción, se pasa a la siguiente
// (normalmente de menor calidad) en el mismo punto, como hacen Netflix o YouTube.
// Calidad elegida en el reproductor: se recuerda y se vuelve a pedir el enlace, siguiendo en el mismo punto
function changeQuality(q) {
  store.set('maxq', String(q));
  MAXQ = q;
  const s = session;
  if (!s || player.hidden) return;
  toast(`Calidad: hasta ${QUALITY_LABELS[q]}`);
  keepAudio(s);
  s.resumeAt = video.currentTime;
  Object.assign(s, { maxq: q, attempt: 0, rebuffers: [] });
  loadAttempt(s);
}

// Al trabarse, se baja UN escalón de calidad (4K → 1080p → 720p → 480p) y la API elige el mejor enlace
// de esa calidad; si ya está en la más baja, se prueba la siguiente opción.
function onRebuffer(s) {
  if (session !== s || s.switching) return;
  const now = Date.now();
  s.rebuffers = (s.rebuffers || []).filter((t) => now - t < 60000);
  s.rebuffers.push(now);
  if (s.rebuffers.length < 3) return;
  const lower = QUALITY_STEPS.find((q) => q < (s.quality || s.maxq));
  if (!lower && !(s.remaining > 0)) return;
  s.switching = true;
  s.rebuffers = [];
  toast('Conexión lenta: ajustando la calidad');
  s.resumeAt = video.currentTime;
  if (lower) Object.assign(s, { maxq: lower, attempt: 0 });
  else s.attempt++;
  loadAttempt(s).finally(() => (s.switching = false));
}

// Último punto visto de la película (no se pierde aunque el <video> vuelva a 0 al reconectar)
video.addEventListener('timeupdate', () => {
  if (session && video.currentTime > 1) session.pos = video.currentTime;
  // Duración conocida (al reconectar el <video> queda un momento sin ella)
  if (session && Number.isFinite(video.duration) && video.duration > 0) session.dur = video.duration;
  // Continuar viendo: el avance se guarda cada 15 s (en este dispositivo, no en la API)
  if (session?.pos && Date.now() - (session.cwSaved || 0) > 15000) {
    session.cwSaved = Date.now();
    cwRecord(session.target, session.pos, session.dur);
  }
});
// Y al pausar, al adelantar/retroceder y al salir de la web (otra app, cerrar la pestaña o apagar la TV)
const cwSaveNow = () => session?.pos && !player.hidden && cwRecord(session.target, session.pos, session.dur);
video.addEventListener('pause', cwSaveNow);
video.addEventListener('seeked', () => {
  if (session && video.currentTime > 1) session.pos = video.currentTime;
  cwSaveNow();
});
document.addEventListener('visibilitychange', () => document.hidden && cwSaveNow());
window.addEventListener('pagehide', cwSaveNow);
video.addEventListener('ended', () => {
  const s = session;
  if (!s) return;
  if (s.dur) cwRecord(s.target, s.dur, s.dur);
  if (s.target.next) playNextEpisode(s);
});

// Series: al terminar un episodio sigue el siguiente en el mismo reproductor (3 s para salir si no se quiere),
// con el mismo audio. Pide su enlace como cualquier play (la ficha sale de la caché)
const NEXT_WAIT_MS = 3000;
async function playNextEpisode(s) {
  const ep = s.target.next;
  toast(`Siguiente: T${ep.season}:E${ep.episode}${ep.title ? ` · ${ep.title}` : ''}`);
  let d;
  try {
    [d] = await Promise.all([getDetails(s.target.item), new Promise((ok) => setTimeout(ok, NEXT_WAIT_MS))]);
  } catch { return; }
  if (session !== s || player.hidden) return;
  const full = (d.seasons || []).flatMap((x) => x.episodes || []).find((e) => e.season === ep.season && e.episode === ep.episode);
  if (!full) return;
  keepAudio(s);
  const target = { ...episodeTarget(d, full), item: s.target.item };
  if (current?.details?.id === d.id) current.target = target;
  ui.open(target.label);
  loadAttempt((session = { target, attempt: 0, maxq: s.maxq, resumeAt: 0, wantAudio: s.wantAudio }));
  offerQualities();
}

const RECONNECTS = 3; // reintentos del mismo enlace…
const RECONNECT_WINDOW_MS = 120000; // …en este tiempo, antes de cambiar de servidor

function fallback(reason) {
  const s = session;
  if (!s || player.hidden) return;
  // Si la película ya se estaba viendo bien, un corte no es motivo para cambiar de servidor: se vuelve a
  // abrir el MISMO enlace en el mismo punto. Solo si se sigue cortando, se pasa a otro (también sin volver
  // al inicio)
  keepAudio(s);
  const now = Date.now();
  if (s.pos > 3 && s.lastR && !s.lastR.embed) {
    s.reconnects = (s.reconnects || []).filter((t) => now - t < RECONNECT_WINDOW_MS);
    if (s.reconnects.length < RECONNECTS) {
      s.reconnects.push(now);
      s.resumeAt = s.pos;
      ui.setStatus('Reconectando…');
      stopPlayer();
      startPlayback(s, s.lastR);
      return;
    }
  }
  if (s.remaining > 0) {
    s.attempt++;
    s.resumeAt = s.pos || 0; // si falla a mitad de la película, se sigue en el mismo punto
    ui.setStatus('Cambiando de servidor…');
    loadAttempt(s);
  } else {
    stopPlayer();
    ui.showError(reason, directUrl);
    // Ningún enlace reprodujo: la API lo oculta al instante (REGLA 2). 1 petición, solo en este caso
    const t = s.target;
    api(t.episode ? `${t.path}/dead/${t.episode.season}/${t.episode.episode}` : `${t.path}/dead`).catch(() => {});
  }
}

function closePlayer(fromHistory = false) {
  if (player.hidden) return;
  if (session?.pos) cwRecord(session.target, session.pos, session.dur);
  session = null;
  mkvPlayer?.destroy();
  mkvPlayer = null;
  hlsPlayer?.destroy();
  hlsPlayer = null;
  ui.setHls(null);
  removeEmbed();
  ui.close();
  directUrl = '';
  if (modal.hidden) document.body.classList.remove('locked');
  if (!fromHistory && history.state?.layer === 'player') history.back();
  refreshCw();
}

// ---------- Panel de fuentes ----------
const disabledKey = 'disabledSources';
function getDisabled() {
  try { return new Set(JSON.parse(store.get(disabledKey) || '[]').filter((x) => typeof x === 'string' && x)); } catch { return new Set(); }
}
// Ordenadas: la misma selección da siempre la misma URL (y la misma entrada en la caché del navegador)
function setDisabled(set) { store.set(disabledKey, JSON.stringify([...set].sort())); }
function disabledParam() {
  const d = getDisabled();
  return d.size ? `&disabled=${[...d].sort().map(encodeURIComponent).join(',')}` : '';
}
let sourcesChanged = false;

const drawer = $('#drawer');
const drawerBackdrop = $('#drawerBackdrop');
let focusBeforeDrawer = null;
function openDrawer() {
  drawer.classList.add('open');
  drawerBackdrop.hidden = false;
  document.body.classList.add('locked');
  focusBeforeDrawer = document.activeElement;
  loadSources().then(() => tv && drawer.classList.contains('open') && tv.focusFirst());
}
function closeDrawer() {
  drawer.classList.remove('open');
  drawerBackdrop.hidden = true;
  if (modal.hidden && player.hidden) document.body.classList.remove('locked');
  if (tv && focusBeforeDrawer?.isConnected) tv.focus(focusBeforeDrawer);
  if (sourcesChanged) reloadHome();
}
// Al cambiar las fuentes, el inicio se vuelve a pedir con el filtro nuevo (1 petición, solo si cambió algo)
async function reloadHome() {
  sourcesChanged = false;
  try {
    ({ rows: homeRows } = await api(`/home?limit=24${disabledParam()}`));
    if (!$('#rows').hidden) showRowsView();
  } catch { /* se queda lo que había */ }
}
$('#sourcesToggle').onclick = () => openDrawer();
$('#drawerClose').onclick = () => closeDrawer();
drawerBackdrop.onclick = () => closeDrawer();

function sourceStatusLine(src, on) {
  const allPaused = src.accounts.every((a) => a.paused);
  const anyPaused = src.accounts.some((a) => a.paused);
  const active = src.accounts.filter((a) => !a.paused).length;
  const total = src.accounts.length;
  const saved = src.savedLinks || 0;
  if (!on) return { dot: 'off', text: 'Desactivada' };
  const parts = [];
  if (allPaused) parts.push('Cuentas en pausa');
  else if (anyPaused) parts.push(`${active}/${total} cuentas`);
  else parts.push(`${total} cuenta${total > 1 ? 's' : ''}`);
  if (saved) parts.push(`${saved} enlaces guardados`);
  return { dot: allPaused ? 'warn' : 'ok', text: parts.join(' · ') };
}

async function loadSources() {
  const list = $('#sourcesList');
  list.innerHTML = '<p style="padding:20px;color:var(--muted)">Cargando…</p>';
  try {
    const { sources, savedLinksTotal } = await api('/status');
    // No se borran las desactivadas que no aparecen: una fuente cuyo manifest falla un momento no sale en
    // /status, y borrarla la reactivaba sola. Un id que ya no existe no filtra nada en la API.
    const disabled = getDisabled();
    list.innerHTML = '';
    for (const src of sources) {
      if (!src.id) continue; // API sin ids: no hay cómo desactivarla
      const on = !disabled.has(src.id);
      const { dot, text } = sourceStatusLine(src, on);
      const el = document.createElement('div');
      el.className = 'source-item';
      el.innerHTML = `
        <div class="source-info">
          <div class="source-name">${esc(src.name)}</div>
          <div class="source-detail">${esc(src.id)}</div>
          <div class="source-status"><span class="dot ${dot}"></span>${esc(text)}</div>
        </div>
        <label class="toggle">
          <input type="checkbox" ${on ? 'checked' : ''}>
          <span class="toggle-track"></span>
        </label>`;
      const cb = el.querySelector('input');
      cb.onchange = () => {
        const d = getDisabled();
        if (cb.checked) d.delete(src.id);
        else d.add(src.id);
        setDisabled(d);
        sourcesChanged = true;
        const { dot: newDot, text: newText } = sourceStatusLine(src, cb.checked);
        el.querySelector('.source-status').innerHTML = `<span class="dot ${newDot}"></span>${esc(newText)}`;
      };
      list.append(el);
    }
    if (savedLinksTotal) {
      const info = document.createElement('div');
      info.className = 'source-item saved-info';
      info.innerHTML = `<div class="source-info">
        <div class="source-name">Enlaces guardados</div>
        <div class="source-status"><span class="dot ok"></span>${savedLinksTotal} enlaces directos (siempre activos)</div>
      </div>`;
      list.append(info);
    }
  } catch (e) {
    list.innerHTML = `<p style="padding:20px;color:var(--accent)">${esc(e.message)}</p>`;
  }
}

// Dispositivo elegido la primera vez: se muestra en Configuración y se puede volver a elegir (pregunta al recargar)
$('#deviceName').textContent = { tv: 'TV', mobile: 'Celular o tablet', pc: 'Computador' }[ui.mode] || '';
$('#deviceChange').onclick = () => {
  try { localStorage.removeItem('ui'); } catch { /* sin almacenamiento */ }
  location.replace(location.pathname);
};

// ---------- Navegación ----------
window.addEventListener('popstate', () => {
  if (!player.hidden) return closePlayer(true);
  if (!modal.hidden) return closeModal(true);
});
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape') return;
  if (!player.hidden) {
    if (ui.mode !== 'tv') closePlayer();
    return;
  }
  if (drawer.classList.contains('open')) return closeDrawer();
  if (!modal.hidden) closeModal();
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
    ({ rows: homeRows } = await api(`/home?limit=24${disabledParam()}`));
    showRowsView();
  } catch (e) {
    $('#rows').innerHTML = '';
    const msg = $('#statusMsg');
    msg.hidden = false;
    msg.textContent = `No se pudo conectar con la API: ${e.message}`;
  }
  // Precarga del reproductor mientras el usuario elige qué ver, así el primer play es casi inmediato.
  // No se hace con ahorro de datos activado. Solo descarga de CDNs: no gasta límites de la API.
  if (!navigator.connection?.saveData && !androidApp) {
    const idle = window.requestIdleCallback || ((fn) => setTimeout(fn, 1500));
    idle(() => warmupPlayer({ audio: WARM_AUDIO }), { timeout: 4000 });
  }
})();
