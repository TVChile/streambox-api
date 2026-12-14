# Familias y perfiles (como Netflix)

Pedido del usuario (14-12): «la app la usamos como 4 familias distintas; cada familia con sus perfiles y que no puedan
ver los de otra; tener mi perfil en la TV y en el celular con mis recomendaciones y Continuar viendo», «que el
algoritmo sea como el de Netflix, muy potente». Este documento es la referencia: lo que se decidió con el usuario, cómo
funciona y en qué estado está cada parte. **Mantenerlo al día con cada cambio.**

Demo de las pantallas (aprobada por el usuario): https://claude.ai/artifact/QXCBopiGavTUHXRXdVxz8W

## Estado

| Parte | Estado |
|---|---|
| API: familias, equipos, códigos, perfiles, PIN, visitas, estado de cada perfil, imágenes, panel | **Hecha** (14-12) — `worker/src/familias.js`, migración `0034` |
| API: algoritmo de recomendaciones e inicio por perfil | **Hecho** (14-12) — `worker/src/recomienda.js` |
| Panel web del administrador (`/familias`) | **Hecho** (14-12) — `public/app/familias/`, y `public/app/f/` (lo que ve quien escanea un QR con la cámara normal) |
| App Android (TV y celular) | **Hecha** (14-12, 1.9.443) — `tv/Family.kt` (lógica) y `family/FamilyActivity.kt` (pantallas) |
| App LG / Samsung (`webos/`, `tizen/`) | **Hecha** (14-12, LG 1.11.25) — `webos/js/fam.js` (lógica) y `webos/js/famui.js` (pantallas) |

## Lo que se decidió con el usuario

- **La app funciona igual que hoy sin familia.** Familia y perfiles son opcionales (Configuración → «Familia y perfiles»).
- **Sin correos ni contraseñas.** Cada equipo se identifica solo (ver «Cómo se reconoce un equipo»).
- **Crear o unirse** desde Configuración:
  - **Crear familia**: se escribe un nombre («Familia Soto»). Ese equipo queda dentro.
  - **Unirse**: el equipo nuevo (TV o celular) muestra un **QR y un código de 6 números**. **Cualquiera de la familia**
    lo escanea (o escribe el código) desde su celular y toca «Aprobar».
- **Invitación del administrador**: desde su panel, un **QR en imagen** (para mandarlo como quiera) **y un código de 6
  números** fácil de escribir en la TV con el control. Sirve **una vez** y vence a los **7 días**. En el celular se puede
  usar la imagen desde la galería.
- **Recuperar el acceso** (toda una familia lo perdió): el administrador **escanea el QR** del equipo desde su panel,
  **o** el equipo aparece solo en el panel como «sin familia» y lo pasa a la familia con un toque, **o** le manda una
  invitación.
- **Seguridad de los códigos**: 5 códigos equivocados seguidos → esperar 15 minutos (no se pueden adivinar probando).
- **Perfiles**: **hasta 5 por familia**. El primero se llama **«Casa»** y **no puede tener PIN** (ni borrarse).
  **PIN opcional de 4 números** por perfil. Si alguien olvida el PIN, el administrador lo quita desde el panel.
- **Al abrir la app entra directo al último perfil usado** en ese equipo; se cambia desde el menú («¿Quién está
  viendo?»). Un perfil con PIN lo pide igual al abrir.
- **PIN en la TV**: se escribe con los números del control. La fila de números en pantalla **no aparece de fábrica**;
  se activa con «Números en pantalla» y el equipo **lo recuerda** (vale también para los códigos de 6 números).
- **Imágenes de perfil**: **solo las que sube el administrador** en su panel, en grupos con nombre («Animales»…). Cada
  persona NO sube su propia foto (decidido por el usuario, 14-12).
- **En vivo** (último canal, recientes, ajustes del reloj…): **por equipo**, no por perfil (decidido por el usuario, 14-12).
- **Visitas** (el hermano que viene con su cuenta): en **mi TV** «Agregar una visita» muestra QR + código; el
  **celular del hermano** (de **su** familia) lo aprueba y elige cuánto dura (**4 horas, 1 día o 3 días**; la demo lo
  mostró así y el usuario no lo objetó). Sus perfiles aparecen en mi TV **en la misma fila** que los míos, con «Visita»
  debajo. Lo que vea se guarda en **su** perfil. Ninguna familia ve el historial de la otra. Termina sola, o antes desde
  mi TV o desde su celular.
- **Al unirse**, lo que el equipo ya tenía en «Continuar viendo» y «Mi lista» pasa al perfil que se elija primero.
- **Algoritmo**: **sin preguntas al crear el perfil y sin botones de me gusta / no me gusta**. Aprende solo mirando
  (ver «El algoritmo»).

## Cómo se reconoce un equipo

Al instalarse, la app inventa dos números al azar y los guarda en el equipo: un **id** (32 letras hex) y una **llave**
(64 letras hex). En cada pedido de familias manda la cabecera `X-Dev: <id>.<llave>`. La API guarda **solo la huella**
(SHA-256) de la llave: aunque alguien viera la base de datos, no podría hacerse pasar por el equipo. Si se borran los
datos de la app, el equipo queda como uno nuevo (sin familia) y hay que volver a unirlo.

## API (todo con la clave de siempre, `X-Api-Key` o `?key=`)

### La app: `POST /v1/fam` con cabecera `X-Dev`, cuerpo `{ "action": …, … }`

| Acción | Qué hace | Quién |
|---|---|---|
| `hello` `{name, kind, app}` | Registra el equipo (la 1.ª vez) y devuelve su familia, perfiles, visitas en esta TV (`guests`) y, en un celular, las TV donde su familia está de visita (`visiting`). Llamarla al abrir la app. | cualquiera (siempre primero) |
| `create` `{name}` | Crea una familia con «Casa» y mete este equipo | sin familia |
| `leave` | Sale de la familia (vuelve a ser como hoy) | con familia |
| `pairStart` `{kind?: "visit"}` | Muestra QR + código (10 min). Sin `kind`: para entrar a una familia. `visit`: para recibir una visita | sin familia / TV con familia |
| `pairWait` `{nonce}` | Espera hasta ~20 s a que lo aprueben; la app vuelve a llamar mientras la pantalla está abierta. `state`: `waiting`, `done` (con la familia) o `expired` | el que mostró el código |
| `peek` `{code \| qr}` | Lo que se muestra antes de aprobar: qué equipo es (y de qué familia, si es visita) | con familia |
| `approve` `{code \| qr, hours?}` | Aprueba: un equipo entra a mi familia, o mi familia visita esa TV (`hours` 4/24/72) | con familia |
| `join` `{code \| qr}` | Entra con una invitación del panel | sin familia |
| `visitEnd` `{device?, family?}` | Termina visitas (la TV: todas o una familia; el celular visitante: esa TV) | |
| `profileSave` `{id?, name, avatar?, pin?, cur?}` | Crea (sin `id`) o edita. `pin`: 4 números, `""` lo quita. Uno con PIN se edita con `cur` = su PIN | con familia |
| `profileDelete` `{id, cur?}` | Borra un perfil (no «Casa») | con familia |
| `pin` `{profile, pin}` | Comprueba el PIN y entrega el **pase** (`ticket`) de este equipo para ese perfil | |

`qr` acepta la dirección entera del QR (`https://tvchile.pages.dev/f/#p=…`, `#v=…`, `#i=…`).

### Estado de un perfil: Continuar viendo, Mi lista, historial

- `GET /v1/fam/state?p=<perfil>&t=<pase si tiene PIN>` (con `X-Dev`) → `{profile, ver, cw, list, cwDel, listDel}`
  con huella (`ETag`: 304 si no cambió).
- `POST /v1/fam/state` `{p, t, events: […]}` → guarda y devuelve el estado ya juntado. Eventos (cada uno con `at` en
  ms; con dos equipos a la vez gana el más nuevo):
  - `{t:"prog", k:"movie:tt…"|"series:tt…", pos, dur, ep?:"1:3", done?, title, poster, year, cw: <entrada de Continuar viendo de la app> | null}` — al salir del reproductor o terminar. `cw: null` = sale de Continuar viendo.
  - `{t:"cwdel", k}` — quitado a mano de Continuar viendo.
  - `{t:"cwset", k, cw}` — cambió el orden o el anclado de esa entrada.
  - `{t:"list", k, on: true|false, item:{title, poster, year}}` — Mi lista.
  - `{t:"q", q}` — algo que buscó (para el algoritmo).
  Las entradas de Continuar viendo y Mi lista se guardan **tal como las arma la app** (`e`), así cada app sigue con su
  formato. Topes: Continuar viendo 40, Mi lista 200, historial 400, búsquedas 30.
- `GET /v1/home?v=2&p=<perfil>&t=<pase>` (con `X-Dev`) → el inicio de ese perfil (`personal: true`). Sin historial
  suficiente, el inicio de siempre.

### Imágenes de perfil

`GET /v1/fam/avatars` → `{groups:[{name, items:[{id, url}]}]}` (con huella). `GET /v1/fam/avatar/<id>?v=…` → la
imagen (se guarda un año en el equipo; la dirección cambia si se cambia la imagen).

### Panel del administrador: `POST /v1/famadmin` con cabecera `X-Admin: <llave>`

`list` (todo de una vez: familias con perfiles, equipos, invitaciones y visitas; equipos sin familia de los últimos 60
días; imágenes), `famCreate`, `famRename`, `famDelete`, `famMerge {from, into}`, `devAssign {device, family|null}`,
`devRename`, `devForget`, `scanAssign {qr|code, family}`, `invite {family}` → `{code, qr, expires}`, `inviteDelete`,
`pinClear {profile}`, `profileRename`, `profileDelete`, `avatarAdd {data: dataURL, grp}`, `avatarUpdate`,
`avatarOrder {ids}`, `avatarDelete`, `taste {profile}` (lo que el algoritmo sabe de ese perfil, en palabras),
`addAdmin {name}` (otro navegador de administrador: devuelve un enlace con su llave).

**El primer administrador** (`claim`): solo funciona mientras no haya ninguno. Se hizo desde la sesión al publicar y
el usuario recibió el enlace `https://tvchile.pages.dev/familias/#a=<llave>`. Si hubiera que empezar de cero: borrar las
filas de `fam_admins` (migración) y volver a hacer `claim`.

## El algoritmo (`worker/src/recomienda.js`)

Como Netflix, pero con lo que tenemos: Netflix compara a cada persona con millones; nosotros somos ~20 perfiles, así que
**lo colaborativo lo pone TMDB**: las sugerencias de cada título (`related3:`, ya guardadas para cada ficha) son «lo que
ve la gente que vio este título». Encima va todo lo propio de cada perfil.

**1. Qué aprende** (solo mirando; guardado en el historial del perfil):

| Señal | Cuánto pesa |
|---|---|
| Película terminada (≥ 85 %) | +2 |
| Película vista más de la mitad / un tercio | +1,3 / +0,7 |
| Película dejada al poco rato (y pasaron 3 días) | −0,8 |
| Serie: capítulos terminados | +1 con el 1.º, sube con cada uno (tope +3,5) |
| Serie: un capítulo empezado y abandonado | −0,8 |
| Quitada de «Continuar viendo» habiendo visto poco | −1,5 |
| En Mi lista | +1 (si no la vio) |
| Lo que busca («terror», «dorama»…) | suma a ese tema |

Todo pierde peso con el tiempo: lo de hace 2 meses vale la mitad (los gustos cambian). Para «Porque viste…» manda lo
de las últimas 3 semanas.

**2. Gustos**: cuánto le gusta cada **género**, **país** (coreano, turco, mexicano, japonés…), **persona** (director o
actor en 2+ títulos que le gustaron) y si prefiere **películas o series**. Los géneros que casi todo tiene (drama,
aventura) pesan menos, si no todo perfil sería «de drama». Los rasgos de cada título salen de su ficha ya guardada
(géneros, países, dirección, reparto): 0 consultas a TMDB.

**3. Candidatos**: (a) las sugerencias de los 8 títulos que más le gustaron hace poco — **si varios sugieren lo mismo,
suma** (eso es el filtrado colaborativo); la parte siguiente de una saga pesa más; (b) lo más popular de sus 3 géneros y
su país favorito; (c) lo de su persona favorita; (d) estrenos de este año y el anterior de sus géneros; (e) un poco de lo
popular de hoy. Lo de temas que no le gustan baja a la mitad.

**4. Orden**: por puntaje, **sin lo ya visto, lo empezado (está en Continuar viendo) ni lo descartado**, solo lo que se
puede ver (REGLA 2), con **variedad** (castiga repetir la misma fuente o el mismo tema) y **cada 5.º lugar algo distinto
para descubrir** (cambia cada día).

**5. Resultado** (el inicio de ese perfil):
- **Destacados** (la portada): 2 de lo suyo por 1 de lo destacado del día.
- **Elegidos para ti**, **Porque viste <título>** (2), **Sigue la saga**, **Nuevos para ti**, **Más de <persona>**,
  **Volver a ver** (lo que le encantó hace más de un mes), **Porque agregaste <título> a Mi lista**.
- **Las filas de siempre en otro orden**: sus temas suben, los que no le gustan bajan; **dentro de cada fila lo suyo
  primero y lo ya visto al final**. El Top 10 queda en su orden.
- La app pone arriba, como siempre, «Continuar viendo» y «Mi lista» (ahora del perfil).
- **Perfil nuevo** (sin historial): el inicio de siempre; después de 2–3 títulos ya se nota.

**Ver qué sabe de un perfil**: panel → `taste` (géneros, países, personas, qué le gusta y qué no).

**Consumo**: el inicio de un perfil se arma de nuevo solo si el perfil cambió (vio algo, tocó Mi lista), cambió el día o
el inicio de todos: 1 lectura del estado + 1 consulta de sugerencias guardadas + 3–6 consultas al índice (≤ 60 filas) +
el estado de los candidatos (con memoria) + 1 escritura. Si nada cambió: 1–2 lecturas y 304. 0 subpeticiones.

**Probado en local** (14-12) con 32 títulos de ejemplo: un perfil que vio Interestelar, El origen, Dune y 2 capítulos de
Breaking Bad y dejó «El conjuro» al ratito recibe «Dune: Parte dos» primero en «Elegidos para ti», «Porque viste Breaking
Bad», «Sigue la saga» (Dune: Parte dos), la fila de ciencia ficción subida y nada de terror.

## Consumo total (REGLA 1)

| Qué | Peticiones | D1 |
|---|---|---|
| Abrir la app (`hello`) | 1 | 2–4 lecturas; 1 escritura como mucho cada 12 h por equipo |
| Inicio del perfil | 1 (304 casi siempre) | ver arriba |
| Estado del perfil | 1 (304 si no cambió) | 1 lectura |
| Salir del reproductor, tocar Mi lista | 1 | 1 lectura + 1 escritura |
| Códigos, PIN, panel | solo al usarlos | pocas |
| Cron | — | 3 borrados de vencidos 1 vez por hora (0 escrituras si no hay nada) |

Con 4 familias (~20 perfiles, ~15 equipos): unas cientos de peticiones y escrituras al día, lejos de los límites.

## Las apps (14-12)

**Android** (`tv/Family.kt`, `family/FamilyActivity.kt` + `FamilyTvActivity`):
- Identidad del equipo en prefs `fam` (`devId`, `devKey`), lo último de la familia (`snap`), perfil activo (`pid`), pase del
  PIN (`t:<perfil>`), cola de cambios por perfil (`q:<perfil>`), huella del estado (`etag:<perfil>`), números en pantalla
  (`keypad`). `hello` al abrir (`TvActivity`/`MainActivity`, como mucho 1 cada 10 min).
- «Continuar viendo» (`tv`/`continue@<perfil>`), «Mi lista» (`mylist`/`items@<perfil>`) y búsquedas recientes
  (`search`/`recent@<perfil>`) se guardan por perfil; sin perfil, las de siempre. Al entrar a una familia, lo que tenía el
  equipo pasa al primer perfil elegido (una vez, `adopted`). Cada cambio es un evento (`prog`, `cword`, `cwset`, `cwdel`,
  `list`, `q`) que se manda junto a los 2 s; sin internet queda en la cola y se reintenta (30 s → 15 min).
- Inicio por perfil (`Api.home`: `&p=&t=` + `X-Dev`, guardado aparte `home_cache_<perfil>.bin`); las filas del perfil
  (`parati~`, `porque~`, `porquelista~`, `saga~`, `masde~`, `volver~`) pasan tal cual en `Api.arrange`; con inicio del perfil
  la app no arma su «Porque viste» (`Because`).
- Pantallas: Configuración → «Familia y perfiles» (TV) / sección «Familia y perfiles» (celular). El PIN se pide al abrir la
  app (`App.onActivityResumed` → `FamilyActivity.gateIfNeeded`; Atrás sale de la app). Celular: escanear QR con el lector
  de los servicios de Google (sin permiso de cámara), una imagen de QR (ZXing) o escribir el código; un QR de la app abierto
  con la cámara normal (`https://tvchile.pages.dev/f/#…`) abre la aprobación en la app. TV: muestra su QR y escribe códigos
  (números del control o en pantalla).
- **Menú lateral de la TV (1.9.445)**: el perfil primero, como una sección más, en un círculo (imagen o inicial) y, al abrirse el menú, «Mi perfil»;
  OK abre «¿Quién está viendo?». LG/Samsung igual (1.11.26).
- **Toques repetidos (1.9.444)**: mientras una acción va a la API los demás toques no hacen nada, y la API no deja dos
  perfiles con el mismo nombre en una familia (se comprueba al insertar, de una vez).
- Pruebas `FamilyTest` (servidor local); capturas `CapturasTest.tvPerfiles`, `tvPin`, `tvFamilia`, `tvUnirse`, `celPerfiles`…

**LG / Samsung** (`webos/js/fam.js`, `webos/js/famui.js`, `lib/qrcode.js` MIT): la misma lógica con `localStorage`
(`fam_*`, `continueWatching@<perfil>`, `mylist@<perfil>`, `search_recent@<perfil>`, `home_cache@<perfil>`) y las mismas
pantallas en una capa `#fam` con sus teclas. Configuración → «Familia y perfiles». Samsung: `lib/qrcode.js` es nuevo, así que
la actualización desde Configuración puede pedir reinstalar desde el celular.

## Pendiente

1. ~~Panel `/familias`~~ hecho (familias, perfiles, equipos, equipos sin familia, invitaciones con QR en imagen,
   escanear QR con la cámara —Chrome del celular—, imágenes de perfil, gustos de cada perfil, otros navegadores de
   administrador).
2. ~~App Android~~ hecha (1.9.443): ver «Las apps» abajo.
3. ~~LG y Samsung~~ hechas (1.11.25): lo mismo; la TV no escanea, pero muestra su QR y escribe códigos.
   **Sin probar en equipos reales** (sí con pruebas automáticas, capturas y Chromium con una API simulada).
4. ~~Confirmar foto propia y En vivo~~: decidido (14-12): solo las imágenes del panel; En vivo por equipo.
5. Más adelante: lo que ven todos los perfiles juntos (filtrado colaborativo propio) cuando haya historial suficiente;
   que el algoritmo aprenda la hora del día (películas de noche, series cortas de día).
