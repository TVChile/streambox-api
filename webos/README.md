# App para TV LG (webOS) — documentación del port

Pedido del usuario (08-12): «portear la app a .ipk para una TV LG», partiendo por **En vivo**, documentando todo y
teniendo en cuenta que **se porta TODA la app** (no solo En vivo) y **con exactamente el mismo diseño, no otro**.

## Por qué hay que reescribirla (y no convertirla)

Las TV LG usan **webOS**, que no corre apps de Android. Una app de webOS es una página **HTML + CSS + JavaScript**
empaquetada en un `.ipk`. Por eso la app de Android (Kotlin, ExoPlayer, Glide, TDLib, libtorrent…) no se puede pasar
tal cual: cada pantalla se vuelve a escribir en web, **copiando medidas, colores y comportamiento** de la de Android TV
(`android/app/src/main/java/dev/tvchile/app/tv/` y `res/layout/*tv*`). La API, la guía de Pages y las imágenes son
las mismas: la app de LG no gasta nada nuevo (REGLA 1).

## Cómo se arma y se instala

- Código: esta carpeta (`webos/`). Medidas en «dp de TV» (1 px del CSS = 1 dp de Android); `js/scale.js` hace lo mismo
  que `TvScale.kt` (caben 540 dp de alto y 1200 de ancho; en una TV 1920x1080 el escenario mide 1200x675 ×1,6).
- Armar: `npm run build:ipk` → `public/app/lg/tvchile.ipk` + `version.json` (lo hace `scripts/build-ipk.mjs`, sin las
  herramientas de LG: un `.ipk` es un archivo `ar` con `debian-binary`, `control.tar.gz` y `data.tar.gz` con la app en
  `usr/palm/applications/tv.chile/`). Antes de armar una versión nueva, subir `version` en `appinfo.json`.
- Se publica con la web (`npm run deploy:web` o el flujo de GitHub al cambiar `public/app/`): página
  https://tvchile.pages.dev/lg (con instrucciones) y el archivo `/lg/tvchile.ipk`.
- Instalar: modo desarrollador de LG (app «Developer Mode», cuenta gratis de LG, `ares-install`, vence cada 50 h) o
  Homebrew Channel en una TV rooteada (no vence). Probar en el PC: abrir `webos/index.html` en Chromium (las teclas
  Enter = OK, Esc = Atrás, G = Guía).
- Nombre interno `tv.chile` (el mismo `applicationId` de Android) y nombre visible «TV Chile» (la misma excepción de la
  marca blanca que la app de Android).

## Mapa Android → LG

| Android TV | LG (webOS) | Estado |
|---|---|---|
| `TvScale.kt` | `js/scale.js` | Hecho |
| `Api.kt` (config.js, `/v1/live`, lista guardada) | `js/api.js` | Hecho (sin huella ETag: el navegador revalida solo) |
| `Epg.kt` (guía semanal, emparejado por tvg-id / dirección, AHORA/A CONTINUACIÓN) | `js/epg.js` | Hecho (guardada en el equipo, cada 1 h) |
| `LiveActivity.kt` + `activity_tv_live.xml` + `item_live_row2.xml` | `js/live.js` + `css/app.css` | Hecho (ver detalle abajo) |
| `LiveFallback.kt` (respaldos, el que funcionó 3 h) | `js/player.js` | Hecho |
| `LiveDrm.kt` (ClearKey con claves, Widevine/PlayReady por servidor) | `js/player.js` con Shaka Player | Hecho (sin probar en una LG) |
| `TvSidebar.kt` (menú lateral) | `js/sidebar.js` | Hecho; Búsqueda, Catálogo y Configuración avisan «próxima versión» |
| `LiveClock.kt` (reloj, estilo Cristal) | `#liveClock` | Hecho (solo el estilo de fábrica) |
| `TvActivity` (Catálogo), `DetailActivity` (ficha), `SearchActivity` (búsqueda) | — | Pendiente (2.ª etapa) |
| `PlayerActivity` (películas y series, carrera de fuentes, Prep, VideoStart…) | — | Pendiente (3.ª etapa) |
| `SettingsActivity` (Configuración) | — | Pendiente |

### En vivo: lo que ya está igual que en Android

- Abre en el último canal visto, a pantalla completa, imagen estirada, con la franja abajo (sale cuando el canal ya se
  ve, 1.9.154) que se esconde a los 8 s.
- Arriba/abajo y CH+/CH− cambian de canal (abajo = siguiente); izquierda/derecha no hacen nada; números del control
  van directo (0 → canal 1, mayor que el último → el último; con la guía abierta solo marcan el canal en la guía).
- OK: canales recientes (franja arriba, fila abajo con «Guía de TV» primero, completada con los primeros canales,
  sombras suaves, se cierra a los 8 s, el reloj se esconde mientras tanto).
- Guía: fondo negro con la luz suave del canal arriba a la derecha (foto chica del video cada 1,5 s), recuadro de
  arriba con alto fijo, logo blanco al lado de «ESTÁS VIENDO»/«EN VIVO», descripción cortada en el último punto que cabe,
  categorías en píldoras, filas de 3 bloques con el elegido en `#222933` y borde azul, barritas azules en el que suena,
  elegido siempre al centro sin espacio vacío en los extremos y sin animación, vuelta de arriba a abajo, GUÍA lleva a
  las categorías y vuelve, izquierda abre el menú lateral.
- Pantalla de carga (imagen del programa oscurecida y desenfocada, logo blanco que respira, número arriba a la
  izquierda) y canal caído («Señal temporalmente caída», sin abrir la guía).
- Atrás: cierra la guía / recientes / franja; con nada abierto pide «Presiona Atrás otra vez para salir».
- Volver a la app tras más de 1 min: el canal se vuelve a abrir al vivo.

### En vivo: diferencias que quedan (para la próxima)

- **Canales `mega:`** (Mega 2, Meganoticias) y **`page:` sin enlace guardado**: Android saca el enlace con una ventana
  web escondida; en LG falta (por ahora se usan sus respaldos, si tienen). Opción: un «servicio JS» de webOS dentro del
  .ipk que haga esos pedidos.
- **Canales simulados `sim:`** (Heidi, Mundo Natural): falta portar `SimChannel.kt`.
- **Cabeceras por canal** (Referer/Origin: 24 Horas, ESPN Premium) y **proxies** de `proxies.json`: el `<video>` no deja
  ponerlas; también van por el servicio JS. Hoy esos canales usan sus respaldos.
- **Volumen por canal sobre 100 %**: el `<video>` no amplifica (sí baja); las barritas se mueven solas, no con el
  sonido (medir el sonido exige permisos del servidor del video).
- «Canal detrás de la guía» (Configuración, de fábrica apagado, 08-12): ya respeta la opción (`localStorage`
  `guideChannel`), pero falta la pantalla de Configuración para encenderla.
- Reserva/vista previa/zapping precargado, pausar y retroceder, tipos de reloj, modo liviano, aviso sin internet, logos
  en SVG dentro de la app: pendientes.

## Etapas siguientes (toda la app, mismo diseño)

1. **En vivo** — primera versión (esta). Probar en la TV de verdad y ajustar.
2. **Catálogo, ficha y búsqueda** (`TvActivity`, `DetailActivity`, `SearchActivity`, `CatalogUi.kt`, `TvAdapters.kt`):
   mismas filas (`Api.arrange`), portada, tarjeta que se abre a lo ancho, ficha en dos niveles, teclado propio.
3. **Reproductor de películas y series**: muchas fuentes se sacan «desde la casa» (NetMirror, GnulaHD, VidRift,
   CineCalidad, Nuve+ — REGLA 4: solo al tocar Reproducir) y piden cabeceras: eso va en un **servicio JS de webOS**
   (Node dentro del .ipk). Telegram (TDLib) y torrents probablemente no se puedan en LG.
4. **Configuración** y el resto.

## Permiso de la API para la app de LG

La app de LG abre desde un archivo local y el navegador de la TV pide la lista de canales con `Origin: null`. La API solo
acepta las webs de `ALLOWED_ORIGINS` (`wrangler.toml`): si en la TV la lista de canales no carga («No se pudo cargar la
lista de canales»), hay que agregar `null` a `ALLOWED_ORIGINS`. La guía (Pages) ya acepta cualquier origen.
