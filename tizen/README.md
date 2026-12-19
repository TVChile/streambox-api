# App para TV Samsung (Tizen) — `.wgt`

Pedido del usuario (10-12): «haz un .wgt». Es **la misma app de LG** (`webos/`): no hay código aparte de pantallas.
Un cambio en `webos/` llega solo a Samsung al volver a armar el `.wgt`.

- `tizen.js` (se carga antes que todo): pide a la TV las teclas del control (`tizen.tvinputdevice.registerKey`) y
  traduce los códigos de Samsung a los de LG (Atrás 10009 → 461, CH+ 427 → 33, CH− 428 → 34, CC 10221 → 460,
  Play/Pausa 10252 → 463 en En vivo y 10252 en el reproductor); Salir (10182) cierra la app. Enciende el servicio,
  sale de la app y abre el tráiler en la app de YouTube de Samsung (`111299001912`). Deja `window.TVPLAT`
  (`ui: 'samsung'`, usado en los reportes).
- `servicio.js`: entrada del servicio en Tizen («web service application», Node de la TV). Usa el mismo
  `webos/service/service.js` (cabeceras, retroceder, precarga, fuentes, torrents, Telegram) y escucha en 127.0.0.1:47811.
- `config.xml`: paquete `TvChileApp`, app `TvChileApp.TVChile`, servicio `TvChileApp.Servicio`.
- Armar: `npm run build:wgt` → `public/app/samsung/tvchile.wgt` + `version.json` (misma versión que `webos/appinfo.json`).
  Se publica con la web en https://tvchile.pages.dev/samsung (con instrucciones).
- **Sale sin firma**: en Samsung cada TV necesita un certificado de Samsung ligado a esa TV (DUID); se firma e instala
  desde el computador con Tizen Studio (`tizen package -t wgt -s <perfil> -- tvchile.wgt` y `tizen install`).
- Diferencias con LG: sin renovación del modo desarrollador (en Samsung no vence) y la TV no puede instalar un .wgt
  nuevo (se actualiza el código de la app, ver abajo).
- Probado en Chromium con un `tizen` simulado (servicio encendido y respondiendo, Atrás dos veces sale de la app).
  **Sin probar en una Samsung de verdad.** Dudas por confirmar en una TV: que el servicio Node arranque con un
  certificado de Samsung normal, y que la API acepte el origen de la app (se espera `null`, como LG).

## 1.11.6 (10-12, el usuario con la Samsung UN55MU6300, Tizen 3.0)
- **El menú lateral no se abría a lo ancho**: el navegador de las Samsung 2017 (Chromium 47) no entiende las variables de CSS (`var(--…)`). El ancho del menú, la píldora y el reloj ahora van también puestos directo desde el código (`sidebar.js`, `settings.js`). Regla: en `webos/` no usar solo `var(--…)`; ponerlo también en línea.
- **Búsqueda por voz**: una app web de Samsung 2017 no recibe el micrófono directo. «Voz» abre el teclado de la TV sobre un campo de texto (`TVPLAT.voice` en `tizen.js`): se dicta con el micrófono del teclado/control (o se escribe) y lo dictado va a la búsqueda; Listo cierra, Atrás cancela.

## 1.11.7 (10-12, el usuario: «quiero actualizar la app desde configuración»): código que se actualiza solo
Tizen no deja que una app instale un .wgt (el permiso `packagemanager.install` es solo de Samsung), pero la app puede
cambiar su propio código. `tizen/boot.js` (va en el paquete como `js/boot.js`, el único `<script>` de index.html):
- Sin código guardado, carga los programas del paquete (como siempre).
- Configuración → «Buscar actualizaciones» (`checkSamsung` en `updater.js`) lee `samsung/version.json`; si hay versión
  nueva baja `samsung/code.json` (pantalla, estilos y programas de la app, sin librerías: ~430 KB), lo guarda en la TV
  (localStorage `tvcode`) y ofrece «Reiniciar ahora». Al reiniciar, boot.js usa ese código.
- Lo que NO viaja en code.json (librerías, imágenes, letras, servicio, config.xml) tiene una huella (`pkg`): si una
  versión nueva lo cambia, la app avisa que hay que reinstalar desde el celular con TV Installer.
- Si el código guardado no llega a funcionar 12 s, 2 veces seguidas, se borra y vuelve el del paquete. Si se instala un
  .wgt igual o más nuevo que lo guardado, lo guardado se borra.
- Lo arma `npm run build:wgt` (code.json junto al .wgt). La 1.11.6 y anteriores no tienen boot.js: hay que instalar la
  1.11.7 una vez desde el celular. Consumo: 1 pedido chico a Pages por revisión + code.json (~120 KB comprimido) por versión.

## 1.11.56 (19-12, el usuario: «que todos se actualicen solos, sin molestar al usuario»): en silencio
- `updater.js` (`checkSamsung`) revisa solo al abrir y al volver a la app (como mucho 1 vez cada 6 h), baja
  `samsung/code.json` sin avisos y lo guarda (`tvcodeV` = versión ya bajada, para no bajarla otra vez). Se usa la
  próxima vez que la app arranca o al volver a ella tras 30 min o más fuera (`TVBOOT.reload()`). Configuración →
  «Buscar actualizaciones» sigue avisando. Si cambió `pkg`, no se avisa en la TV (se ve en el panel /familias).
- La huella `pkg` ya no cuenta lo que es solo de LG en `service/service.js` (entre las marcas «SOLO LG», en
  `scripts/build-wgt.mjs`). Por el cambio de fórmula, la 1.11.56 hay que instalarla una vez desde el computador; después,
  los cambios del servicio que son solo de LG ya no obligan a reinstalar.
