// Primera vez que se abre (pedido del usuario, 28-10): se pregunta en qué dispositivo se está (TV, celular o
// computador) en vez de adivinarlo, porque algunos TV no se reconocen solos. La respuesta se guarda en el equipo
// (localStorage "ui", la misma que lee detectMode) y se puede cambiar en Configuración. No toca la API.
const OPTIONS = [
  {
    mode: 'tv',
    label: 'TV',
    hint: 'Con control remoto',
    icon: '<rect x="2" y="4" width="20" height="13" rx="2"/><path d="M8 21h8M12 17v4"/>',
  },
  {
    mode: 'mobile',
    label: 'Celular o tablet',
    hint: 'Pantalla táctil',
    icon: '<rect x="6" y="2" width="12" height="20" rx="2"/><path d="M11 18h2"/>',
  },
  {
    mode: 'pc',
    label: 'Computador',
    hint: 'Teclado y ratón',
    icon: '<rect x="3" y="4" width="18" height="12" rx="1.5"/><path d="M1 20h22"/>',
  },
];
const OK_KEYS = new Set(['Enter', 'Select', 'Accept', ' ']);

// Devuelve el modo elegido. guess: el que se adivinó (queda seleccionado, así con OK basta)
export function chooseDevice(guess) {
  return new Promise((done) => {
    const box = document.createElement('div');
    box.className = 'device-pick';
    box.setAttribute('role', 'dialog');
    box.setAttribute('aria-labelledby', 'devTitle');
    box.innerHTML = `<h1 id="devTitle">¿En qué dispositivo estás?</h1>
      <p>Así la app se adapta a tu pantalla. Puedes cambiarlo después en Configuración.</p>
      <div class="device-options">${OPTIONS.map((o) => `
        <button class="device-option" data-mode="${o.mode}">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">${o.icon}</svg>
          <b>${o.label}</b><span>${o.hint}</span>
        </button>`).join('')}</div>`;
    document.body.append(box);
    const buttons = [...box.querySelectorAll('.device-option')];
    const pick = (mode) => {
      try { localStorage.setItem('ui', mode); } catch { /* sin almacenamiento: se preguntará de nuevo */ }
      document.removeEventListener('keydown', onKey, true);
      box.remove();
      done(mode);
    };
    buttons.forEach((b) => (b.onclick = () => pick(b.dataset.mode)));
    // Control remoto: las flechas mueven entre opciones (el navegador del TV no lo hace solo) y OK elige
    function onKey(e) {
      const i = buttons.indexOf(document.activeElement);
      const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
      if (step) {
        e.preventDefault();
        buttons[Math.max(0, Math.min(buttons.length - 1, (i < 0 ? 0 : i + step)))].focus();
      } else if (OK_KEYS.has(e.key) || e.keyCode === 23) {
        e.preventDefault();
        if (!e.repeat) pick((buttons[i] || buttons[0]).dataset.mode);
      }
    }
    document.addEventListener('keydown', onKey, true);
    (buttons.find((b) => b.dataset.mode === guess) || buttons[0]).focus();
  });
}
