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
| API: algoritmo de recomendaciones e inicio por perfil | **Hecho** (14-12) — `worker/src/recomienda.js`; **2.ª versión** (14-12): también sin familia, impresiones, cambia cada día |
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
  **Desde el 20-12 (app 1.9.495 / LG 1.11.58) se le puede cambiar el nombre** (pedido del usuario: «quiero poder cambiar el
  perfil de casa, cambiarle el nombre»): se reconoce por `house`, no por el nombre; sigue sin PIN y sin poder borrarse.
  Desde la app (Editar perfil) o desde el panel («Nombre» en cada perfil). Dos perfiles de una familia no pueden llamarse igual.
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
- **Al unirse**, lo del equipo NO pasa a ningún perfil (20-12, pedido del usuario: «se pasó todo lo que tengo guardado con el perfil de la familia, cosas que ellos no vieron»): cada perfil parte con lo suyo; lo del equipo («Continuar viendo», «Mi lista», gustos) queda aparte y vuelve si sale de la familia. Lo que ya se había copiado lo quitó la API una sola vez (`famUndoAdopt`, en la limpieza del cron).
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
- `GET /v1/home?v=2&p=<perfil>&t=<pase>` (con `X-Dev`) → el inicio de ese perfil (`personal: true` si trae filas
  propias). `p=dev`: el del equipo sin familia. Sin historial, las filas de siempre en un orden propio de ese día.

### Imágenes de perfil

`GET /v1/fam/avatars` → `{groups:[{name, items:[{id, url}]}]}` (con huella). `GET /v1/fam/avatar/<id>?v=…` → la
imagen (se guarda un año en el equipo; la dirección cambia si se cambia la imagen).

### Panel del administrador: `POST /v1/famadmin` con cabecera `X-Admin: <llave>`

`list` (todo de una vez: familias con perfiles, equipos, invitaciones y visitas; equipos sin familia de los últimos 60
días; imágenes), `famCreate`, `famRename`, `famDelete`, `famMerge {from, into}`, `devAssign {device, family|null}`,
`devRename`, `devForget`, `scanAssign {qr|code, family}`, `invite {family}` → `{code, qr, expires}`, `inviteDelete`,
`pinClear {profile}`, `profileRename {profile, name}` (también el de la casa; no deja nombres repetidos), `profileDelete`, `avatarAdd {data: dataURL, grp}`, `avatarUpdate`,
`avatarOrder {ids}`, `avatarDelete`, `taste {profile}` (lo que el algoritmo sabe de ese perfil, en palabras),
`addAdmin {name}` (otro navegador de administrador: devuelve un enlace con su llave).

**El primer administrador** (`claim`): solo funciona mientras no haya ninguno. Se hizo desde la sesión al publicar y
el usuario recibió el enlace `https://tvchile.pages.dev/familias/#a=<llave>`. Si hubiera que empezar de cero: borrar las
filas de `fam_admins` (migración) y volver a hacer `claim`.

## El algoritmo (`worker/src/recomienda.js`)

Como Netflix, pero con lo que tenemos: Netflix compara a cada persona con millones; nosotros somos ~20 perfiles, así que
**lo colaborativo lo pone TMDB**: las sugerencias de cada título (`related3:`, ya guardadas para cada ficha) son «lo que
ve la gente que vio este título». Encima va todo lo propio de cada perfil.

**2.ª versión (14-12, el usuario: «el feed del Catálogo casi siempre es el mismo, no se ve influenciado por los gustos
como lo hace Netflix» y «incluso un usuario sin familia se le debe adaptar el feed, incluso sin haber visto nada, un día
debe tener un feed y a otro día otro»).** Lo que se vio en la base: «Casa» tenía 30 títulos y todos valían lo mismo
(0,3: una serie en el capítulo 40 contaba igual que una recién empezada), «David» tenía 1 título y no alcanzaba el mínimo
(recibía el inicio de todos), y nada hacía que lo ya mostrado diera paso a otra cosa. Cambios:
- **Para todos, también sin familia**: cada equipo sin familia (o sin perfil elegido) es su propio perfil, `dev`
  (la API lo guarda como `dev:<equipo>` en `fam_pstate`; lo ve solo ese equipo). Las apps mandan lo que se ve, Mi lista
  y lo buscado igual que con perfil (`POST /v1/fam/state` con `p: "dev"`, respuesta corta `{profile, ver}`) y piden el
  inicio con `p=dev` + `X-Dev`. Continuar viendo y Mi lista siguen solo en el equipo. La 1.ª vez con la versión nueva
  mandan lo que el equipo ya tenía (Continuar viendo, Mi lista, búsquedas recientes; una sola vez, `devSeeded`). Al
  entrar a una familia, lo aprendido del equipo ya NO pasa a ningún perfil (20-12; antes pasaba al primer perfil sin historial).
  Lo de un equipo que no se usa en 6 meses se borra (cron); al «olvidar» un equipo en el panel, también.
- **Series por lo que dice el capítulo**: ir en el 3×5 cuenta como ~20 capítulos vistos (temporadas de ~8, a la baja),
  aunque se hayan visto en otro equipo o antes de esta versión.
- **Desde la 1.ª señal**: 1 película o serie vista, o 1 tema buscado, ya arma «Elegidos para ti» (antes hacía falta más).
- **Parecido por etiquetas**: cada candidato del índice trae sus géneros, país y personas y se compara con los gustos (no
  solo «vino de las sugerencias de otro»). Perfil infantil (casi todo lo que le gusta es infantil o animado): lo de
  terror, crimen, suspenso o guerra queda atrás, también sus filas.
- **Impresiones** (lo central de Netflix para que el inicio cambie): lo que quedó arriba en días anteriores (portada, los
  primeros de «Elegidos» y los primeros de las 4 primeras filas) y no se tocó, baja (0,7 por cada día mostrado, y lo de
  hace 5 días pesa la mitad). El mismo día no se revuelve al rearmarse. Se guardan junto al inicio armado (sin
  escrituras extra).
- **Cada equipo, cada día, otro orden**: un poco de azar propio del perfil o equipo y del día en el orden de las filas y
  en el comienzo de cada fila. Sin nada visto: las mismas filas de todos, pero la portada y el comienzo de cada fila
  cambian cada día y entre equipos.
- **Más filas propias**: hasta 3 «Porque viste…», filas por gusto («Suspenso para ti», «Doramas y cine coreano para ti»)
  y una de sus 2 géneros juntos («Crimen y suspenso para ti»). Ids `parati~gusto-<tema>` y `parati~combo-<a>-<b>`: las
  apps ya las muestran tal cual (prefijo `parati~`).
- **La portada no empieza igual que «Elegidos»**: lleva estrenos y populares que le calzan, distintos de los 10 primeros
  de «Elegidos», mezclados con lo destacado del día.

**1. Qué aprende** (solo mirando; guardado en el historial del perfil o del equipo):

| Señal | Cuánto pesa |
|---|---|
| Película terminada (≥ 85 %) | +2 |
| Película vista más de la mitad / un tercio | +1,4 / +0,8 |
| Película dejada al poco rato (y pasaron 5 días, ya fuera de Continuar viendo) | −0,4 (−0,6 si vio menos del 10 %) |
| Serie: capítulos vistos (terminados, la mitad de los empezados, o lo que dice el capítulo en que va) | +1,5 con 1, +2,6 con 5, +3,2 con 10 (tope +3,5) |
| Serie: maratón (3+ capítulos por sesión) | +0,3 |
| Serie: un solo capítulo, vio la mitad | +0,6 |
| Serie: un capítulo empezado y abandonado (pasaron 5 días, fuera de Continuar viendo) | −0,5 |
| Quitada de «Continuar viendo» habiendo visto poco | −1,5 |
| En Mi lista | +1 (si no la vio) |
| Lo que busca («terror», «dorama»…) | suma a ese tema (y cuenta para empezar a personalizar) |

Todo pierde peso con el tiempo: lo de hace 2 meses vale la mitad (los gustos cambian). Para «Porque viste…» manda lo
de las últimas 3 semanas.

**2. Gustos**: cuánto le gusta cada **género**, **país** (coreano, turco, mexicano, japonés…), **persona** (director o
actor en 2+ títulos que le gustaron), si prefiere **películas o series** y si es un **perfil infantil**. Los géneros que
casi todo tiene (drama, aventura) pesan menos. Los rasgos de cada título visto salen de su ficha ya guardada (géneros,
países, dirección, reparto: 0 consultas a TMDB; si la ficha aún no está, se intenta en los envíos siguientes).

**3. Candidatos**: (a) las sugerencias de los 12 títulos que más le gustaron hace poco — **si varios sugieren lo mismo,
suma** (filtrado colaborativo); la parte siguiente de una saga pesa más; (b) lo más popular de sus 4 géneros y su país
favorito, y de sus 2 géneros juntos; (c) lo de su persona favorita; (d) estrenos de este año y el anterior de sus géneros;
(e) lo popular de hoy.

**4. Puntaje**: sugerencias + 0,55 × parecido por etiquetas + popularidad + estreno, por su preferencia de película o
serie, × 0,5 si es de un tema que no le gusta, × 0,7 por cada día que ya se le mostró arriba sin tocarlo. **Sin lo ya
visto, lo empezado (está en Continuar viendo) ni lo descartado**, solo lo que se puede ver (REGLA 2).

**5. Resultado** (el inicio de ese perfil o equipo):
- **Destacados** (la portada): 2 de lo suyo (estrenos y populares que le calzan) por 1 de lo destacado del día; sin
  gustos, lo del día en un orden propio (lo ya mostrado, atrás).
- **Elegidos para <nombre>** («para ti» en Casa y sin familia; con variedad: repetir fuente o tema resta un poco; cada 5.º lugar algo popular que no choca con
  sus gustos, para descubrir, otro cada día), **Porque viste <título>** (3), **<Tema> para ti** (2), **<Tema> y <tema>
  para ti**, **Sigue la saga** (las partes que le faltan de lo que vio; si son menos de 8 se llena con sagas enteras de su gusto y se
  llama «Sagas para maratonear»; con menos de 8 en total no sale), **Nuevos para ti**, **Más de <persona>**, **Volver a ver** (lo que le encantó hace más
  de un mes), **Porque agregaste <título> a Mi lista**.
- **Las filas de siempre en su orden**: sus temas suben, los que no le gustan bajan; **dentro de cada fila lo suyo
  primero, lo ya mostrado más atrás y lo ya visto al final**. El Top 10 queda en su orden.
- La app pone arriba, como siempre, «Continuar viendo» y «Mi lista».

**Ver qué sabe de un perfil o equipo**: panel → `taste {profile}` o `taste {device}` (géneros, países, personas, qué le
gusta y qué no, búsquedas, si es infantil, y `inicio`: las filas del último inicio armado con sus primeros títulos).

**Consumo**: el inicio de un perfil o equipo se arma de nuevo solo si cambió su estado (vio algo, tocó Mi lista, buscó),
el día o el inicio de todos: 1 lectura del estado + 1 de lo armado antes + 1 consulta de sugerencias guardadas + hasta 7
consultas al índice (≤ 60 filas; las mismas consultas entre perfiles con los mismos gustos quedan en memoria de la
instancia por el día) + el estado de los candidatos (con memoria) + 1 escritura. Si nada cambió: 1–2 lecturas y 304.
0 subpeticiones. Equipos sin familia: lo mismo (1 petición más por tanda de cambios, como un perfil).

**Probado** (14-12): con 216 títulos de ejemplo y una base de datos de mentira (`personalRows` directo): sin nada visto,
al día siguiente la portada repite 3 de 8 y el comienzo de «Populares» 2 de 6, y otro equipo el mismo día ve otro
orden; quien vio 2 de ciencia ficción tiene 7 de 10 de ciencia ficción arriba en «Elegidos» y «Ciencia ficción para
ti»; un perfil infantil no tiene nada de terror, crimen ni suspenso arriba y su fila «Infantiles» sube sobre «Noche de
terror»; ir en el 3×5 de una serie vale 3,5 (recién empezada, 0,35); ver 4 de crimen pone crimen arriba al instante. Y
con la API local (wrangler dev): un equipo sin familia recibe su inicio propio (304 si no cambió), manda lo que ve y su
inicio pasa a ser personal; un equipo desconocido recibe el de todos.

### 5.ª versión (30-12, `ALGO_V` 8): gustos de 200.000 personas, todo el catálogo con puntaje y búsqueda que entiende

El usuario: «dedícate a full a mejorar el algoritmo de recomendaciones, que sea como Netflix o hasta mejor, tanto en feed
como en búsqueda». Reemplaza los pasos 3, 4 y 5 de arriba (candidatos, puntaje y resultado). Lo que se encontró antes de
empezar: (a) la vuelta diaria del índice **ocultaba cada 24 h ~7.400 títulos** (los de Nuve+, Netflix y Prime: El Padrino, Los
Simpson, Breaking Bad, Friends…; arreglado en `catalog.js`, `crawlStep`), (b) **dos tercios del catálogo visible no tenía
sugerencias de TMDB** guardadas, así que el algoritmo no los veía, y (c) solo se miraban ~300 candidatos por perfil.

**El índice** (`scripts/rec-index.mjs`, una vez al día al publicar la web → Pages `rec/`; datos en `scripts/rec-datos`,
hechos con `scripts/rec-modelo`, ver su LEEME). Por cada título:
- un **vector de gusto** (96 números): dos títulos con vectores parecidos les gustan a las mismas personas. Sale de 32
  millones de notas de 200.000 personas (MovieLens, solo películas) y de 2 millones de valoraciones de 479.000 personas en
  Amazon (3.300 series y 10.700 películas), en UN solo espacio (`scripts/rec-modelo/amazon/joint.py`): 7.200 películas de
  MovieLens, 2.300 películas más y 2.200 series. Lo demás (estrenos, lo latino) se ubica por de qué trata, por lo que TMDB
  recomienda junto a eso y por sus votos en IMDb;
- un **vector de significado** (128 números): de qué trata (modelo bge-m3 sobre título, géneros, etiquetas, sinopsis y
  personas, y las etiquetas que la gente les puso a las películas en MovieLens), y lo mismo para 83.000 palabras;
- sus **24 más parecidos** que se pueden ver (gusto + significado + TMDB + saga), géneros, países, año, duración, nota de
  IMDb «justa» (con pocos votos se acerca al promedio), votos, saga y las filas por tema en que calza.
El Worker lo baja una vez cada 12 h por instancia (`gustos.js` ~5,5 MB para el inicio; `semantico.js` ~4 MB para buscar) y
lo usa sin convertir nada: **0 lecturas de D1 para ponerle puntaje a todo el catálogo**.

**El puntaje** (`scoreAll`, `WEIGHTS`): personas con sus mismos gustos (1,1) + votos de los parecidos a lo que vio (0,2) + géneros (0,13) y
países (0,16) + calidad + conocido + un empujón a los estrenos, por su preferencia de película o serie; lo que dejó a medias
resta. Con poco visto pesa más lo bueno y conocido. Los pesos se eligieron probando con personas que el modelo no vio.
**Lo que les gustó a otros hogares de la app** (`homesTaste`, `neighbours`; peso 1,1, `ALGO_V` 9): de cada título, cuántos
hogares lo vieron con ganas (película en un 60 %, 2 capítulos o en Mi lista), y pesan más los que han visto lo mismo que este
perfil. Un hogar = una familia con todos sus perfiles y equipos; el propio no cuenta, y un título de un solo hogar tampoco (no es
tendencia y diría qué ve esa familia). Se cuenta una vez al día para todos (kv `casas:1`).
Perfil infantil (`kidness`, de 0 a 1): casi todo lo que le gusta es infantil y ya van 4 títulos (con 1 o 2 pesa menos: Shrek lo ve
cualquiera). Con 2 o más de adultos vistos con ganas **no es un niño, es la casa entera**: hasta la `ALGO_V` 8 a esos perfiles se
les hundían las series que sí veían. `kidsOnly`: 4 o más, 88 % y nada de adultos. Lo de adultos se aparta por la edad de la
ficha o, si no hay, por los géneros (`audience`).

**El inicio** (`planFor` + `personalRows`): el puntaje de hoy = puntaje − lo ya mostrado sin tocarlo + un poco de azar propio
del perfil y el día. Con eso:
- **Filas por tema elegidas para cada perfil**: de ~180 temas (daily.js + mas.js) salen 14, de la que más le conviene a la que
  menos: cuánto le gustarían sus 12 primeros títulos, sin contar los que ya se ven en otra fila; baja si el tema se repite o
  si esa fila se le mostró días seguidos. «30 filas más» sigue con las que vienen en ese mismo orden.
- **«Elegidos para ti»** con las proporciones de sus gustos (si ve 60 % comedia y 40 % crimen, la fila también), sin dos muy
  parecidos seguidos y, cada 5.º lugar, una joya: muy bien evaluada y poco conocida.
- **«Porque viste…»** de hasta 3 títulos que no se parezcan entre sí; nuevas: **«Joyas que quizás no conoces»**, **«Quienes ven
  lo mismo que tú también vieron»**, **«Películas de menos de hora y media»**, **«Clásicos que te faltan por ver»**.
- Un título que ya se ve al comienzo de una fila no vuelve a salir al comienzo de otra.
Si el índice no se puede leer, sale el inicio de todos (y no se guarda: se reintenta).
**El cálculo va en un núcleo compilado** (`worker/src/nucleo.wasm`, hecho desde `scripts/rec-modelo/nucleo.c`; lo maneja
`kernel.js`). El plan gratis de Cloudflare corta con 503 la respuesta que gasta mucho procesador (8 de 48 en una prueba con
varias a la vez); en JavaScript ponerle puntaje a los 31.000 títulos tomaba 17–25 ms y así toma 1–5, con los mismos resultados. El
plan entero del día de un perfil bajó de 12–24 ms a 4–10. Para cambiar la fórmula se edita el `.c` y se compila con el
comando que trae arriba.

**Las sugerencias de cada ficha** (`indexRelated` en `related.js`) salen del mismo índice, al instante y para todo título.

**La búsqueda** (`searchplus.js`):
- **entiende lo que se pide** (`understand`): «series como Dark», «parecidas a Titanic», «terror de los 90», «mejores comedias»,
  «películas de guerra», «comedia romántica», «novela turca», «películas cortas para niños», «estrenos»; entre los que
  cumplen, primero los que de verdad tratan de eso (comedia romántica no es Forrest Gump aunque lleve las dos etiquetas);
- **los temas** (`byTopic`): «zombies», «navidad», «mafia», «viajes en el tiempo», «autos», «dinosaurios»… traen lo que trata de
  eso, lo más conocido primero, aunque no lo diga el nombre (El Padrino para «mafia»). Un tema es una etiqueta entera que la
  gente les puso a 12 títulos o más;
- **por de qué trata** (`semantico.js`) cuando nada se llama así: «un perro que espera a su dueño» → Hachiko. Junta el
  significado (sinopsis y etiquetas de la gente), las palabras por su raíz (BM25) y lo conocido que es. Entiende palabras de
  aquí (`LOCAL`: chanchito, polola, auto, arrancarse). Lo escrito lo lee el modelo grande de Workers AI si hay cupo y contesta
  en 0,45 s; si no, la tabla de palabras: nunca depende del cupo;
- **cómo lo diría la gente** (`saidLike`): ~380 de los títulos más conocidos llevan frases escritas a mano («un barco enorme que se
  hunde» → Titanic; `scripts/rec-datos/frases.txt` → `rec/frases.json`, 33 KB). Lo escrito que se parece a una sube ese título. Para
  sumar otra: agregarla al archivo (el índice se rearma solo al publicar);
- **un género y de qué trata** (`lead`): «documentales de animales», «comedias con perros», «película coreana de zombies»: primero lo
  que cumple el género, el país o la década y trata de eso; el género tiene que ir adelante («una niña poseída» no pide
  películas de niños);
- **filas ya hechas** (`ASK_ROW`): «ganadoras del Óscar» (lista de Wikidata en `paises.js`, también es una fila nueva del inicio) y
  «basadas en hechos reales»; «películas chilenas» trae primero las que son solo de ahí;
- una persona, un género, y los nombres que empiezan igual («ma»), en el orden de lo que más le gustaría a ese perfil;
- tras un título que calza, los más parecidos; también si ese título existe pero hoy no se puede ver.

**Medido, inicio** (con películas y personas que el modelo no vio; de los 30 primeros recomendados, qué parte eran de verdad de
las que a esa persona le gustaron, con 1 / 3 / 6 / 12 títulos vistos): **0,28 / 0,37 / 0,42 / 0,48**; recomendando solo lo más
conocido, 0,24 / 0,24 / 0,22 / 0,24. Sin contar las 200 más famosas (acertar lo que no es obvio): 0,24 / 0,29 / 0,34 / 0,40
contra 0,09. El método anterior (géneros + sugerencias de TMDB) daba 0,10 con 6 vistas.
**Series** (personas de Amazon apartadas; se esconde una serie que les gustó): entre las 10 primeras, **0,20**; ubicadas solo por
de qué tratan, 0,13; por conocidas, 0,12 (entre 30: 0,37 / 0,25 / 0,24). Por eso se sumó Amazon.

**Series, 2.ª vuelta (31-12, `ALGO_V` 10; el usuario: «sigue mejorando las recomendaciones de series»).** Con personas de Trakt que el
modelo no vio (979; se les muestra 1 / 3 / 6 / 12 cosas que vieron y se mira cuántas de las 10 primeras series vieron después):

| | 1 | 3 | 6 | 12 |
|---|---|---|---|---|
| Antes (Amazon) | 0,13 | 0,16 | 0,17 | 0,18 |
| Solo las más conocidas (IMDb) | 0,17 | 0,17 | 0,17 | 0,17 |
| Ahora | 0,29 | 0,32 | 0,33 | 0,34 |

O sea, antes el gusto en series no servía más que ordenar por conocidas. Qué cambió:
- **el gusto de series sale de Trakt** (880.000 «esta persona vio esta serie», casi todo 2020–2025), junto con MovieLens y Amazon en el
  mismo espacio; las películas quedaron igual (0,29 / 0,38 / 0,43 / 0,47). Películas y series se comparan cada una con las suyas;
- **parecidas = las que ven las mismas personas** (`juntos.bin`): Friends → Cómo conocí a tu madre; The Good Doctor → New Amsterdam;
- **qué tan conocido es, en Chile** (`famous`): votos de IMDb + Wikipedia desde Chile y Top 10 de Netflix Chile + público de hoy;
- **gusto marcado** (`mark`, `nicho`): si casi todo lo que ve son teleseries, anime, turcas o coreanas, eso pesa de verdad (la gente de
  Trakt casi no ve teleseries: a quien veía Betty la fea le salía Juego de Tronos). Con pocos datos de una serie manda de qué trata;
- **un perfil con algo infantil ya no esconde tanto lo de adultos** (`kid`, `kc`), salvo uno de niños de verdad (`kidsOnly`);
- filas nuevas: **«De lo que se habla en Chile»** (`scripts/chile.mjs`: Wikipedia desde Chile los últimos 14 días y Netflix Chile; se
  renueva cada día) y **«Series que te van a atrapar»**.

**Filas de cada fecha** (`worker/src/fechas.js`, 31-12; el usuario: «ya es 31 y no hay recomendaciones para este año viejo y un nuevo
año»): un calendario con sus días y sus filas, en el inicio de todos y en el de cada perfil (la primera, lo primero de todo; ordenadas a
su gusto; en un perfil de niños solo si quedan títulos para ellos). Fin de año (26-12 al 10-01: «Para despedir el año» / «Para esperar
las 12» / «¡Feliz 2027!», «Lo mejor de 2026», «Para prender la fiesta», «Año nuevo, vida nueva»), San Valentín, Semana Santa, Día de la
Madre, del Padre y del Niño, Fiestas Patrias, Día de las Iglesias Evangélicas (31-10; Halloween no, pedido del usuario); Navidad arriba hasta el 25 y después más abajo hasta el 31. Buscar «año
nuevo», «semana santa», «películas cristianas» o «día de la madre» trae esas listas. Para otra fecha: agregarla a `seasons`.

**Medido, búsqueda por descripción** (50 descripciones escritas a mano, `scripts/rec-modelo/queries.json`; con la tabla de
palabras, sin Workers AI): la película que era sale primera en 24 y entre las 10 primeras en 39; con las frases escritas a mano,
40 y 45 (esa medida es optimista: quien escribió las frases conocía las descripciones). De 16 descripciones nuevas, 15 primeras.

**Revisarlo con los perfiles de verdad sin ver nada de nadie**: `GET /v1/rec/eval?p=<n>&k=<n>` esconde uno de los títulos que
le gustaron a un perfil y dice solo en qué lugar lo pone (y en cuál quedaría por popularidad), con cuánto puso cada parte del
puntaje (`partes`) y `&w={"casa":0}` para probar otros pesos sin publicar. 30-12, 98 casos: (31-12, ya publicado): series, de lugar 95
a 35 con el gusto de Trakt y lo de Chile (por popularidad, 165), y entre las 50 primeras el 56 % (antes 39 %); películas, de 171 a
~120 (por popularidad, 444). Sin lo de los otros hogares, series 248: es la señal que más pesa.

### Orden de las filas de siempre (14-12, 3.ª versión, `ALGO_V` 3)

El usuario vio «Lucha libre» arriba con un perfil que solo vio «31 Minutos: Calurosa Navidad» y «Mi pobre angelito». Las filas que no eran tema del día valían 0 y quedaban fijas. Ahora: cada fila tiene tema (las de videoapi.la `wwe`/`anime`/`novel` y las demás por su nombre, `ROW_KEY`/`ROW_KEY_RE`), sube por cuánto de sus primeros 15 títulos calza con el perfil (`itemsAff`) y, si es de nicho y no le gusta (o de adultos en un perfil infantil), va al final del inicio (`offTaste`), sin quitarla. Ver un evento de WWE (`va-wwe-…`) o buscar «lucha»/«wwe» suma al gusto `lucha`.

### Nombres, micro-géneros y Top 10 (14-12, 4.ª versión, `ALGO_V` 4; app 1.9.449 / LG 1.11.31)

El usuario: «mejora a full el algoritmo… que sea igual al de Netflix, que el top10 tenga sustento» y «que no tenga nombres
como "Películas nuevas" o "Destacados", se ve muy amateur». Cambios:
- **Nombres**: «Elegidos para <nombre del perfil>» («Casa» y equipos sin familia: «para ti»); las filas por gusto llevan el
  nombre con gancho del tema de `daily.js` («Thrillers de infarto», no «Suspenso para ti») o `GUSTO_NAMES`; dos gustos
  juntos, `COMBO_NAMES` («Thrillers de crimen»); «Estrenos que te van a gustar», «Para volver a ver». La portada (antes
  «Destacados») no tiene nombre: es el banner/carrusel. Los nombres de las filas de todos los pone la API (v=3).
- **Micro-géneros por perfil** (`MICRO`): de sus 3 gustos más fuertes, hasta 2 filas de micro-géneros (comedias románticas,
  thrillers psicológicos, atracos, cine negro, slashers, series de médicos o abogados, crímenes reales…) que ese día no
  estén en el inicio de todos. Es lo que hace Netflix: elegir qué filas ve cada persona.
- **Top 10 con sustento** (`top10.js`): Top 10 oficial de Netflix en Chile + lo que ven 2 o más hogares de la app. En el
  inicio de cada perfil queda en su orden (no se personaliza: es un ranking).
- **Búsqueda** (`searchplus.js`): una búsqueda de un tema sale en el orden de los gustos del perfil o equipo; tras un título
  que calza, sus títulos relacionados.

## Equipos en el panel: conectado, perfil, historial y «Pedir actualizar» (15-12, APK 1.9.479 / LG y Samsung 1.11.42)

Pedidos del usuario: «más control de los dispositivos conectados en el panel familia (tanto los con familia como los
sin) como una red social: conectado / desconectado (última conexión), solicitarle que actualice la app desde el panel le
envía el mensaje de actualizar, saber su historial de canales y películas/series» y «saber qué dispositivos están
conectados a qué familia y a qué perfil».

- **La app avisa su estado** (`POST /v1/fam` acción `presence`, con `X-Dev`; Android `tv/Presence.kt`, LG/Samsung
  `webos/js/presence.js`): con la app a la vista, al abrirse, cada 5 min y 30 s después de empezar a ver otra cosa;
  al quedar atrás manda `on: false` («desconectado»). Lleva la versión, el perfil activo (`p`) y lo que se ve
  (`w`: `t` «l» canal / «v» película o serie, `k` clave, `n` nombre, `ep` «T1:E3 · nombre»). Qué se ve lo dice la
  pantalla abierta: el reproductor (solo con el video andando) y En vivo (el canal que suena).
- **Historial del equipo**: lo visto 1 minuto o más (cada canal, película o capítulo, con los minutos y el perfil) va en
  `done` y la API lo agrega a `fam_devices.log` (hasta 150; lo mismo seguido con menos de 15 min de corte se junta en una
  línea). Sin internet queda en el equipo y sale en el próximo aviso.
- **Pedir actualizar**: el panel guarda un pedido en `fam_devices.cmd`; la API lo entrega UNA vez en el próximo aviso del
  equipo (máx. 5 min con la app abierta; si no, al abrirla) y anota cuándo lo recibió (`got`). Android busca la versión
  nueva en silencio, la baja y ofrece «Instalar» en la pantalla a la vista (nunca sobre una película: al salir de ella;
  si ya está al día, nada). LG: busca ya (sin esperar las 6 h ni el «Más tarde») y saca el cuadro «Actualizar ahora».
  Samsung: busca el código nuevo como desde Configuración.
- **Panel `/familias`**: arriba «Conectados ahora» (equipo, familia o «Sin familia», perfil y qué ve) y un botón para
  pedir actualizar a todos los desactualizados; en cada familia y en «Equipos sin familia», el estado (● Conectado ·
  viendo X / Desconectado · última conexión hace N), el perfil, la versión con «Desactualizada» si no es la última
  (comparada con `apk/version.json`, `lg/version.json` y `samsung/version.json`), «Historial» (se abre debajo, lo más
  nuevo primero) y «Pedir actualizar». Se refresca solo cada minuto mientras está a la vista.
- Conectado = el último aviso dijo «a la vista» y llegó hace menos de 16 min. Las versiones viejas (sin este aviso) solo
  muestran «Última vez hace N».
- API: migración `0039` (`fam_devices.live`, `log`, `cmd`); acciones del panel `devUpdate {device | devices[]}`,
  `devCancel`, `devHistory {device}`; `list` trae por equipo `online`, `profile`, `now`, `cmd`.
- **Consumo**: con la app abierta, 1 petición cada 5 min por equipo (+1 al cambiar lo que se ve, juntado 30 s; +1 al
  cerrar), 1 lectura por aviso y 1 escritura solo si algo cambió o pasaron 9 min (~6 por hora por equipo abierto; con
  15 equipos abiertos todo el día, ~2.200 al día). Con la app cerrada, nada. Pedir actualizar: 1 escritura por equipo.

## Consumo total (REGLA 1)

| Qué | Peticiones | D1 |
|---|---|---|
| Abrir la app (`hello`) | 1 | 2–4 lecturas; 1 escritura como mucho cada 12 h por equipo |
| Inicio del perfil o del equipo sin familia | 1 (304 casi siempre) | ver arriba |
| Lo que ve un equipo sin familia (desde 1.9.447 / LG 1.11.29) | 1 por tanda | 1 lectura + 1 escritura; 1 vez al estrenar la versión |
| Estado del perfil | 1 (304 si no cambió) | 1 lectura |
| Salir del reproductor, tocar Mi lista | 1 | 1 lectura + 1 escritura |
| Aviso de estado (conectado, qué se ve, historial; desde 1.9.479 / LG 1.11.42) | 1 cada 5 min con la app abierta | 1 lectura; 1 escritura si cambió algo o cada ~10 min |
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
  equipo ya no pasa a ningún perfil (20-12; antes al primer perfil elegido, `adopted`). Cada cambio es un evento (`prog`, `cword`, `cwset`, `cwdel`,
  `list`, `q`) que se manda junto a los 2 s; sin internet queda en la cola y se reintenta (30 s → 15 min).
- Inicio por perfil (`Api.home`: `&p=&t=` + `X-Dev`, guardado aparte `home_cache_<perfil>.bin`); las filas del perfil
  (`parati~`, `porque~`, `porquelista~`, `saga~`, `masde~`, `volver~`) pasan tal cual en `Api.arrange`; con inicio del perfil
  la app no arma su «Porque viste» (`Because`).
- **Sin familia (1.9.447 / LG 1.11.29)**: el equipo es su propio perfil `dev` (`Family.DEV`, `Family.sendId`): los
  eventos van a la cola `q:dev` y se mandan con `p: "dev"` (no se trae nada de vuelta), y el inicio se pide con `p=dev` +
  `X-Dev`. La 1.ª vez, lo que el equipo ya tenía se manda una sola vez (`seedDevice`, prefs `fam`/`devSeeded`). Prueba
  `FamilyTest.sinFamiliaTodoQuedaEnElEquipo` y `sinFamiliaMandaLoQueYaTeniaUnaVez`. LG: `Fam.sendId`, `seedDevice`,
  `fam_q:dev`, `fam_devSeeded`.
- Pantallas: Configuración → «Familia y perfiles» (TV) / sección «Familia y perfiles» (celular). El PIN se pide al entrar a un
  perfil con PIN y el desbloqueado se recuerda en el equipo (15-12, pedido del usuario: «que no me pida cada vez que abro la
  app el PIN»; prefs `fam`/`unlocked`, LG `fam_unlocked`); si falta, al abrir la app (`App.onActivityResumed` →
  `FamilyActivity.gateIfNeeded`; Atrás sale de la app). Celular: escanear QR con el lector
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
