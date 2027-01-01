# Reproducción rápida para TODAS las fuentes (REGLA 8 de AGENTS.md)

Pedido del usuario (15-12): «que todas las fuentes, y las futuras, anden lo más rápido posible, sin trabarse, y que
adelantar o atrasar sea al instante, incluso a puntos muy lejanos… como regla general», y «tiene que funcionar igual de
bien en Android TV, celular, ipk (LG), wgt (Samsung) y web».

La idea central: **la velocidad no se programa fuente por fuente**. El reproductor de cada app tiene capas que trabajan
solas sobre cualquier enlace según su TIPO (lista HLS, archivo directo, torrent, Telegram). Una fuente nueva solo tiene
que entregar un enlace de uno de esos tipos (y, si su servidor tiene mañas, decirlo con una marca: ver la lista de
comprobación al final). Este documento explica cada capa, cómo se mide y qué falta. Mantenerlo al día.

---

## Las tres metas

1. **Partir al instante**: la primera imagen en < 2 s desde Reproducir en una casa normal.
2. **No trabarse**: el video siempre por delante de lo que se ve, aunque el servidor sea lento por conexión.
3. **Saltar al instante**: ±10 s, la barra, la flecha mantenida o un salto de una hora; adelante y atrás.

Cada meta tiene un reporte que la mide (ver «Medir»). Si un cambio empeora un número, se corrige o se deshace.

---

## Android (TV y celular): las capas, en orden

### 1. Antes de tocar Reproducir
- **Preparar al abrir la ficha** (`Prep.kt`): la carrera de fuentes gratis de fondo (nunca Nuve+, REGLA 4); el enlace
  ganador queda listo 10 min. **Desde el 16-12 (1.9.485) también CineCalidad** (su camino rápido sin ventana, ~1–2 s) y
  **los videos guardados en su servidor** (Vimeos de AllCalidad/CineCalidad.am, Filemoon, Vidara, Savefiles, Dropload,
  StreamWish: `cc=1&hs=1`). Antes una película casi siempre pasaba por la API + la carrera al tocar Reproducir
  (mediana 11,5 s) esperando a CineCalidad, y un título que solo tenía AllCalidad nunca quedaba preparado. Voe y Vidhide
  (necesitan la ventana) siguen solo al tocar Reproducir. Una fuente nueva que use un servidor que se abre sin ventana
  entra sola: agregarlo en `Prep.hoster` (igual que `resolveHoster` del reproductor).
- **Filemoon también desde la ficha** (25-12, 1.9.507): desde el 23-12 solo entrega el video en su reproductor (la ventana
  escondida, ~6 s) y es el servidor de CineCalidad y del anime. Se abre mientras se mira la ficha si nada de más prioridad
  está listo (con wifi o cable, nunca en equipos débiles o lentos para dibujar); al salir de la ficha se cierra.
- **Comienzo guardado** (`VideoStart.precache`): ~10 s del video (desde donde quedó) al disco; en archivos, además el
  índice (`moov` al final del MP4, `Cues` del MKV).
- **Último enlace bueno** (3 h) y **plan** (24 h): volver a un título no pregunta a la API. Desde el 30-12 (1.9.575) una
  película que se vio bien hace poco tampoco vuelve a esperar la carrera por CineCalidad (`ccMayOutrank` no vale para
  «guardado»: cuando se vio, ya ganó).
- **Lo guardado se usa SIEMPRE** (30-12, 1.9.575; medido con `ArranqueRapidoTest`, un servidor lejano simulado): el
  reproductor parte en la calidad cuyo comienzo quedó guardado (`VideoStart.startVariant` → `MasterTrim`; `FastAbr` toma la
  que MasterTrim dejó primera, Media3 la numera «0»). Antes, si entre la ficha y Reproducir cambiaba lo que se sabía de la
  velocidad del servidor (o Media3 elegía por su cuenta), partía en OTRA calidad y lo guardado no servía: 3,7 s en vez de
  0,2 s. Desde el 2.º trozo, lo de siempre (sube si alcanza, nunca baja).
- **Nada se pide dos veces ni se tira** (30-12, 1.9.575): lo que el comienzo guardado o el arranque en paralelo están bajando
  queda anotado (`VideoStart.inflight`): el reproductor lo espera (máx. 6 s) y lo lee del disco. Al tocar Reproducir no se
  corta lo esencial para partir (listas, clave, primer trozo de video y audio); lo demás sí. El arranque en paralelo reserva
  cada lista antes de que el reproductor la pida y lo de la lista siguiente antes de avisar que la anterior llegó (antes los
  dos pedían a la vez la principal y la del video, cada uno por su conexión nueva). En la LG lo mismo en el servicio.
- **Mejor imagen sin hacer esperar** (30-12): el comienzo latino esencial se guarda de una (antes esperaba hasta 10 s a la
  búsqueda de mejor imagen) y al tocar Reproducir solo se espera a la mejor imagen si ya calzó (máx. 3 s; antes hasta 6 s
  aunque no hubiera calzado). Si no, parte la latina al instante y no cambia a mitad.

- **Archivos (MP4/MKV) al instante** (31-12, 1.9.591; medido con `ArranqueArchivoTest`, un servidor lejano simulado): el
  índice, que casi siempre está al FINAL, se pide apenas llegan los primeros 256 KB y a la vez que el comienzo
  (`FileParts.indexAt`, `pins`); antes se iba a buscar recién cuando el reproductor llegaba ahí y ese salto cortaba lo que
  venía bajando. La ficha guarda 512 KB, el índice y, si se retoma a mitad, el video de ese minuto (`resumeAt`). La ficha y
  el reproductor comparten las mismas partes: al tocar Reproducir no se tira nada (`FileParts.go`). Preparado: 0,25 s
  (antes 1,1; «Continuar viendo», 2,9).
- **Lo esencial de la mejor que ya está lista** (31-12, `Prep.Advance`): mientras la carrera espera a una fuente de más
  prioridad, se va bajando el comienzo de la mejor candidata lista. Quién gana no cambia. Solo con wifi o cable.
- **Desde el Catálogo** (31-12): el banner de la TV (antes no preparaba nada), la portada del celular y el título enfocado
  dejan listo el enlace y, con el foco quieto unos 3 s, lo esencial del video (`Prep.essential`).

### 2. Al partir
- **La API por partes** (31-12, `askInParts`, `stream=1`): sin nada preparado, cada fuente se empieza a sacar apenas la API la
  sabe (~0,4 s) y Mi fuente (o NetMirror) se reproduce sin esperar la respuesta entera (~1,2–1,7 s).
- **Carrera** (`PlayerActivity.runRace`): todas las fuentes a la vez; gana la de más arriba lista. CineCalidad con la
  película confirmada tiene 8 s de ventaja (`CC_GRACE_MS`; antes 14: había gente que se iba esperándola).
- **Calidad de partida según el servidor** (`HostSpeed`, 16-12): lo que entregó cada servidor la vez anterior (medido
  mientras el reproductor bajaba) queda recordado 7 días; el reproductor, `MasterTrim` y `VideoStart` parten con la
  calidad que alcanza (nunca suponiendo más de 4 Mb/s). Antes partía siempre suponiendo 4 Mb/s: con Filemoon a 1,7 Mb/s
  elegía el 1080p de 2,4 Mb/s y se pegaba a los 2 s.
- **Pedidos en paralelo** (`VideoStart.kickstart`): listas, clave y `#EXT-X-MAP` juntos; listas siempre comprimidas
  (`FLAG_ALLOW_GZIP`: una lista de Vimeos pesa 384 KB sin comprimir y 4 KB comprimida).
- **Lista principal arreglada** (`MasterTrim`): primero la calidad de partida, el audio latino marcado, sin audios que
  el reproductor prepararía de más.
- **Trozos independientes** (`HlsVodFix`, 15-12): ver «Saltar».
- **Primera parte chica**: cada trozo HLS y cada archivo empiezan con una parte de 256 KB (la imagen llega antes).
- **Colchón según el ritmo** (`nuveStartGate`): si el servidor entrega menos de lo que pide el video, se junta más antes
  de partir (8–20 s) en vez de partir y pegarse al segundo. Como el primer trozo suele llegar de golpe (el video parte
  antes de alcanzar a medir), desde el 16-12 se usa mientras tanto lo recordado del servidor (`priorGate`).
- **No partir a ciegas** (29-12, 1.9.538): casi todas las trabadas de los reportes eran a los 2–9 s de partir. Mientras no se
  pueda medir si el servidor alcanza se juntan 4 s (no 1,5); si alcanza de sobra (2 veces lo que pide) parte ya; justo
  (< 1,25), 8 s; menos, hasta 20 s. Lo que pide el video sale de la lista: antes se calculaba con todo lo que llegaba,
  también lo del adelanto, y a veces se esperaban 20 s sin motivo.
- **Rescate** (`rescueTo`, `startWatch`): si llega bien y ya junta video, no se cambia (29-12). Un enlace que no parte se deja por otro ya listo (9–20 s). Un enlace mudo
  (sin imagen a los 9 s y sin llegar nada en 7 s, o sin partir a los 30 s) se deja aunque no haya otro listo (19-12;
  antes 20 s / 10 s / 45 s; LG igual).
- **Lo que no contesta no frena** (25-12): Peerflix caído se suspende solo 20 min (API, app y LG); un enlace que gotea
  (menos de 1/6 de lo que pide el video) se deja a los 12 s (`DRIP_MS`); GnulaHD buscando en su sitio frena 6 s como mucho.
- **Las mismas cabeceras para la página y el video** (25-12): Dropload firma el enlace con las cabeceras de quien pide su
  página; con `Accept-Language` en una y no en el otro respondía 403 siempre.
- **Cada fuente lo más rápido posible** (19-12): GnulaHD saca y comprueba TODOS sus servidores a la vez (gana el de
  más arriba que sirve: vids.st → Vidara → Filemoon → Savefiles) y recuerda la página de cada título 30 días (sin buscar en el
  sitio la próxima vez); los videos guardados en su servidor («Vidara/Filemoon/Savefiles guardado») van justo antes de
  su sitio en la carrera (son el mismo video, directo); la API ya no espera más de 1,2 s a los addons de Stremio
  (NoTorrent…) al responder el play de la app. Una fuente nueva con varios servidores: pedirlos a la vez, nunca de a uno.

### 3. Mientras se ve (no trabarse)
- **Varias conexiones según lo que rinde UNA** (regla general): muchos servidores entregan poco por conexión aunque la
  casa tenga 50 Mb/s. Se mide lo que rinde una conexión y se abren las necesarias para ir con margen.
  - HLS: `ParallelHttpDataSource` (cada trozo en partes de 1 MB a la vez, con **pedido de respaldo** si una parte se
    atrasa) + `HlsPrefetcher` (2 trozos por delante).
  - **Archivos directos (MP4/MKV) — nuevo 15-12**: `ParallelFileDataSource`: partes de 1 MB pedidas a la vez en una
    **ventana que avanza** (4 partes, ~5 MB; nunca el archivo entero en memoria), las siguientes directo a la dirección
    final (sin repetir los saltos del servidor), cada una comprobada (la parte pedida y entera). Vuelve sola a UNA
    conexión si el servidor no entrega por partes, no dice el tamaño o responde 403/429/503 con varias.
- **Portero por servidor** (`HostGate.kt`, 29-12, 1.9.538; One Piece en mp4upload: 22 rechazos, «disco 0», trabado 32 s): un
  rechazo con varias conexiones baja el tope de ese servidor a las que quedaron andando (se recuerda un día y sube de a
  una), la parte se pide otra vez y el adelanto le deja siempre una al reproductor. Con una sola conexión el rechazo es de
  verdad (enlace vencido) y se avisa en < 5 s. Medido (servidor que acepta 3, 12 MB a 5,6 Mb/s por conexión): 8 s, sin que
  el reproductor vea un error. mp4upload parte en 3. Reporte de trabadas: `tope`, `pista`, `salto`, `vuelta`.
- **Equipos lentos: bajar lo justo** (01-01-2027, 1.9.601; TV box de Entel: la película partía a tirones por procesador, con 82 MB
  bajados en 30 s). Con la película andando, 6 s guardados y un servidor que entrega el doble de lo que pide el video, 4 conexiones a la
  vez (`HostGate.ease`); el adelanto al disco, al doble de lo que se ve (`ReadAhead.paced`); los hilos que bajan, con menos prioridad que el
  decodificador. Si falta video, tras un salto o si el servidor no alcanza, todo como siempre. Nunca baja la calidad ni cambia de fuente.
- **Todos los archivos por partes compartidas** (`FileParts`, 29-12): abrir y cerrar el archivo ya no bota lo que viene en
  camino (antes solo en los servidores lentos).
- **Adelanto al disco** (`ReadAhead`): con wifi el video ENTERO por delante (si cabe), con datos 5 min. Trozos HLS
  varios a la vez (4–8 según lo que rinde una conexión; con poco cargado, los más cercanos). **Archivos directos: varios
  pedazos de 4 MB a la vez (nuevo 15-12; antes de a uno)**, partiendo 8 MB más allá de lo que baja el reproductor.
- **Servidores con mañas** (se marcan una vez y valen para todas las fuentes que los usen):
  - Vidara: trozos enteros, sin tope propio de conexiones (31-12: 12 a la vez rinden 87 Mb/s sin rechazos; si se queja, `HostGate`).
  - Los demás servidores: lo mismo por partes (`SegShare`, 31-12): el trozo que ya viene en camino se lee a medida que llega. Topes
    ya conocidos en `HostGate.KNOWN` (mp4upload 3, supercdn.ws 8, dropcdn.io 10).
  - **Cada conexión rinde muy poco y el trozo no se puede partir** (Vidara `…s501690`, 01-01: ~1 Mb/s): `wholeGate` parte o sigue cuando
    cada trozo en camino llega antes de que le toque, y el que se espera se corre con otra conexión (`WholeStream`, máx. 3). Nunca se le
    pide un pedazo (`OkDataSource.wholeOnly`): su caché queda entregando solo ese pedazo. Si el mismo sitio tiene el archivo en otro
    servidor más rápido (vids.st en GnulaHD), va primero ese.
  - Su caché ignora el rango (Vidara): trozos enteros (`wholeOnly`, se aprende solo), por `WholeStream`: cada trozo se baja UNA vez
    para el reproductor, los 3 que siguen, el adelanto y la ficha, y se lee a medida que llega; uno mudo o a gotas se pide otra vez
    sobre el mismo búfer. **Nunca esperar un trozo entero para entregarlo ni para pedir los siguientes.**
  - Responde 200 aunque entregue solo la parte pedida (ok.ru: RetroTVE, DoramasFlix): manda el `Content-Range`, no el
    código (`isWhole`, 25-12). Antes se perdía el resto de cada trozo y el video «se adelantaba solo».
  - Nuve+: **modo tranquilo** (una conexión, como un navegador; REGLA 4).
  - **Modo ancho** (27-12, 1.9.511): servidores lejanos donde UNA conexión da < 4 Mb/s (Vimeos siempre; los demás al medirse):
    partes de 384 KB todas a la vez por 16 conexiones compartidas con prioridad (lo urgente primero; 10 hasta la 1.9.511); también
    los que tardan > 1,5 s en empezar a mandar, y los trozos siguientes parten sin esperar la 1.ª parte (1.9.512). 403/429/503 → calma 3 min.
  - **Ojo con HTTP/2** (26-12): varias «conexiones» a un servidor HTTP/2 van por UNA sola. Vidara siempre, y cualquier
    servidor que en la casa entregue < 4 Mb/s o se acabe de trabar, va en HTTP/1.1 (`Net.splits`).
- **La calidad sube, nunca baja mientras se ve** (`FastAbr`, 26-12, pedido del usuario: «que no cambie de fuente ni de
  calidad; haz que la fuente no se pegue»): parte con la que el servidor viene entregando (`HostSpeed`), sube cuando
  alcanza y se queda. Una trabada se arregla con la velocidad de esa fuente (conexiones, adelanto, colchón con el peso
  real de los trozos: `realBps`), no con una imagen peor ni con otra fuente. Reporte de trabadas: `separadas`, `parteCon`.
- **Trabadas**: tras una, se junta lo necesario según el ritmo del servidor (6 s → 2 min). **Sin llegar nada a mitad del video** (17-12, 1.9.489 / LG 1.11.54; «Your Honor»: el servidor de Vimeos dejó de
  mandar video SIN error y la app quedó cargando para siempre, porque solo actuaba a los 30 s y únicamente si la carrera
  había dejado otra fuente lista): `stallWatch` mira cada segundo si llega algún byte de video (de internet o del disco,
  `stallBytes`). Sin llegar NADA en 6 s (o a gotas: menos de 1/4 de lo que pide el video, desde los 12 s) se **reabre el
  mismo enlace en el mismo punto** con una conexión nueva (`stallReopen`: el reproductor corta el pedido colgado y
  `Net.videoFresh` cierra las libres); tras reabrir o tras un salto, 10 s (pedido nuevo a un servidor lejano). Hasta 2
  veces y, si su servidor sigue sin mandar nada, **otra fuente en el mismo punto** (`stallSwitch`: la lista de la carrera
  o la siguiente opción de la API), nunca en el mismo servidor (`goneHosts`: videoapi.la, AllCalidad y LaMovie en línea
  entregan el MISMO video de Vimeos); si nada más sirve, se vuelve a él. Vale también tras adelantar o atrasar. Las
  reaperturas se olvidan tras 30 s de video bien. Con Mi fuente o la fuente elegida a mano solo se reabre. El reporte de
  trabadas trae `arreglos`. Prueba `SinDatosAMitadTest` (con el código anterior se queda en el segundo 12 para siempre).
- **Tope de espera** (25-12): tras una trabada se junta como mucho lo que llega en ~25 s (el cambio de fuente
  a los 40 s se quitó el 26-12). Una trabada
  de 10 s o más anota el servidor como lento 3 h y olvida su enlace. Con menos de 8 s por delante, una parte colgada se
  pide otra vez antes (`urgent`).
- **Nunca un error si reintentar funciona** (17-12, 1.9.487 / LG 1.11.52; el usuario: «no debe marcar error si
  funciona»): un enlace que ya mostró video y falla se reabre (aunque vaya en los primeros segundos) antes de pasar a
  otra fuente; y antes de mostrar la pantalla de error, si la falla no es definitiva (no todas dijeron «no lo tengo»), se
  hace UNA vez lo mismo que el botón Reintentar, en el mismo minuto. Registro: «reintento-solo» en `/v1/diag`.

### 4. Saltar (adelantar y atrasar) — lo nuevo del 15-12
Leído en el código de Media3 1.8:
- Sin `#EXT-X-INDEPENDENT-SEGMENTS` (casi ninguna fuente la trae), el reproductor **(a)** al cambiar de calidad vuelve a
  bajar el trozo anterior entero en la calidad nueva (un trozo de más por cambio), **(b)** calcula lo guardado restando un
  trozo (elige calidades más bajas) y **(c)** al saltar solo puede ir al trozo de ATRÁS.
- Con `SeekParameters`, si no hay imagen completa a menos de la tolerancia, el salto cae en «pedido − tolerancia»: un
  +10 s terminaba en +5 s, y además había que bajar el trozo desde su comienzo y decodificar a escondidas.

Arreglos (valen para todas las fuentes HLS y archivos, actuales y futuras):
- **`HlsVodFix`**: a cada lista de trozos de película o serie (con `#EXT-X-ENDLIST`; nunca En vivo) se le pone la marca.
  Para no suponer a ciegas, el PRIMER trozo de cada servidor se revisa al pasar (los bytes que el reproductor ya lee; 0
  pedidos): si es MPEG-TS y no empieza con imagen completa (H.264 IDR/I, HEVC IRAP), ese servidor queda anotado en el
  equipo (`hlsindep`) y sus listas ya no llevan la marca.
- **`SeekSnap`**: en HLS el salto va al **comienzo de trozo más cercano** (adelante o atrás) a no más de 5 s ni de la
  mitad del salto; si no hay, al punto EXACTO (nunca 5 s antes). En archivos, Media3 elige la imagen completa más cercana
  y, si cayó en «pedido − tolerancia», se salta exacto (`snapFallback`).
- **Toques seguidos se juntan** en un salto (0,4 s) y la flecha mantenida salta una sola vez al soltar.
- **Atrás**: los últimos 20 s en memoria; **lo visto queda en el disco** mientras haya espacio (nuevo 15-12: antes se
  borraba lo de hace más de 2 min). Atrasar a cualquier punto ya visto sale del equipo, sin internet. Solo si el caché
  pasa del 75 % o el equipo queda con poco libre se borra lo viejo.
- **Adelante**: lo que el adelanto ya bajó sale del disco al instante. Lo que no, se pide en partes a la vez con la
  primera chica; el adelanto suelta la conexión 4 s y sigue desde el punto nuevo.
- **MKV sin índice (`Cues`) o cortado** (25-12, `MkvSeek`): Media3 lo daba por «no se puede saltar» y volvía al comienzo;
  ahora se calcula el punto por proporción y se corrige con la hora de los bloques (1–3 pedidos por salto).
- **Torrents**: un salto mueve la ventana de piezas al instante (`Torrent.focusAt`, plazos por pieza).
- **Telegram**: un salto vuelve a pedir a TDLib desde ese punto (`Telegram.DataSource.follow`).

### 5. Por tipo de enlace (lo que una fuente nueva hereda sola)

| Tipo de enlace | Partir | No trabarse | Saltar |
|---|---|---|---|
| HLS (m3u8) | carrera, kickstart, MasterTrim, 1.ª parte 256 KB, calidad según el servidor | partes a la vez + respaldo, adelanto al disco, FastAbr | HlsVodFix + SeekSnap, disco |
| Archivo directo (MP4/MKV/TS) | comienzo e índice guardados, 1.ª parte 256 KB | **ventana de partes a la vez**, adelanto en paralelo | imagen completa de Media3, disco |
| Torrent | motor encendido antes, ficha guardada | ventana de piezas con plazos, archivo entero con wifi | ventana se mueve al instante |
| Telegram | comienzo e índice en memoria | TDLib baja por delante (según espacio) | TDLib desde el punto nuevo |
| Nuve+ | (REGLA 4) solo al tocar Reproducir | modo tranquilo, 3 min por delante | una conexión |

---

## LG (ipk) y Samsung (wgt): `webos/`
El video lo reproduce el reproductor de la TV (HLS nativo) a través del servicio local (`webos/service/service.js`).
- **Carrera entre fuentes** (25-12, LG 1.11.62, `Race` en `prep.js` + `raceStep` en `vod.js`): como `runRace` de Android.
  Antes se sacaban a la vez pero se esperaban en fila y sin tope (20–23 s con otra ya lista).
- **Adelanto** (`raPump`): ~90 s por delante en memoria, hasta 5 trozos a la vez (1.11.65; antes de a uno).
- **Nuevo 15-12 (LG 1.11.40)**: lo recién visto queda **30 s en memoria** (atrasar un poco sale de ahí: medido en el
  computador, de 2,5 s a 1 ms) y un **salto** corta lo que el adelanto bajaba para el punto viejo y le deja la conexión
  3 s al reproductor (antes seguía bajando el trozo viejo, peleándole el internet).
- Toques de ±10 s juntados (0,4 s) como Android.
- **Sin llegar nada a mitad** (17-12, LG 1.11.54, como Android 1.9.489): sin avanzar ni llegar datos en 8 s (12 s tras
  reabrir o saltar) se reabre el mismo enlace en el mismo punto (`reopenStalled`), hasta 2 veces, y después otra fuente
  (`linkDead`). Antes: 30 s y directo a otra fuente. Probado en Chromium con un servidor que se calla a mitad: reabre a
  los ~8,5 s y sigue.
- **Reporte de saltos** (`saltos`, `ui: lg` o `samsung`), como Android.
- 16-12: la preparación al abrir la ficha ya pedía CineCalidad y los videos guardados (`cc=1&hs=1`, `prep.js`). La
  calidad de partida (`HostSpeed` de Android) no se puede: la calidad la
  elige el reproductor de la TV.
- **Más cosas listas antes** (31-12, LG 1.11.108, como Android 1.9.591): el banner del Catálogo deja listo su video
  (`bPrep`), el enlace bueno guardado se comprueba y baja su comienzo en la ficha (`prepareGood`), la API responde por
  partes a la preparación (`Api.lines`) y un archivo sirve desde el primer 1 MB, con su índice a la vez que el resto (medido
  con un servidor lejano simulado: tocando a los 0,8 s de abrir la ficha, 3,6 → 2,7 s; a los 6 s, 3,6 → 1,4 s).
  **Pendiente:** al retomar un ARCHIVO a mitad, bajar por adelantado ese minuto (Android lo calcula con sus lectores).
- **Rechazos** (29-12, LG 1.11.86): si el servidor rechaza el trozo que el reproductor necesita, se cortan los del adelanto y
  se pide otra vez (antes el reproductor recibía el error); el adelanto sigue con una conexión menos por 3 min.
- **Comienzo guardado sin pedidos repetidos** (30-12, LG y Samsung 1.11.98): lo que `/pre` está bajando queda en `inflight` y
  el reproductor lo espera (máx. 8 s) en vez de pedirlo otra vez; la lista principal también queda guardada (antes el
  reproductor la volvía a pedir: un viaje más al servidor). Medido con un servidor simulado (250 ms por pedido): tocando
  Reproducir mientras se guarda, el primer trozo a los 796 ms (antes 941, con la lista principal, la del video y dos trozos
  pedidos dos veces); con todo guardado, 5 ms (antes 257).
- **Fuente que esta TV no puede ver** (29-12, `SrcBad` en `prep.js`): queda al final en ese título por 7 días («Miraculous»:
  esperaba 4–22 s a StreamWish en cada capítulo).
- Lo que no se puede: el salto al comienzo de trozo (lo decide el reproductor de la TV) y archivos directos por varias
  conexiones (el servicio los pasa tal cual: se necesita para sacar los subtítulos internos). Pendiente si se ve lento.

## Web: `public/app/`
- **hls.js** (nuevo 15-12): 60 s por delante (antes 30), lo visto queda 5 min (atrasar al instante), el primer trozo se
  pide mientras se prepara, parte suponiendo 4 Mb/s.
- **Saltos** (`player-ui.js`): toques seguidos juntados (0,4 s) y, con hls.js, al comienzo de trozo más cercano (como
  Android); dentro de lo cargado, exacto.
- Dejar un trozo que llega tarde: hls.js ya lo hace solo (sus «abandon rules»).

---

## Medir
Todo va en el paquete de tiempos de siempre (0 peticiones nuevas). Leer en `/v1/diag?list=1`:
- `resumen.reproducir`: cuánto tarda en partir (por fuente y por vía), cada paso.
- `resumen.saltos` (nuevo 15-12): saltos fuera de lo cargado por título: cuántos, de memoria / disco / internet,
  mediana, 90 %, lejanos (> 1 min), por tipo de enlace, fuente y app.
- `stalls`: cada trabada con su foto (fuente, servidor, lo cargado, el ritmo del servidor, la red de la casa).

Una fuente que en `saltos.porFuente` o `stalls` sale peor que las demás tiene algo propio: revisar su servidor
(¿castiga conexiones? ¿ignora el rango? ¿trozos que no empiezan con imagen completa?) y marcarlo como corresponde.

---

## Lista de comprobación: fuente nueva (o cambio en el reproductor)
1. **Entregar el enlace del VIDEO** (m3u8 o archivo directo con rango), no una página: así hereda todas las capas.
2. Probar UNA vez su servidor: ¿responde rangos (206)? ¿cuánto rinde UNA conexión? ¿castiga varias a la vez? ¿su caché
   ignora el rango? ¿los trozos empiezan con imagen completa? (sin bucles contra fuentes reales, regla 16).
3. Si castiga varias conexiones: medirlo con conexiones HTTP/1.1 separadas (una HTTP/2 compartida engaña) antes de marcarlo en `isCrowdShy`. Si es una cuenta con
   límite: modo tranquilo y REGLA 4.
4. Si su enlace vence a mitad de película: pedir uno nuevo en el mismo punto (como MovieDays/Nuve+), nunca reiniciar.
5. Comprobar con los reportes `reproducir`, `saltos` y `stalls` tras publicarla.
6. Hacer lo mismo en la LG/Samsung y la web si corresponde (REGLA 7).

## Lo que no depende de la app
- Un servidor que entrega en total menos de lo que pide el video: se junta más colchón o se baja la calidad, pero no hay
  magia. La solución es otra fuente (REGLA 6).
- Un archivo cortado (subida incompleta) termina donde se corta: se puede saltar dentro de lo que hay, nada más.
