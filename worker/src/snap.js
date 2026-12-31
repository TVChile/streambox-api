// Copia en UNA fila de una tabla chica que se lee entera muy seguido (31-12, el usuario sobre las lecturas de D1: «igual
// es mucho»). Los cambios de /mifuente (~800 filas) y lo asignado a Mi fuente (~345) se leían enteros en cada instancia
// nueva y cada 5 min: ~870.000 lecturas en 8 horas, la mitad del gasto normal del día. Ahora la tabla queda guardada como
// JSON en una fila de kv: 1 lectura en vez de cientos.
//   - La arma SQLite en una sola orden (INSERT … SELECT): nadie puede guardar una copia vieja encima de un cambio.
//   - QUIEN ESCRIBE EN LA TABLA SUELTA LA COPIA EN EL MISMO batch (snapDrop); la próxima lectura la arma de nuevo.
//   - Por si algo la cambia por fuera (una migración), se rearma sola cada 24 h; una migración debe borrar además
//     la fila 'snap:<nombre>' de kv.
// Consumo: 1 lectura por carga; al cambiar algo y una vez al día, la tabla entera y 1 escritura.
const DAY = 24 * 3600 * 1000;
const TABLES = {
  edits: "json_array(type, id, name, overview, poster, background, logo, keyart, updated) FROM title_edits",
  mine: "json_array(title_key, bucket) FROM (SELECT title_key, bucket FROM my_videos ORDER BY title_key)",
};
const cut = (t) => { const i = t.indexOf(' FROM '); return [t.slice(0, i), t.slice(i)]; };

export const snapGet = (db, name) => db.prepare('SELECT value, fresh FROM kv WHERE key = ?').bind(`snap:${name}`);
export const snapDrop = (db, name) => db.prepare('DELETE FROM kv WHERE key = ?').bind(`snap:${name}`);

/** Filas (como listas) de la copia ya leída con snapGet (`row`); si no hay o tiene más de un día, se arma. */
export async function snapRows(db, name, row, now = Date.now()) {
  if (row?.value && now < row.fresh) return JSON.parse(row.value);
  const [expr, from] = cut(TABLES[name]);
  try {
    const made = await db.prepare(`INSERT OR REPLACE INTO kv (key, value, fresh, expires) SELECT ?, json_group_array(${expr}), ?, ?${from} RETURNING value`)
      .bind(`snap:${name}`, now + DAY, now + 3650 * DAY).first('value');
    if (made) return JSON.parse(made);
  } catch { /* sin escrituras por hoy: se lee la tabla */ }
  return JSON.parse(await db.prepare(`SELECT json_group_array(${expr}) AS value${from}`).first('value'));
}
