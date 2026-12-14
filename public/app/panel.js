// Paneles de la web: barra de arriba con las secciones (abajo en el celular), explicación plegable
// y secciones «Agregar…» que se pliegan. Va con panel.css. 0 peticiones a la API.
(function () {
  const d = document;
  const look = new URLSearchParams(location.search).get("look") || localStorage.getItem("panelLook") || d.documentElement.dataset.look || "a";
  d.documentElement.dataset.look = look;

  const I = {
    tv: '<path d="M4 7h16v11H4z" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/><path d="M9 3l3 3 3-3M8 21h8" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>',
    epg: '<rect x="3.5" y="4.5" width="17" height="16" rx="2.5" fill="none" stroke="currentColor" stroke-width="2"/><path d="M3.5 9.5h17M8 3v3M16 3v3M7.5 13.5h4M7.5 17h8" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
    mine: '<path d="M12 3v11M7.5 9.5L12 14l4.5-4.5" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/><path d="M4 15v3.5A2.5 2.5 0 006.5 21h11a2.5 2.5 0 002.5-2.5V15" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
    trivia: '<rect x="3" y="7" width="18" height="12" rx="4" fill="none" stroke="currentColor" stroke-width="2"/><path d="M8 11v4M6 13h4" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><circle cx="15.5" cy="12" r="1.3" fill="currentColor"/><circle cx="17.5" cy="14.5" r="1.3" fill="currentColor"/>',
    fam: '<circle cx="9" cy="8" r="3.2" fill="none" stroke="currentColor" stroke-width="2"/><path d="M3 19c.6-3.3 3-5 6-5s5.4 1.7 6 5" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><circle cx="17" cy="9.5" r="2.4" fill="none" stroke="currentColor" stroke-width="2"/><path d="M16.5 14.2c2.4.2 4 1.6 4.5 4.3" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
    apps: '<rect x="6.5" y="2.5" width="11" height="19" rx="2.5" fill="none" stroke="currentColor" stroke-width="2"/><path d="M10.5 18.5h3" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
  };
  const NAV = [
    ["/tv/", "Canales", "tv", ["/tv"]],
    ["/epg/", "Guía", "epg", ["/epg"]],
    ["/mifuente/", "Mi fuente", "mine", ["/mifuente", "/telegram"]],
    ["/familias/", "Familias", "fam", ["/familias"]],
    ["/trivia/", "Trivia", "trivia", ["/trivia"]],
    ["/apk/", "Apps", "apps", ["/apk", "/lg", "/samsung", "/subir", "/extension"]],
  ];
  const svg = (k) => `<svg viewBox="0 0 24 24" aria-hidden="true">${I[k]}</svg>`;
  const here = location.pathname.replace(/\/index\.html$/, "").replace(/\/$/, "") || "/";

  function build() {
    const top = d.createElement("header");
    top.className = "pn-top";
    top.innerHTML = `<div class="pn-top-in"><a class="pn-brand" href="/tv/"><i>${svg("tv").replace(/currentColor/g, "#fff")}</i><span>Panel</span></a><nav class="pn-nav">` +
      NAV.map(([href, name, ic, paths]) => `<a href="${href}"${paths.some((p) => here === p || here.startsWith(p + "/")) ? ' class="on" aria-current="page"' : ""}>${svg(ic)}<span>${name}</span></a>`).join("") +
      `</nav></div>`;
    d.body.prepend(top);

    // En «Apps»: pestañas para pasar entre las descargas.
    const APPS = [["/apk/", "Android"], ["/lg/", "TV LG"], ["/samsung/", "TV Samsung"], ["/subir/", "Subir a Telegram"], ["/extension/", "Extensión"]];
    const h1a = d.querySelector("main h1");
    if (h1a && APPS.some(([h]) => here === h.slice(0, -1))) {
      const t = d.createElement("div");
      t.className = "pn-sub";
      t.innerHTML = APPS.map(([h, n]) => `<a href="${h}"${here === h.slice(0, -1) ? ' class="on"' : ""}>${n}</a>`).join("");
      h1a.before(t);
    }

    // La explicación larga de arriba, plegada («Cómo funciona»).
    const main = d.querySelector("main");
    const h1 = main && main.querySelector("h1");
    const lead = h1 && h1.nextElementSibling && h1.nextElementSibling.matches("p.lead") ? h1.nextElementSibling : null;
    if (lead) {
      const det = d.createElement("details");
      det.className = "pn-help";
      det.innerHTML = "<summary>Cómo funciona</summary>";
      lead.replaceWith(det);
      lead.className = "";
      det.append(lead);
    }

    // Tarjetas «Agregar…» plegables; en el celular empiezan plegadas.
    const small = matchMedia("(max-width: 760px)").matches;
    d.querySelectorAll("main .card").forEach((c, i) => {
      const h = c.firstElementChild;
      if (!h || h.tagName !== "H2") return;
      const fold = c.hasAttribute("data-fold") || /^(Agregar|Importar|Pegar)/i.test(h.textContent.trim());
      if (!fold) return;
      c.setAttribute("data-fold", "");
      const key = "pnFold:" + here + ":" + h.textContent.trim().slice(0, 40);
      const saved = localStorage.getItem(key);
      if (saved === "1" || (saved === null && small)) c.classList.add("shut");
      h.setAttribute("role", "button");
      h.tabIndex = 0;
      const toggle = () => { c.classList.toggle("shut"); localStorage.setItem(key, c.classList.contains("shut") ? "1" : "0"); };
      h.addEventListener("click", toggle);
      h.addEventListener("keydown", (e) => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); toggle(); } });
    });
  }
  if (d.readyState === "loading") d.addEventListener("DOMContentLoaded", build); else build();
})();
