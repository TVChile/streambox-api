// Lee el encabezado de un MKV (los primeros KB que ya se descargan al verificar el enlace)
// para saber, antes de reproducir: duración, video (códec, resolución) y pistas de audio y
// subtítulos (idioma, códec, canales). Así cualquier cliente elige bien sin descargar nada más.

const ID = {
  EBML: 0x1a45dfa3,
  Segment: 0x18538067,
  Info: 0x1549a966,
  TimecodeScale: 0x2ad7b1,
  Duration: 0x4489,
  Tracks: 0x1654ae6b,
  TrackEntry: 0xae,
  TrackType: 0x83,
  CodecID: 0x86,
  Language: 0x22b59c,
  LanguageBCP47: 0x22b59d,
  Name: 0x536e,
  FlagDefault: 0x88,
  Video: 0xe0,
  PixelWidth: 0xb0,
  PixelHeight: 0xba,
  Audio: 0xe1,
  Channels: 0x9f,
  Cluster: 0x1f43b675,
};

const CODECS = {
  'V_MPEGH/ISO/HEVC': 'H265', 'V_MPEG4/ISO/AVC': 'H264', V_AV1: 'AV1', V_VP9: 'VP9', V_VP8: 'VP8',
  A_EAC3: 'EAC3', A_AC3: 'AC3', A_OPUS: 'OPUS', A_DTS: 'DTS', A_TRUEHD: 'TRUEHD', A_FLAC: 'FLAC', A_VORBIS: 'VORBIS', A_MPEG_L3: 'MP3',
  'S_TEXT/UTF8': 'SRT', 'S_TEXT/ASS': 'ASS', 'S_TEXT/SSA': 'SSA', 'S_TEXT/WEBVTT': 'VTT', S_HDMV_PGS: 'PGS', S_VOBSUB: 'VOBSUB',
};
const codecName = (id) => CODECS[id] || (id?.startsWith('A_AAC') ? 'AAC' : id || null);

// Variable-length integer de EBML. keepMarker: true para IDs, false para tamaños.
function vint(b, pos, keepMarker) {
  const first = b[pos];
  if (first === undefined || first === 0) return null;
  let len = 1;
  while (len <= 8 && !(first & (0x80 >> (len - 1)))) len++;
  if (len > 8 || pos + len > b.length) return null;
  let value = keepMarker ? first : first & (0xff >> len);
  let allOnes = value === (0xff >> len);
  for (let i = 1; i < len; i++) {
    value = value * 256 + b[pos + i];
    if (b[pos + i] !== 0xff) allOnes = false;
  }
  return { value, len, unknown: !keepMarker && allOnes };
}

const uint = (b, s, e) => {
  let v = 0;
  for (let i = s; i < e; i++) v = v * 256 + b[i];
  return v;
};
const float = (b, s, e) => {
  const dv = new DataView(b.buffer, b.byteOffset + s, e - s);
  return e - s === 4 ? dv.getFloat32(0) : e - s === 8 ? dv.getFloat64(0) : 0;
};
const str = (b, s, e) => new TextDecoder().decode(b.subarray(s, e)).replace(/\0+$/, '');

// Recorre los elementos hijos de [start, end) y llama a fn(id, dataStart, dataEnd)
function children(b, start, end, fn) {
  let pos = start;
  while (pos < end) {
    const id = vint(b, pos, true);
    if (!id) return;
    const size = vint(b, pos + id.len, false);
    if (!size) return;
    const dataStart = pos + id.len + size.len;
    const dataEnd = size.unknown ? end : dataStart + size.value;
    if (fn(id.value, dataStart, Math.min(dataEnd, b.length), dataEnd > b.length) === false) return;
    if (size.unknown) return;
    pos = dataEnd;
  }
}

export function parseMkvHeader(bytes) {
  const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  const out = { durationSec: null, video: null, audio: [], subtitles: [] };
  let found = false;
  let scale = 1000000;
  let duration = null;

  children(b, 0, b.length, (id, s, e) => {
    if (id === ID.EBML) found = true;
    if (id !== ID.Segment) return;
    children(b, s, e, (cid, cs, ce, truncated) => {
      if (cid === ID.Cluster) return false; // a partir de aquí son datos de video/audio
      if (cid === ID.Info && !truncated) {
        children(b, cs, ce, (iid, is, ie) => {
          if (iid === ID.TimecodeScale) scale = uint(b, is, ie);
          if (iid === ID.Duration) duration = float(b, is, ie);
        });
      }
      if (cid === ID.Tracks) {
        children(b, cs, ce, (tid, ts, te, partial) => {
          if (tid !== ID.TrackEntry || partial) return;
          const t = { type: 0, codec: null, lang: 'und', name: null, default: true, channels: null, width: null, height: null };
          children(b, ts, te, (fid, fs, fe) => {
            if (fid === ID.TrackType) t.type = uint(b, fs, fe);
            else if (fid === ID.CodecID) t.codec = codecName(str(b, fs, fe));
            else if (fid === ID.Language && t.lang === 'und') t.lang = str(b, fs, fe);
            else if (fid === ID.LanguageBCP47) t.lang = str(b, fs, fe);
            else if (fid === ID.Name) t.name = str(b, fs, fe);
            else if (fid === ID.FlagDefault) t.default = uint(b, fs, fe) === 1;
            else if (fid === ID.Video) {
              children(b, fs, fe, (vid, vs, ve) => {
                if (vid === ID.PixelWidth) t.width = uint(b, vs, ve);
                if (vid === ID.PixelHeight) t.height = uint(b, vs, ve);
              });
            } else if (fid === ID.Audio) {
              children(b, fs, fe, (aid, as, ae) => {
                if (aid === ID.Channels) t.channels = uint(b, as, ae);
              });
            }
          });
          if (t.type === 1 && !out.video) out.video = { codec: t.codec, width: t.width, height: t.height };
          if (t.type === 2) out.audio.push({ lang: t.lang, codec: t.codec, channels: t.channels || 2, name: t.name, default: t.default });
          if (t.type === 17) out.subtitles.push({ lang: t.lang, codec: t.codec, name: t.name });
        });
      }
    });
    return false;
  });

  if (!found) return null; // no es un MKV
  if (duration) out.durationSec = Math.round((duration * scale) / 1e9);
  return out.video || out.audio.length ? out : null;
}
