// Controles del reproductor, con tres modos según el dispositivo:
//   pc     → controles al mover el ratón, atajos de teclado, volumen con deslizador
//   mobile → tocar para mostrar/ocultar, doble toque a los lados ±10 s, panel inferior, pantalla completa
//   tv     → control remoto (flechas, OK, Atrás), foco visible, botones y letra grandes
// El motor (mkv-player.js) es el mismo para los tres.

const TV_UA = /SMART-TV|SmartTV|Tizen|Web0S|webOS|NetCast|BRAVIA|AFT[A-Z]|Android TV|GoogleTV|CrKey|HbbTV|Roku|Viera|AppleTV|PhilipsTV|VIDAA|Hisense/i;

export function detectMode() {
  const forced = new URLSearchParams(location.search).get('ui');
  try {
    if (forced) localStorage.setItem('ui', forced === 'auto' ? '' : forced);
  } catch { /* sin almacenamiento */ }
  let saved = null;
  try { saved = localStorage.getItem('ui'); } catch { /* sin almacenamiento */ }
  const mode = forced && forced !== 'auto' ? forced : saved;
  if (['pc', 'mobile', 'tv'].includes(mode)) return mode;
  if (TV_UA.test(navigator.userAgent)) return 'tv';
  // App de Android en un TV: su navegador no dice "TV" y a veces declara un ratón. Sin "Mobile" ni pantalla táctil, es un TV
  if (/TVChileApp\//.test(navigator.userAgent) && !/Mobile/.test(navigator.userAgent) && !matchMedia('(any-pointer: coarse)').matches) return 'tv';
  // Sin pantalla táctil ni ratón: un TV con control remoto (p. ej. la app de Android en Android TV, cuyo navegador no dice "TV")
  if (!matchMedia('(any-pointer: coarse)').matches && !matchMedia('(any-pointer: fine)').matches) return 'tv';
  if (matchMedia('(pointer: coarse)').matches && !matchMedia('(any-pointer: fine)').matches) return 'mobile';
  return 'pc';
}

const fmt = (s) => {
  if (!Number.isFinite(s) || s < 0) s = 0;
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = Math.floor(s % 60);
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

const ICON = {
  play: '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg>',
  pause: '<svg viewBox="0 0 24 24"><path d="M6 5h4v14H6zm8 0h4v14h-4z"/></svg>',
  back10: '<svg viewBox="0 0 24 24"><path d="M12 5V2L7 6l5 4V7a6 6 0 1 1-6 6H4a8 8 0 1 0 8-8z"/><text x="12" y="16" font-size="6.5" text-anchor="middle" font-weight="700">10</text></svg>',
  fwd10: '<svg viewBox="0 0 24 24"><path d="M12 5V2l5 4-5 4V7a6 6 0 1 0 6 6h2a8 8 0 1 1-8-8z"/><text x="12" y="16" font-size="6.5" text-anchor="middle" font-weight="700">10</text></svg>',
  vol: '<svg viewBox="0 0 24 24"><path d="M4 9v6h4l5 5V4L8 9zm12.5 3A4.5 4.5 0 0 0 14 8v8a4.5 4.5 0 0 0 2.5-4zM14 3.2v2.1a7 7 0 0 1 0 13.4v2.1a9 9 0 0 0 0-17.6z"/></svg>',
  mute: '<svg viewBox="0 0 24 24"><path d="M4 9v6h4l5 5V4L8 9zm12.6 3 2.7-2.7-1.4-1.4-2.7 2.7-2.7-2.7-1.4 1.4 2.7 2.7-2.7 2.7 1.4 1.4 2.7-2.7 2.7 2.7 1.4-1.4z"/></svg>',
  audio: '<svg viewBox="0 0 24 24"><path d="M4 4h16v12H5.2L4 17.2zm-2-2v20l4-4h16V2zm4 4h12v2H6zm0 3h9v2H6zm0 3h7v2H6z"/></svg>',
  full: '<svg viewBox="0 0 24 24"><path d="M5 5h5v2H7v3H5zm9 0h5v5h-2V7h-3zM5 14h2v3h3v2H5zm12 0h2v5h-5v-2h3z"/></svg>',
  exitFull: '<svg viewBox="0 0 24 24"><path d="M8 5h2v5H5V8h3zm6 0h2v3h3v2h-5zM5 14h5v5H8v-3H5zm9 0h5v2h-3v3h-2z"/></svg>',
  close: '<svg viewBox="0 0 24 24"><path d="M19 6.4 17.6 5 12 10.6 6.4 5 5 6.4 10.6 12 5 17.6 6.4 19l5.6-5.6 5.6 5.6 1.4-1.4-5.6-5.6z"/></svg>',
  arrowBack: '<svg viewBox="0 0 24 24"><path d="M20 11H7.8l5.6-5.6L12 4l-8 8 8 8 1.4-1.4L7.8 13H20z"/></svg>',
};

// Teclas de control remoto (varían según la marca de TV)
const KEY = {
  back: ['Escape', 'Backspace', 'GoBack', 'BrowserBack'],
  backCodes: [8, 27, 461, 10009, 166],
  playPause: ['MediaPlayPause', ' ', 'k', 'K'],
  playPauseCodes: [179, 415, 19, 463],
  ff: ['MediaFastForward'],
  ffCodes: [417, 228],
  rw: ['MediaRewind'],
  rwCodes: [412, 227],
};

// Subtítulos VTT o SRT → [{ start, end, text }]
export function parseCues(text) {
  const secs = (x) => { const m = /(?:(\d+):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})/.exec(x || ''); return m ? (m[1] || 0) * 3600 + m[2] * 60 + +m[3] + `${m[4]}00`.slice(0, 3) / 1000 : null; };
  return String(text || '').replace(/\r/g, '').split(/\n{2,}/).flatMap((b) => {
    const lines = b.split('\n');
    const i = lines.findIndex((l) => l.includes('-->'));
    if (i < 0) return [];
    const [a, z] = lines[i].split('-->');
    const [start, end] = [secs(a), secs(z)];
    const t = lines.slice(i + 1).join('\n').replace(/\{[^}]*\}|<[^>]+>/g, '').trim();
    return start === null || end === null || !t ? [] : [{ start, end, text: t }];
  });
}
// Nombre en español de un subtítulo
function subLabel(name, lang) {
  const x = `${lang || ''} ${name || ''}`;
  if (/^(es|spa)|spanish|español/i.test(x.trim())) return /latin|419|mx/i.test(x) ? 'Español (Latinoamérica)' : /europ|castil|castell|es-es|spain|españa/i.test(x) ? 'Español (España)' : 'Español';
  let n = '';
  try { n = lang ? new Intl.DisplayNames(['es'], { type: 'language' }).of(lang) : ''; } catch { /* código raro */ }
  if (!n || n === lang) return name || lang || 'Subtítulos';
  return n[0].toUpperCase() + n.slice(1) + (/\b(cc|sdh)\b/i.test(name || '') ? ' · CC' : '');
}

export class PlayerUI {
  constructor(root, { mode, onClose, onVideoError, onQuality, onAudio, onPickDeclared }) {
    this.root = root;
    this.mode = mode;
    this.onClose = onClose;
    this.onVideoError = onVideoError;
    this.onAudio = onAudio; // la pista elegida (la app la recuerda al cambiar de calidad o de servidor)
    this.onPickDeclared = onPickDeclared; // elegir una pista que el <video> no deja cambiar (la app usa el motor)
    this.declared = []; // pistas que la API leyó del archivo (con <video> nativo, Chrome no las informa)
    this.declaredActive = 0;
    this.onQuality = onQuality || (() => {});
    this.qualities = []; // [{ q, label }] que ofrece este equipo
    this.quality = 0; // calidad máxima elegida (la app la pasa a la API)
    this.engine = null;
    this.volume = 1;
    this.muted = false;
    try {
      this.volume = Number(localStorage.getItem('volume') ?? 1);
      this.muted = localStorage.getItem('muted') === '1';
    } catch { /* sin almacenamiento */ }
    this.build();
    this.bind();
  }

  // ---------- Estructura ----------
  build() {
    const r = this.root;
    r.className = `pl pl--${this.mode}`;
    r.innerHTML = `
      <video playsinline preload="auto"></video>
      <div class="pl-subs" aria-hidden="true"><span></span></div>
      <div class="pl-shade"></div>
      <div class="pl-top">
        <button class="pl-btn pl-exit" data-act="close" aria-label="Cerrar reproductor">${this.mode === 'pc' ? ICON.close : ICON.arrowBack}</button>
        <div class="pl-title"></div>
      </div>
      <div class="pl-center">
        <button class="pl-btn pl-big pl-skip" data-act="back10" aria-label="Retroceder 10 segundos">${ICON.back10}</button>
        <button class="pl-btn pl-big pl-main" data-act="toggle" aria-label="Reproducir o pausar">${ICON.play}</button>
        <button class="pl-btn pl-big pl-skip" data-act="fwd10" aria-label="Adelantar 10 segundos">${ICON.fwd10}</button>
      </div>
      <div class="pl-ripple pl-ripple--left">${ICON.back10}<span>-10 s</span></div>
      <div class="pl-ripple pl-ripple--right">${ICON.fwd10}<span>+10 s</span></div>
      <div class="pl-bottom">
        <div class="pl-progress">
          <div class="pl-track"><div class="pl-buffered"></div><div class="pl-played"></div></div>
          <input class="pl-seek" type="range" min="0" max="0" step="0.1" value="0" aria-label="Posición">
          <div class="pl-preview" hidden></div>
        </div>
        <div class="pl-row">
          <button class="pl-btn pl-play" data-act="toggle" aria-label="Reproducir o pausar">${ICON.play}</button>
          <button class="pl-btn" data-act="back10" aria-label="Retroceder 10 segundos">${ICON.back10}</button>
          <button class="pl-btn" data-act="fwd10" aria-label="Adelantar 10 segundos">${ICON.fwd10}</button>
          <div class="pl-volume">
            <button class="pl-btn pl-mute" data-act="mute" aria-label="Silenciar">${ICON.vol}</button>
            <input class="pl-vol" type="range" min="0" max="1" step="0.05" aria-label="Volumen">
          </div>
          <div class="pl-time"><span class="pl-cur">0:00</span><span class="pl-sep"> / </span><span class="pl-dur">0:00</span></div>
          <div class="pl-spacer"></div>
          <button class="pl-btn pl-audio-btn" data-act="audio" aria-label="Audio, subtítulos y calidad" hidden>${ICON.audio}<span class="pl-btn-label">Audio y calidad</span></button>
          <button class="pl-btn pl-full" data-act="full" aria-label="Pantalla completa">${ICON.full}</button>
        </div>
      </div>
      <div class="pl-menu" role="dialog" aria-label="Audio, subtítulos y calidad" hidden>
        <div class="pl-menu-col"><div class="pl-menu-title">Audio</div><div class="pl-menu-list"></div></div>
        <div class="pl-menu-col pl-subs-col"><div class="pl-menu-title">Subtítulos</div><div class="pl-subs-list"></div></div>
        <div class="pl-menu-col pl-quality-col"><div class="pl-menu-title">Calidad</div><div class="pl-quality-list"></div></div>
      </div>
      <div class="pl-loading"><div class="pl-spinner"></div><p class="pl-status">Cargando…</p></div>
      <button class="pl-unmute" data-act="unmute" hidden>${ICON.mute}<span>Toca para activar el sonido</span></button>
      <div class="pl-error" hidden>
        <h3>No se pudo reproducir</h3>
        <p class="pl-error-msg"></p>
        <div class="pl-error-actions">
          <a class="pl-btn-text pl-error-action" hidden></a>
          <button class="pl-btn-text pl-copy" data-act="copy">Copiar enlace</button>
          <a class="pl-btn-text pl-vlc">Abrir en VLC</a>
          <button class="pl-btn-text" data-act="close">Volver</button>
        </div>
      </div>`;
    const $ = (s) => r.querySelector(s);
    this.video = $('video');
    this.el = {
      title: $('.pl-title'), seek: $('.pl-seek'), played: $('.pl-played'), buffered: $('.pl-buffered'),
      preview: $('.pl-preview'), cur: $('.pl-cur'), dur: $('.pl-dur'), vol: $('.pl-vol'),
      mute: $('.pl-mute'), audioBtn: $('.pl-audio-btn'), full: $('.pl-full'), menu: $('.pl-menu'),
      menuList: $('.pl-menu-list'), subsList: $('.pl-subs-list'), subsCol: $('.pl-subs-col'), qualityList: $('.pl-quality-list'), qualityCol: $('.pl-quality-col'), subs: $('.pl-subs span'), loading: $('.pl-loading'), status: $('.pl-status'), error: $('.pl-error'),
      errorMsg: $('.pl-error-msg'), vlc: $('.pl-vlc'), copy: $('.pl-copy'), errorAction: $('.pl-error-action'),
      playBtns: r.querySelectorAll('[data-act="toggle"]'), center: $('.pl-center'),
      rippleL: $('.pl-ripple--left'), rippleR: $('.pl-ripple--right'), unmute: $('.pl-unmute'),
    };
    this.el.vol.value = this.volume;
    // En celular y TV el volumen lo manejan los botones físicos; en TV tampoco hay pantalla completa
    if (this.mode !== 'pc') this.el.vol.hidden = true;
    if (this.mode === 'tv') this.el.full.hidden = true;
  }

  // ---------- Ciclo de vida ----------
  open(title) {
    this.el.title.textContent = title;
    this.root.hidden = false;
    this.hideError();
    this.closeMenu();
    this.setStatus('Cargando…');
    this.updateTime();
    this.showControls();
    // Celular: pantalla completa y horizontal (debe ocurrir dentro del toque del usuario)
    if (this.mode === 'mobile') this.enterFullscreen(true);
    if (this.mode === 'tv') requestAnimationFrame(() => this.focusDefault());
  }

  close() {
    this.video.pause();
    this.attach(null);
    this.video.removeAttribute('src');
    this.video.load();
    this.root.hidden = true;
    this.root.classList.remove('pl-rotated');
    this.closeMenu();
    if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
    screen.orientation?.unlock?.();
  }

  // hls.js activo (sus pistas de audio van al menú); null al cerrar
  setHls(hls) {
    this.hls = hls;
    if (!hls) { this.setSideSubs([]); this.setOutside(null); }
    this.renderTracks();
  }

  // 28-12 (pedido del usuario: «todas las fuentes, todos sus subtítulos»): los que la fuente entrega aparte del video
  // ([{ url, lang, label }]). Se baja solo el que se elige y los dibuja la página (renderSubtitle)
  setSideSubs(list) {
    this.sideList = (list || []).filter((x) => /^https:/.test(x.url || ''));
    this.side = null;
    this.renderTracks();
  }

  // 28-12: español e inglés para los videos que no los traen, calzados solos (subsync.js). get(lang, show, alive) llama a
  // show(frases) al tiro y otra vez si el sonido las corrige (null: no calzan); has() dice qué idiomas hay (se pregunta al abrir el menú)
  setOutside(o) {
    this.outside = o;
    this.outPick = null;
    this.outLangs = [];
    this.outAsked = false;
    this.outText('');
  }

  outText(t) { this.outMsg = t; this.lastSub = null; this.renderSubtitle(); }

  async askOutside() {
    if (!this.outside || this.outAsked) return;
    this.outAsked = true;
    const o = this.outside;
    o.warm();
    const l = await o.has().catch(() => []);
    if (o === this.outside) { this.outLangs = l; this.renderTracks(); }
  }

  async pickOutside(lang) {
    const o = this.outside;
    const mine = (this.outPick = { lang });
    this.side = mine;
    this.startSubtitles();
    const alive = () => this.outPick === mine && this.side === mine;
    const slow = setTimeout(() => { if (alive() && !mine.cues) this.outText('Preparando subtítulos…'); }, 1200);
    await o.get(lang, (cues) => { if (!alive()) return; mine.cues = cues; clearTimeout(slow); this.outText(''); }, alive).catch(() => null);
    clearTimeout(slow);
    if (!alive() || mine.cues) return;
    this.side = null;
    this.outPick = null;
    this.outLangs = (this.outLangs || []).filter((x) => x !== lang); // no se ofrece de nuevo
    this.outText('Subtítulos no disponibles para este video');
    setTimeout(() => { if (this.outMsg.startsWith('Subtítulos no')) this.outText(''); }, 5000);
    this.renderTracks();
  }

  async pickSide(t) {
    this.side = t;
    this.startSubtitles();
    if (!t || t.cues) return;
    t.cues = [];
    const text = await fetch(t.url).then((r) => (r.ok ? r.text() : '')).catch(() => '');
    t.cues = parseCues(text);
  }

  // Subtítulos sin el motor: los de la lista HLS (los dibuja hls.js o el navegador) y los que vienen aparte
  plainSubs() {
    const out = [];
    const native = this.video.textTracks ? [...this.video.textTracks].filter((t) => /^(subtitles|captions)$/.test(t.kind)) : [];
    if (this.hls) (this.hls.subtitleTracks || []).forEach((t, i) => out.push({ label: subLabel(t.name, t.lang), active: this.hls.subtitleTrack === i && this.hls.subtitleDisplay, pick: () => { this.hls.subtitleDisplay = true; this.hls.subtitleTrack = i; } }));
    else native.forEach((t) => out.push({ label: subLabel(t.label, t.language), active: t.mode === 'showing', pick: () => { t.mode = 'showing'; } }));
    (this.sideList || []).forEach((t) => out.push({ label: subLabel(t.label, t.lang), active: this.side === t, pick: () => this.pickSide(t) }));
    const name = { es: 'Español', en: 'Inglés' };
    for (const l of [...(this.outLangs || [])].reverse()) if (!out.some((x) => x.label.startsWith(name[l]))) out.unshift({ label: name[l], active: Boolean(this.outPick) && this.outPick.lang === l, pick: () => this.pickOutside(l) });
    this.plainOff = () => {
      this.outPick = null;
      this.outMsg = '';
      if (this.hls) { this.hls.subtitleTrack = -1; this.hls.subtitleDisplay = false; }
      native.forEach((t) => (t.mode = 'disabled'));
      this.side = null;
    };
    return out;
  }

  // Pistas que la API leyó del archivo, para el <video> nativo (Chrome no informa las suyas)
  setDeclaredAudio(list, active = 0) {
    this.declared = list || [];
    this.declaredActive = active || 0;
    this.renderTracks();
  }

  // Motor activo (null = reproducción nativa del <video>)
  attach(engine) {
    this.engine = engine;
    this.declared = [];
    this.el.unmute.hidden = true;
    if (engine) {
      engine.onBuffering = (on) => (on ? this.setStatus('') : this.hideLoading());
      engine.onNeedsGesture = () => (this.el.unmute.hidden = false);
      engine.setVolume(this.volume);
      engine.setMuted(this.muted);
      this.video.muted = false;
    } else {
      this.video.volume = this.volume;
      this.video.muted = this.muted;
    }
    this.renderVolume();
    this.renderTracks();
    this.lastSub = null;
    this.el.subs.textContent = '';
    this.el.subs.parentElement.classList.remove('on');
    if (engine) this.startSubtitles();
    else cancelAnimationFrame(this.subRaf);
  }

  setStatus(msg) {
    this.el.status.textContent = msg;
    this.el.loading.hidden = false;
  }

  hideLoading() {
    this.el.loading.hidden = true;
  }

  // action: { label, href } — un botón extra (ej. "Instalar la extensión")
  showError(msg, directUrl, action = null) {
    this.hideLoading();
    this.el.error.hidden = false;
    this.el.errorMsg.textContent = msg;
    this.el.errorAction.hidden = !action;
    if (action) Object.assign(this.el.errorAction, { textContent: action.label, href: action.href, target: '_blank', rel: 'noopener' });
    this.directUrl = directUrl || '';
    this.el.copy.hidden = !directUrl || this.mode === 'tv';
    this.el.vlc.hidden = !directUrl || this.mode === 'tv';
    this.el.vlc.href = directUrl ? `vlc://${directUrl}` : '#';
    if (this.mode === 'tv') this.el.error.querySelector('[data-act="close"]').focus();
  }

  hideError() {
    this.el.error.hidden = true;
  }

  // ---------- Acciones ----------
  toggle() {
    // Pausa pedida durante una recarga: ya no se reanuda solo
    if (this.engine?.cancelHold()) return this.syncPlay();
    if (this.video.paused) this.video.play().catch(() => {});
    else this.video.pause();
  }

  // ---------- Saltos (15-12, REGLA 8 de AGENTS.md; como la app de Android) ----------
  // Fuera de lo cargado, los toques seguidos de ±10 s se juntan en UN salto (0,4 s; antes cada toque saltaba y cortaba lo
  // que se bajaba para el anterior) y, con hls.js, el salto va al comienzo de trozo más cercano (a no más de 5 s ni de la
  // mitad del salto): así parte con mucho menos video bajado y sin decodificar de más. Dentro de lo cargado, exacto
  inBuffer(t) {
    const b = this.video.buffered;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= t && b.end(i) >= t + 0.5) return true;
    return false;
  }

  snapTo(cur, t) {
    const h = this.hls;
    const lvl = h ? (h.currentLevel >= 0 ? h.currentLevel : h.loadLevel) : -1;
    const frags = h?.levels?.[lvl]?.details?.fragments;
    if (!frags?.length || this.inBuffer(t)) return t;
    const tol = Math.min(5, Math.abs(t - cur) / 2);
    let lo = 0, hi = frags.length - 1;
    while (lo < hi) { const m = (lo + hi + 1) >> 1; if (frags[m].start <= t) lo = m; else hi = m - 1; }
    let best = t, bd = Infinity;
    for (let i = Math.max(0, lo - 1); i <= Math.min(frags.length - 1, lo + 1); i++) {
      const d = Math.abs(frags[i].start - t);
      if (d <= tol && d < bd) { bd = d; best = frags[i].start + 0.05; } // un pelo adentro del trozo (hls.js no pide el anterior)
    }
    return best;
  }

  seekTo(t) {
    const v = this.video;
    const max = Number.isFinite(v.duration) ? v.duration - 0.5 : Infinity;
    const x = Math.max(0, Math.min(max, t));
    v.currentTime = this.snapTo(v.currentTime, x);
    this.updateTime();
  }

  skip(sec) {
    const v = this.video;
    const max = Number.isFinite(v.duration) ? v.duration - 0.5 : Infinity;
    const base = this.tapTarget ?? v.currentTime;
    const t = Math.max(0, Math.min(max, base + sec));
    clearTimeout(this.tapTimer);
    if (this.tapTarget == null && this.inBuffer(t)) v.currentTime = t;
    else {
      this.tapTarget = t;
      this.tapTimer = setTimeout(() => { const x = this.tapTarget; this.tapTarget = null; if (x != null) this.seekTo(x); }, 400);
    }
    this.updateTime();
  }

  setVolume(x) {
    this.volume = Math.min(1, Math.max(0, x));
    if (this.volume > 0) this.muted = false;
    this.applyVolume();
  }

  toggleMute() {
    this.muted = !this.muted;
    this.applyVolume();
  }

  applyVolume() {
    if (this.engine) {
      this.engine.setVolume(this.volume);
      this.engine.setMuted(this.muted);
    } else {
      this.video.volume = this.volume;
      this.video.muted = this.muted;
    }
    try {
      localStorage.setItem('volume', String(this.volume));
      localStorage.setItem('muted', this.muted ? '1' : '0');
    } catch { /* sin almacenamiento */ }
    this.renderVolume();
  }

  renderVolume() {
    const silent = this.muted || this.volume === 0;
    this.el.mute.innerHTML = silent ? ICON.mute : ICON.vol;
    this.el.mute.setAttribute('aria-label', silent ? 'Activar sonido' : 'Silenciar');
    this.el.vol.value = this.muted ? 0 : this.volume;
    this.el.vol.style.setProperty('--p', `${(this.muted ? 0 : this.volume) * 100}%`);
  }

  async enterFullscreen(landscape) {
    try {
      if (!document.fullscreenElement) await this.root.requestFullscreen?.({ navigationUI: 'hide' });
      if (landscape) await screen.orientation?.lock?.('landscape').catch(() => {});
    } catch { /* el navegador no lo permite */ }
    if (landscape) this.forceLandscape();
  }

  // Celular: el reproductor siempre en horizontal. Si el navegador no permite bloquear la
  // orientación (iPhone, algunos Android), se dibuja girado 90° mientras el teléfono esté vertical.
  forceLandscape() {
    if (this.mode !== 'mobile' || this.root.hidden) return;
    const portrait = window.innerHeight > window.innerWidth;
    this.root.classList.toggle('pl-rotated', portrait);
  }

  toggleFullscreen() {
    if (document.fullscreenElement) document.exitFullscreen?.();
    else this.enterFullscreen(this.mode === 'mobile');
  }

  // ---------- Pistas de audio ----------
  tracks() {
    if (this.engine) {
      return this.engine.audioTracks.map((t) => ({ id: t.index, label: t.label, active: t === this.engine.as }));
    }
    // HLS con hls.js: sus pistas de audio (idiomas del m3u8)
    if (this.hls) {
      return (this.hls.audioTracks || []).map((t, i) => ({ id: i, label: t.name || t.lang || `Pista ${i + 1}`, active: i === this.hls.audioTrack }));
    }
    const list = this.video.audioTracks ? [...this.video.audioTracks] : [];
    if (list.length) return list.map((t, i) => ({ id: i, label: t.label || t.language || `Pista ${i + 1}`, active: t.enabled }));
    return this.declared.map((t, i) => ({ id: `d${i}`, label: t.name || t.lang || `Audio ${i + 1}`, active: i === this.declaredActive }));
  }

  renderTracks() {
    const item = (label, active, onclick) => {
      const b = document.createElement('button');
      b.className = `pl-menu-item${active ? ' active' : ''}`;
      b.innerHTML = `<span class="pl-check">${active ? '✓' : ''}</span>`;
      b.append(label);
      b.onclick = onclick;
      return b;
    };
    const list = this.tracks();
    const subs = this.engine?.subtitleTracks || [];
    const plain = this.engine ? [] : this.plainSubs();
    this.el.audioBtn.hidden = !list.length && !subs.length && !plain.length && !this.outside && this.qualities.length < 2;
    this.el.qualityCol.hidden = this.qualities.length < 2;
    this.el.qualityList.replaceChildren(
      ...this.qualities.map((o) => item(o.label, o.q === this.quality, () => this.selectQuality(o.q))),
    );
    this.el.menuList.replaceChildren(...list.map((t) => item(t.label, t.active, () => this.selectTrack(t.id))));
    this.el.subsCol.hidden = !subs.length && !plain.length;
    const current = this.engine?.subtitle;
    this.el.subsList.replaceChildren(
      item('Desactivados', !current && !plain.some((t) => t.active), () => (this.engine ? this.selectSubtitle(null) : this.selectPlain(null))),
      ...plain.map((t) => item(t.label, t.active, () => this.selectPlain(t))),
      ...subs.map((t) => item(t.label, t === current, () => this.selectSubtitle(t.index))),
    );
  }

  // Calidad máxima: la elige el usuario; la app vuelve a pedir el enlace en el mismo punto
  setQualities(list, current) {
    this.qualities = list;
    this.quality = current;
    this.renderTracks();
  }

  selectQuality(q) {
    this.closeMenu();
    if (q === this.quality) return;
    this.quality = q;
    this.renderTracks();
    this.onQuality(q);
  }

  selectPlain(t) {
    this.plainOff?.();
    t?.pick();
    this.lastSub = null;
    this.renderSubtitle();
    this.renderTracks();
    this.closeMenu();
  }

  selectSubtitle(index) {
    this.engine?.setSubtitle(index);
    this.lastSub = null; // fuerza a redibujar
    this.renderSubtitle();
    this.renderTracks();
    this.closeMenu();
  }

  // Dibuja los subtítulos al ritmo de la pantalla (solo mientras hay un motor con subtítulos)
  startSubtitles() {
    cancelAnimationFrame(this.subRaf);
    const tick = () => {
      this.renderSubtitle();
      if ((this.engine || this.side || this.outMsg) && !this.root.hidden) this.subRaf = requestAnimationFrame(tick);
    };
    tick();
  }

  // También se llama en timeupdate/seeked: respaldo si el navegador frena requestAnimationFrame (TVs, segundo plano)
  renderSubtitle() {
    const now = this.video.currentTime;
    const text = this.engine?.subtitle ? this.engine.subtitleAt(now)
      : this.side && !this.engine ? (this.side.cues || []).filter((q) => q.start <= now && q.end > now).map((q) => q.text).join('\n') || this.outMsg || '' : this.outMsg || '';
    if (text === this.lastSub) return;
    this.lastSub = text;
    this.el.subs.textContent = text;
    this.el.subs.parentElement.classList.toggle('on', Boolean(text));
  }

  async selectTrack(id) {
    if (typeof id === 'string' && id.startsWith('d')) {
      const i = Number(id.slice(1));
      this.closeMenu();
      if (i !== this.declaredActive) this.onPickDeclared?.(this.declared[i]);
      return;
    }
    if (this.engine) {
      await this.engine.setAudioTrack(id);
      if (this.engine.as) this.onAudio?.({ lang: this.engine.as.lang, title: this.engine.as.title });
    } else if (this.hls) {
      this.hls.audioTrack = id;
      const t = this.hls.audioTracks?.[id];
      if (t) this.onAudio?.({ lang: t.lang, title: t.name });
    } else if (this.video.audioTracks) [...this.video.audioTracks].forEach((t, i) => (t.enabled = i === id));
    this.renderTracks();
    this.closeMenu();
  }

  openMenu() {
    this.askOutside();
    this.renderTracks();
    this.el.menu.hidden = false;
    this.root.classList.add('menu-open');
    this.showControls(true);
    const active = this.el.menuList.querySelector('.active') || this.el.menuList.firstElementChild;
    if (this.mode !== 'mobile') active?.focus();
  }

  closeMenu() {
    this.el.menu.hidden = true;
    this.root.classList.remove('menu-open');
  }

  // ---------- Mostrar / ocultar controles ----------
  showControls(sticky = false) {
    if (!this.root.classList.contains('ui-visible')) this.revealedAt = Date.now();
    this.root.classList.add('ui-visible');
    clearTimeout(this.hideTimer);
    if (!sticky) this.hideTimer = setTimeout(() => this.hideControls(), this.mode === 'tv' ? 5000 : 3000);
  }

  hideControls() {
    if (this.video.paused || !this.el.menu.hidden || this.dragging) return;
    this.root.classList.remove('ui-visible');
    if (this.mode === 'tv') this.root.focus();
  }

  focusDefault() {
    this.root.querySelector('.pl-row .pl-play')?.focus();
  }

  // ---------- Tiempo y progreso ----------
  updateTime() {
    const v = this.video;
    const d = Number.isFinite(v.duration) ? v.duration : 0;
    const t = this.dragging ? Number(this.el.seek.value) : (this.tapTarget ?? v.currentTime);
    this.el.seek.max = String(d);
    if (!this.dragging) this.el.seek.value = String(t);
    this.el.cur.textContent = fmt(t);
    this.el.dur.textContent = this.mode === 'mobile' ? `-${fmt(d - t)}` : fmt(d);
    this.el.played.style.width = d ? `${(t / d) * 100}%` : '0';
    let end = 0;
    const b = v.buffered;
    for (let i = 0; i < b.length; i++) if (b.start(i) <= v.currentTime + 0.5 && b.end(i) > end) end = b.end(i);
    this.el.buffered.style.width = d ? `${(Math.min(end, d) / d) * 100}%` : '0';
  }

  // ---------- Eventos ----------
  bind() {
    const v = this.video;
    const r = this.root;
    r.tabIndex = -1;

    // Botones
    r.addEventListener('click', (e) => {
      const b = e.target.closest('[data-act]');
      if (!b) return;
      e.stopPropagation();
      // Celular: un toque en un botón que acaba de aparecer era para mostrar los controles, no para pulsarlo
      if (this.mode === 'mobile' && Date.now() - (this.revealedAt || 0) < 350 && b.closest('.pl-center, .pl-bottom')) return;
      const act = b.dataset.act;
      if (act === 'toggle') this.toggle();
      else if (act === 'back10') this.skip(-10);
      else if (act === 'fwd10') this.skip(10);
      else if (act === 'mute') this.toggleMute();
      else if (act === 'full') this.toggleFullscreen();
      else if (act === 'audio') (this.el.menu.hidden ? this.openMenu() : this.closeMenu());
      else if (act === 'close') this.onClose();
      else if (act === 'unmute') {
        this.onUnmute?.();
        this.el.unmute.hidden = true;
      }
      else if (act === 'copy') navigator.clipboard?.writeText(this.directUrl).catch(() => prompt('Copia el enlace:', this.directUrl));
      this.showControls();
    });

    // Estado del video
    const syncPlay = (this.syncPlay = () => {
      const paused = v.paused && !this.engine?.autoPaused; // una recarga no cuenta como pausa
      const icon = paused ? ICON.play : ICON.pause;
      this.el.playBtns.forEach((b) => (b.innerHTML = icon));
      r.classList.toggle('paused', paused);
      if (paused) this.showControls(true);
      else this.showControls();
    });
    v.addEventListener('play', syncPlay);
    v.addEventListener('pause', syncPlay);
    v.addEventListener('playing', () => this.hideLoading());
    v.addEventListener('waiting', () => this.setStatus(''));
    v.addEventListener('timeupdate', () => {
      this.updateTime();
      this.renderSubtitle();
    });
    v.addEventListener('seeked', () => this.renderSubtitle());
    v.addEventListener('durationchange', () => this.updateTime());
    v.addEventListener('progress', () => this.updateTime());
    v.addEventListener('error', () => {
      if (v.getAttribute('src')) this.onVideoError?.('Este dispositivo no soporta el formato de este video.');
    });
    document.addEventListener('fullscreenchange', () => {
      this.el.full.innerHTML = document.fullscreenElement ? ICON.exitFull : ICON.full;
    });

    // Barra de progreso
    const seek = this.el.seek;
    seek.addEventListener('input', () => {
      this.dragging = true;
      const d = Number(seek.max) || 1;
      const t = Number(seek.value);
      this.el.preview.hidden = false;
      this.el.preview.textContent = fmt(t);
      this.el.preview.style.left = `${(t / d) * 100}%`;
      this.updateTime();
      this.showControls(true);
    });
    seek.addEventListener('change', () => {
      this.dragging = false;
      this.el.preview.hidden = true;
      this.seekTo(Number(seek.value)); // 15-12: al comienzo de trozo más cercano (REGLA 8)
      this.showControls();
    });

    // Volumen (PC)
    this.el.vol.addEventListener('input', () => this.setVolume(Number(this.el.vol.value)));

    // Clic fuera del menú lo cierra
    r.addEventListener('pointerdown', (e) => {
      if (!this.el.menu.hidden && !e.target.closest('.pl-menu, .pl-audio-btn')) this.closeMenu();
    });

    if (this.mode === 'pc') this.bindPc();
    if (this.mode === 'mobile') this.bindMobile();
    if (this.mode === 'tv') this.bindTv();
  }

  bindPc() {
    const r = this.root;
    r.addEventListener('mousemove', () => this.showControls());
    // Clic en el video: pausa/reproduce; doble clic: pantalla completa
    r.addEventListener('click', (e) => {
      if (e.target === this.video || e.target.classList.contains('pl-shade')) this.toggle();
    });
    r.addEventListener('dblclick', (e) => {
      if (e.target === this.video || e.target.classList.contains('pl-shade')) this.toggleFullscreen();
    });
    r.addEventListener('wheel', (e) => {
      if (e.target.closest('.pl-volume')) {
        e.preventDefault();
        this.setVolume(this.volume - Math.sign(e.deltaY) * 0.05);
      }
    }, { passive: false });
    document.addEventListener('keydown', (e) => {
      if (r.hidden || e.target.closest?.('input[type="search"]')) return;
      const k = e.key;
      const handled = {
        ' ': () => this.toggle(), k: () => this.toggle(), K: () => this.toggle(),
        ArrowLeft: () => this.skip(-10), j: () => this.skip(-10), ArrowRight: () => this.skip(10), l: () => this.skip(10),
        ArrowUp: () => this.setVolume(this.volume + 0.1), ArrowDown: () => this.setVolume(this.volume - 0.1),
        m: () => this.toggleMute(), M: () => this.toggleMute(), f: () => this.toggleFullscreen(), F: () => this.toggleFullscreen(),
      }[k];
      if (!handled || (e.target.tagName === 'INPUT' && e.target.type === 'range' && k.startsWith('Arrow'))) return;
      e.preventDefault();
      handled();
      this.showControls();
    });
  }

  bindMobile() {
    const r = this.root;
    let lastTap = 0;
    let tapTimer = null;
    // Si el usuario gira el teléfono, se quita o se pone el giro por CSS
    const reorient = () => this.forceLandscape();
    window.addEventListener('resize', reorient);
    screen.orientation?.addEventListener?.('change', reorient);
    r.addEventListener('click', (e) => {
      if (e.target.closest('.pl-bottom, .pl-top, .pl-menu, .pl-error, .pl-btn')) return;
      const now = Date.now();
      // Posición horizontal del toque dentro del reproductor (girado: el eje x es el vertical de la pantalla)
      const x = r.classList.contains('pl-rotated') ? e.clientY / window.innerHeight : e.clientX / r.clientWidth;
      // Doble toque en los lados: ±10 s
      if (now - lastTap < 300 && (x < 0.35 || x > 0.65)) {
        clearTimeout(tapTimer);
        lastTap = 0;
        const fwd = x > 0.5;
        this.skip(fwd ? 10 : -10);
        const rip = fwd ? this.el.rippleR : this.el.rippleL;
        rip.classList.remove('show');
        void rip.offsetWidth;
        rip.classList.add('show');
        return;
      }
      lastTap = now;
      // Un toque: mostrar/ocultar controles (se espera por si es doble toque)
      clearTimeout(tapTimer);
      tapTimer = setTimeout(() => {
        if (r.classList.contains('ui-visible') && !this.video.paused) this.hideControls();
        else this.showControls();
      }, 250);
    });
  }

  bindTv() {
    const r = this.root;
    const is = (e, names, codes) => names.includes(e.key) || codes.includes(e.keyCode);
    document.addEventListener('keydown', (e) => {
      if (r.hidden) return;
      const visible = r.classList.contains('ui-visible');
      const menuOpen = !this.el.menu.hidden;

      if (is(e, KEY.back, KEY.backCodes)) {
        e.preventDefault();
        if (menuOpen) this.closeMenu(), this.el.audioBtn.focus();
        else if (!this.el.error.hidden || !visible || this.video.paused) this.onClose();
        else this.hideControls();
        return;
      }
      if (is(e, KEY.playPause, KEY.playPauseCodes)) return e.preventDefault(), this.toggle(), this.showControls();
      if (is(e, KEY.ff, KEY.ffCodes)) return e.preventDefault(), this.skip(30), this.showControls();
      if (is(e, KEY.rw, KEY.rwCodes)) return e.preventDefault(), this.skip(-30), this.showControls();

      // Controles ocultos: izquierda/derecha saltan 10 s, OK pausa, cualquier otra tecla los muestra
      if (!visible) {
        e.preventDefault();
        if (e.key === 'ArrowLeft') this.skip(-10);
        else if (e.key === 'ArrowRight') this.skip(10);
        else if (e.key === 'Enter') this.toggle();
        this.showControls();
        this.focusDefault();
        return;
      }
      this.showControls();

      // Barra de progreso con foco: izquierda/derecha = ±10 s
      if (document.activeElement === this.el.seek && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) {
        e.preventDefault();
        this.skip(e.key === 'ArrowRight' ? 10 : -10);
        return;
      }
      if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(e.key)) {
        e.preventDefault();
        this.moveFocus(e.key);
      }
    });
  }

  // Navegación espacial simple entre los elementos con foco visibles
  moveFocus(key) {
    const scope = this.el.menu.hidden ? this.root : this.el.menu;
    const items = [...scope.querySelectorAll('button:not([hidden]), input:not([hidden])')].filter(
      (el) => el.offsetParent !== null && !el.closest('[hidden]') && !el.closest('.pl-center') && !el.closest('.pl-ripple'),
    );
    const cur = document.activeElement;
    if (!items.includes(cur)) return items[0]?.focus();
    // Desde la barra de progreso, abajo siempre lleva a Reproducir (como en las apps de TV)
    if (cur === this.el.seek && key === 'ArrowDown') return this.focusDefault();
    const a = cur.getBoundingClientRect();
    const ax = a.left + a.width / 2;
    const ay = a.top + a.height / 2;
    const horizontal = key === 'ArrowLeft' || key === 'ArrowRight';
    let best = null;
    let bestScore = Infinity;
    for (const el of items) {
      if (el === cur) continue;
      const b = el.getBoundingClientRect();
      const dx = b.left + b.width / 2 - ax;
      const dy = b.top + b.height / 2 - ay;
      const ok = { ArrowLeft: dx < -4, ArrowRight: dx > 4, ArrowUp: dy < -4, ArrowDown: dy > 4 }[key];
      if (!ok) continue;
      // Primero los de la misma fila (o columna); los de otra línea solo si no hay ninguno
      const sameLine = horizontal ? b.bottom > a.top && b.top < a.bottom : b.right > a.left && b.left < a.right;
      const primary = horizontal ? Math.abs(dx) : Math.abs(dy);
      const cross = horizontal ? Math.abs(dy) : Math.abs(dx);
      const score = (sameLine ? 0 : 100000) + primary + cross * 3;
      if (score < bestScore) (bestScore = score), (best = el);
    }
    best?.focus();
  }
}
