// Fuente EPG: guías FIJAS para canales 24/7 de los que no se puede saber qué capítulo va (pedido del usuario 09-11).
// El canal del Chavo del 8 (vaughnsoft, «serie completa las 24 horas») no mostraba ningún texto en el video: la guía
// dice solo el nombre, en bloques de 1 hora (así la barra de avance se mueve), sin descripción ni imagen. Desde el
// 29-11 el canal escribe el capítulo y lo lee maraton.js (va antes en 'sources'): esta guía queda solo de respaldo. Para agregar otro: una línea en FIJOS y su emparejamiento en channels.json (`match`).
//
// Diferencia Radio TV (09-12) pasó a la programación propia que se edita en /epg (sources/manual.js, migración 0032).
//
// Consumo (REGLA 1): 0 descargas (se arma aquí mismo).

export const id = 'fijo';
export const name = 'Guías fijas';

const TZ = 'America/Santiago';
const FIJOS = [
  { id: 'chavo-del-8-24h', name: 'El Chavo del 8', title: 'El Chavo del 8' },
];


const hm = (h) => `${String(h % 24).padStart(2, '0')}:00`;

export async function fetchSource() {
  return [...FIJOS.map((f) => {
    const grid = {};
    for (let d = 1; d <= 7; d++) {
      grid[d] = Array.from({ length: 24 }, (_, h) => ({ start: hm(h), stop: hm(h + 1), title: f.title, desc: null, image: null }));
    }
    return { id: f.id, name: f.name, tz: TZ, source: id, grid, tvgId: [f.id] };
  })];
}
