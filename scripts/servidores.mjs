// De la dirección de un reproductor a su código (26-12, pedido del usuario: «que las fuentes den todo de sí… da igual el
// reproductor que tenga»). Lo usan todos los índices (LatAnime, AnimeNeon, JKAnime, MonosChinos, RetroTVE, DoramasFlix).
// Formato por capítulo: «abc,sw:xyz,ok:123» (sin prefijo = Filemoon); lo lee worker/src/codigos.js (mismos prefijos) y la
// app abre cada servidor desde la casa (EmbedHosts.kt; LG: sources.js). Un servidor nuevo: una línea aquí, su prefijo en
// codigos.js, su nombre en hosters.js y cómo abrirlo en las dos apps.
//
// No van (revisado el 26-12): Voe, Doodstream y Vidhide piden comprobar que es una persona (no se salta); Mega, Mediafire y
// 1fichier son descargas; Fembed, Videobin, Vidlox, Lulustream (dominios viejos), Google Drive de esos sitios y Vembed ya no
// existen. Streamtape: sin probar (el entorno de la sesión no lo alcanza).
const HOSTS = [
  // [prefijo, expresión]. El orden es el de preferencia
  ['', /^https?:\/\/[^/]*(?:byse[a-z]*|filemoon)\.[a-z.]+\/[ed]\/([A-Za-z0-9]{4,64})/i], // Filemoon (1080p)
  ['sw', /^https?:\/\/(?:www\.)?(?:streamwish|embedwish|hanerix|hglink|hgcloud|ghbrisk|wishembed|strwish|awish|playerwish|sfastwish|wishfast|cdnwish|mwish|dwish|flaswish|obeywish|jodwish|swhoi|swdyu|iplayerhls|wishonly|streamhg)\.[a-z.]+\/(?:e|v|f)\/([A-Za-z0-9]{6,32})/i],
  ['mp', /^https?:\/\/(?:www\.)?mp4upload\.com\/(?:embed-)?([A-Za-z0-9]{8,20})(?:\.html)?/i], // el archivo original
  ['ok', /^(?:https?:)?\/\/(?:www\.|m\.)?ok\.ru\/video(?:embed)?\/(\d{5,20})/i],
  ['uq', /^https?:\/\/(?:www\.)?uqload\.[a-z]+\/(?:embed-)?([A-Za-z0-9]{8,20})(?:\.html)?/i],
  ['yu', /^https?:\/\/(?:www\.)?yourupload\.com\/(?:embed|watch)\/([A-Za-z0-9]{6,32})/i],
  ['mx', /^https?:\/\/(?:www\.)?(?:mixdrop|mxdrop|mdy48tn97|mdbekjwqa)\.[a-z]+\/[ef]\/([A-Za-z0-9]{6,32})/i],
  ['sd', /^https?:\/\/(?:www\.)?sendvid\.com\/(?:embed\/)?([A-Za-z0-9]{6,20})/i], // puede dar un relleno: casi al final
  ['sv', /^https?:\/\/(?:www\.)?savefiles\.com\/(?:embed-|e\/|d\/)?([A-Za-z0-9]{6,32})(?:\.html)?/i],
  ['va', /^https?:\/\/(?:www\.)?vidara+\.[a-z]+\/e\/([A-Za-z0-9_-]{6,32})/i],
];
const MAX = 5; // por capítulo: de sobra para que uno sirva, sin engordar el índice

/** De varias direcciones de reproductores, los códigos que la app sabe abrir (uno por servidor, en orden de preferencia). */
export function codesOf(urls) {
  const out = [];
  for (const [pre, re] of HOSTS) {
    for (const u of urls) {
      const m = re.exec(String(u || '').trim());
      if (m) { out.push(pre ? `${pre}:${m[1]}` : m[1]); break; }
    }
  }
  return out.slice(0, MAX).join(',');
}

// Los capítulos leídos antes del 26-12 solo guardaron Filemoon/Savefiles: se vuelven a leer de a poco (los que quedaron sin
// nada, primero) para sumar los demás servidores. Un estado lleva `v2[<clave>] = 1` cuando su página ya se releyó entera
export const CODES_V = 2;
