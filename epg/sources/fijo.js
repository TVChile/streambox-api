// Fuente EPG: guías FIJAS para canales 24/7 de los que no se puede saber qué capítulo va (pedido del usuario 09-11).
// El canal del Chavo del 8 (vaughnsoft, «serie completa las 24 horas») no mostraba ningún texto en el video: la guía
// dice solo el nombre, en bloques de 1 hora (así la barra de avance se mueve), sin descripción ni imagen. Desde el
// 29-11 el canal escribe el capítulo y lo lee maraton.js (va antes en 'sources'): esta guía queda solo de respaldo. Para agregar otro: una línea en FIJOS y su emparejamiento en channels.json (`match`).
//
// Diferencia Radio TV (09-12, pedido del usuario con su programación: «todas las semanas dan lo mismo»): parrilla
// fija de lunes a viernes y de sábado y domingo, con descripción e imagen. Las imágenes de diferenciatv.cl/imagenes/
// que venían en la programación daban 404 (se quitaron: la app pone la del canal). Cada día termina con «Cierre de
// transmisiones» hasta las 08:00 del día siguiente (stop < start = cruza la medianoche, ver build.js).
//
// Consumo (REGLA 1): 0 descargas (se arma aquí mismo).

export const id = 'fijo';
export const name = 'Guías fijas';

const TZ = 'America/Santiago';
const FIJOS = [
  { id: 'chavo-del-8-24h', name: 'El Chavo del 8', title: 'El Chavo del 8' },
];

// Parrilla semanal fija: [hora, programa, descripción, imagen] en orden; el último va hasta el primero del día siguiente
const DIF_SEMANA = [["08:00", "Inicio de Transmisiones", null, "https://i.ytimg.com/vi/TsVRhxDHb0o/maxresdefault.jpg"], ["08:05", "Videos Musicales", "Espacio con videos musicales para comenzar el día.", null], ["09:00", "Noticias en Hora 13 - Primera Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["10:00", "Documentales", "Bloque con documentales de Ciencia, Tecnología, Hitos, Personajes, Naturaleza y más.", null], ["12:00", "Noticias en Hora 13 - Segunda Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["13:00", "Recitales", "Las principales presentaciones en vivo de tus artistas favoritos y sin interrupciones.", null], ["16:00", "Noticias en Hora 13 - Tercera Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["17:00", "Cine Western", "Películas del Antiguo Oeste y clásicos del cine.", null], ["19:00", "Series", "Espacio con interesantes series que te mantendrán expectante.", null], ["20:00", "Noticias en Hora 13 - Cuarta Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["21:00", "Documentales", "Bloque de una hora con documentales de sucesos históricos nacionales e internacionales.", null], ["22:00", "Noche de Películas", "Las mejores películas de Drama, Suspenso, Terror, Ciencia Ficción, Romance y Comedia.", "https://www.happers.es/server/Portal_0010674/img/blogposts/ideas-creativas-para-noche-de-peliculas-en-casa_7055.jpg"], ["23:45", "Series en la Noche", "Capítulos de series para quienes trasnochan y desean despedir el día.", null], ["00:30", "Cierre de Transmisiones", null, "https://i.ytimg.com/vi/TsVRhxDHb0o/maxresdefault.jpg"]];
const DIF_FINDE = [["08:00", "Inicio de Transmisiones", null, null], ["09:00", "Noticias en Hora 13 - Primera Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["10:00", "Cine Infantil", "Bloque de programación dedicado a la emisión de películas para el público infantil.", null], ["12:00", "Noticias en Hora 13 - Segunda Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["13:00", "Recitales", "Las principales presentaciones en vivo de tus artistas favoritos y sin interrupciones.", null], ["16:00", "Noticias en Hora 13 - Tercera Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["17:00", "Cine en Familia", "Bloque de programación dedicado a la emisión de películas para disfrutar en familia.", null], ["18:45", "Series Tarde", "Espacio con interesantes series que te mantendrán expectante.", null], ["20:00", "Noticias en Hora 13 - Cuarta Edición", "Espacio informativo de Diferencia TV con entrevistas, notas y reportajes de los principales hechos noticiosos de la Comuna, Región y País.", "https://i.ibb.co/9dCHBKg/Whats-App-Image-2026-02-03-at-14-57-46.jpg"], ["21:00", "Documentales", "Bloque de una hora con documentales de sucesos históricos nacionales e internacionales.", null], ["22:00", "Noche de Películas", "Las mejores películas de Drama, Suspenso, Terror, Ciencia Ficción, Romance y Comedia.", "https://www.happers.es/server/Portal_0010674/img/blogposts/ideas-creativas-para-noche-de-peliculas-en-casa_7055.jpg"], ["23:45", "Series en la Noche", "Para quienes trasnochan, capítulos de series para despedir el día.", null], ["00:45", "Cierre de Transmisiones", null, "https://i.ytimg.com/vi/TsVRhxDHb0o/maxresdefault.jpg"]];
const SEMANALES = [
  { id: 'diferencia', name: 'Diferencia Radio TV', days: { 1: DIF_SEMANA, 2: DIF_SEMANA, 3: DIF_SEMANA, 4: DIF_SEMANA, 5: DIF_SEMANA, 6: DIF_FINDE, 7: DIF_FINDE } },
];
function weekly(f) {
  const grid = {};
  for (let d = 1; d <= 7; d++) {
    const list = f.days[d];
    const next = f.days[(d % 7) + 1];
    grid[d] = list.map(([start, title, desc, image], i) => ({ start, stop: (list[i + 1] || next[0])[0], title, desc: desc || null, image: image || null }));
  }
  return { id: f.id, name: f.name, tz: TZ, source: id, grid, tvgId: [f.id] };
}

const hm = (h) => `${String(h % 24).padStart(2, '0')}:00`;

export async function fetchSource() {
  return [...SEMANALES.map(weekly), ...FIJOS.map((f) => {
    const grid = {};
    for (let d = 1; d <= 7; d++) {
      grid[d] = Array.from({ length: 24 }, (_, h) => ({ start: hm(h), stop: hm(h + 1), title: f.title, desc: null, image: null }));
    }
    return { id: f.id, name: f.name, tz: TZ, source: id, grid, tvgId: [f.id] };
  })];
}
