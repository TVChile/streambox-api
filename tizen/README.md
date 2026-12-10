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
- Diferencias con LG: sin renovación del modo desarrollador (en Samsung no vence) y sin actualización desde la TV
  (Configuración → «Buscar actualizaciones» explica que se instala desde el computador).
- Probado en Chromium con un `tizen` simulado (servicio encendido y respondiendo, Atrás dos veces sale de la app).
  **Sin probar en una Samsung de verdad.** Dudas por confirmar en una TV: que el servicio Node arranque con un
  certificado de Samsung normal, y que la API acepte el origen de la app (se espera `null`, como LG).

## 1.11.6 (10-12, el usuario con la Samsung UN55MU6300, Tizen 3.0)
- **El menú lateral no se abría a lo ancho**: el navegador de las Samsung 2017 (Chromium 47) no entiende las variables de CSS (`var(--…)`). El ancho del menú, la píldora y el reloj ahora van también puestos directo desde el código (`sidebar.js`, `settings.js`). Regla: en `webos/` no usar solo `var(--…)`; ponerlo también en línea.
- **Búsqueda por voz**: una app web de Samsung 2017 no recibe el micrófono directo. «Voz» abre el teclado de la TV sobre un campo de texto (`TVPLAT.voice` en `tizen.js`): se dicta con el micrófono del teclado/control (o se escribe) y lo dictado va a la búsqueda; Listo cierra, Atrás cancela.
