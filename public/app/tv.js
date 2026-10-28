// TV (estilo NuvioTV): navegación con las flechas del control y la portada del inicio, que muestra el fondo,
// el logo y los datos del título enfocado. Consumo: el fondo y el logo salen de images.metahub.space (no tocan la
// API); la sinopsis usa la ficha (/movies|series/:id) solo si el foco se queda ~0,8 s en el título, y queda en la
// caché (memoria, service worker y la del Worker), igual que la precarga de fichas al pasar el ratón en el PC.
const $ = (sel, el = document) => el.querySelector(sel);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

const FOCUSABLE = 'button:not([disabled]), input, select, a[href], [tabindex="0"]';
const DIRS = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down' };
const BACK_KEYS = new Set(['Backspace', 'GoBack', 'BrowserBack']);
// Botón OK/centro del control: según el TV llega como Enter, Select o el código 23 de Android (DPAD_CENTER)
const OK_KEYS = new Set(['Enter', 'Select', 'Accept']);
const isOk = (e) => OK_KEYS.has(e.key) || e.keyCode === 23;
const DETAILS_DWELL_MS = 800;
const SLACK = 20; // px que un elemento puede montarse sobre el enfocado y aún contar como vecino
const HERO_DWELL_MS = 350; // al pasar rápido no se baja el fondo de cada tarjeta (los TV son lentos)

const rectOf = (el) => (el.closest('.toggle') || el).getBoundingClientRect();
const visible = (el) => {
  const r = rectOf(el);
  return r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden';
};

// Elemento más cercano en una dirección (para la ficha, la búsqueda, el panel de fuentes…)
function nearest(from, dir, list) {
  const a = rectOf(from);
  let best = null;
  let bestScore = Infinity;
  for (const el of list) {
    if (el === from) continue;
    const b = rectOf(el);
    let main;
    let cross;
    // Solo lo que empieza más allá del borde (con margen: el enfocado se agranda un poco y antes la tarjeta de la
    // fila de arriba quedaba "a la derecha" por medio píxel, y las flechas cambiaban de fila)
    if (dir === 'right' || dir === 'left') {
      main = dir === 'right' ? b.left - a.right : a.left - b.right;
      if (main < -SLACK) continue;
      cross = Math.max(0, Math.max(a.top, b.top) - Math.min(a.bottom, b.bottom));
    } else {
      main = dir === 'down' ? b.top - a.bottom : a.top - b.bottom;
      if (main < -SLACK) continue;
      cross = Math.max(0, Math.max(a.left, b.left) - Math.min(a.right, b.right));
    }
    const score = Math.max(main, 0) + cross * 3;
    if (score < bestScore) { bestScore = score; best = el; }
  }
  return best;
}

export function initTv({ getDetails, scope, onBack }) {
  document.documentElement.classList.add('tv');
  // El diseño mide 960×540 (lo que mide la web en Android TV); en navegadores de TV más grandes se agranda igual
  const fit = () => {
    document.documentElement.style.zoom = '';
    const z = Math.min(innerWidth / 960, innerHeight / 540);
    if (z > 1.15) document.documentElement.style.zoom = z.toFixed(3);
  };
  fit();
  addEventListener('resize', fit);
  const sidebar = $('#sidebar');
  let lastContent = null; // a dónde vuelve el foco al salir del menú

  // ---------- Filas del inicio ----------
  function focusCard(card) {
    const track = card.closest('.track');
    const row = card.closest('.row');
    const rows = $('#rows');
    card.focus({ preventScroll: true });
    const idx = [...track.children].indexOf(card);
    row.dataset.idx = idx;
    // Portadas de la pantalla y las 8 siguientes (las demás esperan: ver card() en app.js)
    for (const img of track.querySelectorAll('img[data-src]')) {
      if ([...track.children].indexOf(img.parentElement) > idx + 8) break;
      img.src = img.dataset.src;
      img.removeAttribute('data-src');
    }
    rows.querySelectorAll('.row.current').forEach((r) => r !== row && r.classList.remove('current'));
    row.classList.add('current');
    if (document.body.classList.contains('tv-home')) {
      // La fila enfocada arriba y la tarjeta enfocada siempre primera (también las últimas de la fila). La fila
      // se mueve con transform (lo hace la tarjeta de video, no el procesador): sin desplazamiento suave, que en
      // los TV encolaba cada flecha detrás de la animación
      rows.scrollTop = row.offsetTop;
      track.style.transform = `translateX(${-Math.max(0, card.offsetLeft - (track.padLeft ??= parseFloat(getComputedStyle(track).paddingLeft)))}px)`;
    } else {
      card.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }
  }
  function cardOfRow(row) {
    const cards = row.querySelectorAll('.track > .card');
    return cards[Math.min(Number(row.dataset.idx) || 0, cards.length - 1)];
  }

  // Lo que se puede elegir en la capa activa. En la página, solo en las partes a la vista (antes recorría también
  // las ~570 tarjetas ocultas del inicio en cada flecha de la búsqueda)
  function focusables(root = scope()) {
    const parts = root === document.body ? [$('#nav'), $('#rows'), $('#gridView')].filter((p) => p && !p.hidden) : [root];
    return parts.flatMap((p) => [...p.querySelectorAll(FOCUSABLE)]).filter((el) => visible(el) && !sidebar.contains(el));
  }

  function focusEl(el) {
    if (!el) return false;
    if (el.matches('#rows .card')) focusCard(el);
    else {
      el.focus({ preventScroll: true });
      // Lo primero de la ficha o de la búsqueda: arriba del todo (si no, al volver quedaban cortados el fondo y el
      // título); lo demás, solo lo justo para que se vea
      if (isFirst(el)) (el.closest('.modal') || document.scrollingElement).scrollTo(0, 0);
      else el.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }
    return true;
  }
  // Nada que elegir más arriba (sin contar la barra de arriba, que queda fija)
  function isFirst(el) {
    const top = rectOf(el).top;
    return !focusables().some((x) => x !== el && !x.closest('#nav') && rectOf(x).bottom <= top + 1);
  }

  function move(dir) {
    const active = document.activeElement;
    const root = scope();
    const inPage = root === document.body;
    // Sin foco en la capa activa, o en algo que no se elige (la ficha recién abierta): al primero
    if (!active || active === document.body || !root.contains(active) || !active.matches(FOCUSABLE)) return focusFirst();

    // Menú lateral: arriba/abajo entre opciones, derecha vuelve al contenido
    if (inPage && sidebar.contains(active)) {
      if (dir === 'right') return focusEl(lastContent?.isConnected && visible(lastContent) ? lastContent : firstContent());
      if (dir === 'left') return true;
      const items = [...sidebar.querySelectorAll('.sb-item')];
      return focusEl(items[items.indexOf(active) + (dir === 'down' ? 1 : -1)]) || true;
    }

    // Tarjetas de las filas: izquierda/derecha en la fila, arriba/abajo a la fila vecina (recuerda la posición)
    if (inPage && active.matches('#rows .track > .card')) {
      if (dir === 'left' || dir === 'right') {
        const next = dir === 'right' ? active.nextElementSibling : active.previousElementSibling;
        if (next) return focusCard(next);
        return dir === 'left' ? goSidebar() : true;
      }
      let row = active.closest('.row');
      do row = dir === 'down' ? row.nextElementSibling : row.previousElementSibling;
      while (row && !cardOfRow(row));
      if (row) return focusCard(cardOfRow(row));
      if (dir === 'up' && !$('#nav .search.open')) return true;
    }

    const next = nearest(active, dir, focusables(root));
    if (next) return focusEl(next);
    if (inPage && dir === 'left') return goSidebar();
    return true;
  }

  function goSidebar() {
    lastContent = document.activeElement;
    return focusEl(sidebar.querySelector('.sb-item.active') || sidebar.querySelector('.sb-item'));
  }
  function firstContent() {
    const root = scope();
    // Ficha o panel abiertos: lo primero es Reproducir (si ya está listo), luego lo primero que se pueda elegir
    if (root !== document.body) {
      const list = focusables(root);
      return list.find((el) => el.id === 'mPlay') || list[0];
    }
    const row = [...document.querySelectorAll('#rows .row')].find((r) => r.classList.contains('current')) || $('#rows .row');
    if (!$('#rows').hidden && row) return cardOfRow(row);
    return focusables().find((el) => !el.closest('#nav')) || focusables()[0];
  }
  function focusFirst() {
    if (focusEl(firstContent())) return true;
    // Ficha cargando (aún no hay nada que elegir): el foco se queda en ella, nunca en lo de atrás
    const root = scope();
    if (root !== document.body) return root.querySelector('.modal-card')?.focus({ preventScroll: true }), true;
    return goSidebar();
  }

  document.addEventListener('keydown', (e) => {
    if (!$('#player').hidden) return; // el reproductor maneja sus teclas
    const t = e.target;
    const typing = t.matches?.('input[type="search"], input[type="text"]');
    const dir = DIRS[e.key];
    if (dir) {
      // En el buscador, izquierda/derecha mueven el cursor del texto
      if (typing && (dir === 'left' || dir === 'right') && t.value) {
        const end = dir === 'right' ? t.selectionStart >= t.value.length : t.selectionStart <= 0;
        if (!end) return;
      }
      e.preventDefault();
      move(dir);
      return;
    }
    // OK: elige lo enfocado (las listas desplegables y el texto, como siempre). Mantenerlo apretado no repite
    if (isOk(e) && !typing && !t.matches?.('select')) {
      e.preventDefault();
      if (!e.repeat && t !== document.body && t.matches?.(FOCUSABLE)) t.click();
      else if (!e.repeat && !t.matches?.(FOCUSABLE)) focusFirst();
      return;
    }
    if (BACK_KEYS.has(e.key) && !typing) {
      e.preventDefault();
      if (!onBack() && !sidebar.contains(document.activeElement)) goSidebar();
    }
  });
  document.addEventListener('focusin', (e) => {
    if (!sidebar.contains(e.target) && e.target.closest?.('#main')) lastContent = e.target;
  });

  // ---------- Portada: fondo, logo y datos del título enfocado ----------
  const hero = $('#hero');
  let heroTimer = 0;
  let detailsTimer = 0;
  let shown = null;
  let layer = 0;

  function buildHero() {
    hero.style.backgroundImage = '';
    hero.innerHTML = `<div class="tv-bd"></div><div class="tv-bd"></div>
      <div class="tv-info"><div class="tv-head"></div><div class="tv-meta"></div><p class="tv-overview"></p></div>`;
  }

  function setBackdrop(url) {
    const layers = hero.querySelectorAll('.tv-bd');
    if (!layers.length) return;
    const img = new Image();
    img.onload = () => {
      if (!shown || shown.backdrop !== url) return;
      layer ^= 1;
      layers[layer].style.backgroundImage = `url("${url}")`;
      layers[layer].classList.add('on');
      layers[layer ^ 1].classList.remove('on');
    };
    img.onerror = () => {
      // Sin fondo en metahub: se prueba con el de la ficha (si llega) o se usa el póster
      if (shown?.backdrop === url && shown.item.poster && url !== shown.item.poster) {
        shown.backdrop = shown.item.poster;
        setBackdrop(shown.item.poster);
      }
    };
    img.src = url;
  }

  function head(item, logo) {
    const box = $('.tv-head', hero);
    box.innerHTML = logo ? `<img class="tv-logo" alt="${esc(item.title)}" src="${esc(logo)}">` : `<h1 class="tv-title">${esc(item.title)}</h1>`;
    const img = $('img', box);
    if (img) img.onerror = () => (box.innerHTML = `<h1 class="tv-title">${esc(item.title)}</h1>`);
  }

  // Como NuvioTV: "Película • Aventura • 2026" y debajo "1H 35M RESTANTES • IMDb 7,0" (o la duración)
  function meta(item, d) {
    const dot = '<i class="dot">•</i>';
    const line1 = [item.type === 'series' ? 'Serie' : 'Película', d?.genres?.[0], d?.year || item.year].filter(Boolean).map((t) => `<span>${esc(t)}</span>`);
    const cw = item.cw;
    let time = '';
    if (cw?.upNext) time = `Siguiente: T${cw.ep.season}:E${cw.ep.episode}`;
    else if (cw?.dur) time = `${hm(cw.dur - cw.pos)} restantes`;
    else if (cw?.ep) time = `T${cw.ep.season}:E${cw.ep.episode}`;
    else if (parseInt(d?.runtime, 10) > 0) time = hm(parseInt(d.runtime, 10) * 60);
    const line2 = [time && `<span>${esc(time)}</span>`, d?.rating && `<span><b class="imdb">IMDb</b> ${esc(String(d.rating).replace('.', ','))}</span>`].filter(Boolean);
    $('.tv-meta', hero).innerHTML = `<div class="l1">${line1.join(dot)}</div>${line2.length ? `<div class="l2">${line2.join(dot)}</div>` : ''}`;
  }
  const hm = (sec) => {
    const m = Math.max(1, Math.round(sec / 60));
    return m >= 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m}m`;
  };

  function show(item) {
    if (!$('.tv-info', hero)) buildHero();
    if (shown?.item === item) return;
    const tt = /^tt\d+$/.test(item.id) ? item.id : '';
    shown = { item, backdrop: tt ? `https://images.metahub.space/background/medium/${tt}/img` : item.poster || '' };
    const info = $('.tv-info', hero);
    info.classList.add('fading');
    setTimeout(() => {
      if (shown?.item !== item) return;
      head(item, tt ? `https://images.metahub.space/logo/medium/${tt}/img` : '');
      meta(item);
      $('.tv-overview', hero).textContent = '';
      info.classList.remove('fading');
    }, 120);
    if (shown.backdrop) setBackdrop(shown.backdrop);
    clearTimeout(detailsTimer);
    detailsTimer = setTimeout(async () => {
      try {
        const d = await getDetails(item);
        if (shown?.item !== item) return;
        meta(item, d);
        $('.tv-overview', hero).textContent = d.overview || '';
        if (!tt && d.logo) head(item, d.logo);
        if (d.backdrop && shown.backdrop !== d.backdrop && (!tt || shown.backdrop === item.poster)) {
          shown.backdrop = d.backdrop;
          setBackdrop(d.backdrop);
        }
      } catch { /* sin ficha: quedan título, año y fondo */ }
    }, DETAILS_DWELL_MS);
  }

  return {
    // Una tarjeta del inicio recibió el foco: la portada la muestra (con una pequeña espera al pasar rápido)
    cardFocused(item) {
      if (!document.body.classList.contains('tv-home')) return;
      clearTimeout(heroTimer);
      heroTimer = setTimeout(() => show(item), shown ? HERO_DWELL_MS : 0);
    },
    // Se dibujó el inicio (o Películas/Series): portada nueva y foco en la primera tarjeta
    home(rows) {
      document.body.classList.add('tv-home');
      shown = null;
      buildHero();
      hero.hidden = !rows.length;
      $('#rows').scrollTop = 0;
      const first = $('#rows .track > .card');
      if (first && !sidebar.contains(document.activeElement)) focusCard(first);
      else if (rows[0]?.items[0]) show(rows[0].items[0]);
    },
    leaveHome() {
      document.body.classList.remove('tv-home');
      clearTimeout(heroTimer);
      clearTimeout(detailsTimer);
      shown = null;
    },
    focusFirst,
    focus: focusEl,
  };
}
