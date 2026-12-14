-- Familias y perfiles como Netflix (14-12, pedido del usuario: «4 familias distintas; cada familia con sus perfiles y
-- que no puedan ver los de otra; mi perfil en la TV y en el celular con mis recomendaciones y Continuar viendo»).
-- Detalle completo en PERFILES.md. Sin correos ni contraseñas: cada equipo se identifica con una llave al azar que
-- inventa al instalarse (la API guarda solo su huella) y se une a una familia con un QR o un código de 6 números.

-- Equipos que abrieron la app (con o sin familia). seen_at se escribe como mucho cada 12 h por equipo
CREATE TABLE fam_devices (
  id TEXT PRIMARY KEY,          -- id al azar del equipo (32 letras hex)
  key_hash TEXT NOT NULL,       -- SHA-256 de su llave secreta (la llave nunca se guarda)
  family_id TEXT,               -- NULL = sin familia (la app funciona como siempre)
  name TEXT NOT NULL DEFAULT '',-- «TV LG», «Celular Samsung»… (lo arma la app con el modelo)
  kind TEXT NOT NULL DEFAULT '',-- tv | phone | lg | samsung
  app TEXT NOT NULL DEFAULT '', -- versión de la app
  city TEXT NOT NULL DEFAULT '',-- ciudad que dice Cloudflare (sin permisos del equipo)
  first_at INTEGER NOT NULL,
  seen_at INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX fam_devices_family ON fam_devices (family_id);
CREATE INDEX fam_devices_seen ON fam_devices (seen_at);

CREATE TABLE fam_families (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  ver INTEGER NOT NULL,         -- cambia con cada cambio de perfiles (huella para la app)
  created_at INTEGER NOT NULL
) WITHOUT ROWID;

-- Hasta 5 por familia. El primero se llama «Casa» y no puede tener PIN (house = 1)
CREATE TABLE fam_profiles (
  id TEXT PRIMARY KEY,
  family_id TEXT NOT NULL,
  name TEXT NOT NULL,
  avatar INTEGER,               -- id en fam_avatars (NULL = color con la inicial)
  pin_hash TEXT,                -- NULL = sin PIN
  pos INTEGER NOT NULL DEFAULT 0,
  house INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX fam_profiles_family ON fam_profiles (family_id, pos);

-- Lo de cada perfil en una sola fila: Continuar viendo, Mi lista, historial (para el algoritmo) y búsquedas.
-- 1 lectura y 1 escritura por cambio (al salir del reproductor, al tocar Mi lista…)
CREATE TABLE fam_pstate (
  profile_id TEXT PRIMARY KEY,
  data TEXT NOT NULL,
  ver INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
) WITHOUT ROWID;

-- Códigos de 6 números (y su QR): pair = un equipo quiere entrar a una familia; invite = invitación del panel;
-- visit = una TV recibe una visita. Sirven una vez y vencen (pair/visit 10 min, invite 7 días)
CREATE TABLE fam_codes (
  code TEXT PRIMARY KEY,        -- 6 números
  nonce TEXT NOT NULL,          -- lo que va en el QR (no se puede adivinar)
  kind TEXT NOT NULL,
  device_id TEXT,               -- pair/visit: el equipo que muestra el código
  family_id TEXT,               -- invite: a qué familia entra; pair/visit: la familia que lo aprobó
  state TEXT NOT NULL DEFAULT 'open', -- open | done
  hours INTEGER,                -- visit: cuánto dura la visita
  expires INTEGER NOT NULL,
  created_at INTEGER NOT NULL
) WITHOUT ROWID;
CREATE UNIQUE INDEX fam_codes_nonce ON fam_codes (nonce);

-- Visitas: los perfiles de otra familia en una TV, hasta `until`
CREATE TABLE fam_visits (
  device_id TEXT NOT NULL,
  family_id TEXT NOT NULL,
  until INTEGER NOT NULL,
  PRIMARY KEY (device_id, family_id)
) WITHOUT ROWID;

-- Intentos fallidos de códigos y PIN (5 seguidos = 15 min de espera). Solo se escribe al equivocarse
CREATE TABLE fam_tries (
  k TEXT PRIMARY KEY,           -- «code:<equipo>» o «pin:<equipo>:<perfil>»
  n INTEGER NOT NULL,
  until INTEGER NOT NULL
) WITHOUT ROWID;

-- Imágenes de perfil que sube el administrador desde su panel (base64, ≤ 256x256)
CREATE TABLE fam_avatars (
  id INTEGER PRIMARY KEY,
  grp TEXT NOT NULL DEFAULT '',
  pos INTEGER NOT NULL DEFAULT 0,
  hidden INTEGER NOT NULL DEFAULT 0,
  type TEXT NOT NULL,
  data TEXT NOT NULL,
  updated INTEGER NOT NULL
);

-- Equipos (navegadores) del administrador: solo la huella de su llave
CREATE TABLE fam_admins (
  key_hash TEXT PRIMARY KEY,
  name TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL,
  seen_at INTEGER NOT NULL
) WITHOUT ROWID;
