// Generador mínimo de MP4 fragmentado (una pista de video) para Media Source Extensions.
// Los paquetes H264/H265/AV1 de un MKV ya están en el formato que usa MP4: solo se empaquetan.

const enc = (s) => new TextEncoder().encode(s);
const u16 = (n) => [(n >>> 8) & 255, n & 255];
const u32 = (n) => [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255];
const u64 = (n) => [...u32(Math.floor(n / 4294967296)), ...u32(n >>> 0)];
const zeros = (n) => new Uint8Array(n);

function concat(parts) {
  const arrs = parts.map((p) => (p instanceof Uint8Array ? p : Uint8Array.from(p)));
  const out = new Uint8Array(arrs.reduce((n, a) => n + a.length, 0));
  let o = 0;
  for (const a of arrs) {
    out.set(a, o);
    o += a.length;
  }
  return out;
}

const box = (type, ...parts) => {
  const body = concat(parts);
  return concat([u32(body.length + 8), enc(type), body]);
};
const full = (type, version, flags, ...parts) => box(type, [version, (flags >>> 16) & 255, (flags >>> 8) & 255, flags & 255], ...parts);

const MATRIX = [0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000].flatMap(u32);

// Segmento de inicio: ftyp + moov
export function initSegment({ entry, configBox, config, width, height, timescale }) {
  const sampleEntry = box(
    entry,
    zeros(6), u16(1), // reservado, data_reference_index
    zeros(16),
    u16(width), u16(height),
    u32(0x00480000), u32(0x00480000), // 72 dpi
    u32(0), u16(1), // reservado, frame_count
    zeros(32), // compressorname
    u16(0x0018), u16(0xffff),
    box(configBox, config),
  );
  const stbl = box(
    'stbl',
    full('stsd', 0, 0, u32(1), sampleEntry),
    full('stts', 0, 0, u32(0)),
    full('stsc', 0, 0, u32(0)),
    full('stsz', 0, 0, u32(0), u32(0)),
    full('stco', 0, 0, u32(0)),
  );
  const trak = box(
    'trak',
    full('tkhd', 0, 3, u32(0), u32(0), u32(1), u32(0), u32(0), zeros(8), u16(0), u16(0), u16(0), u16(0), MATRIX, u32(width * 65536), u32(height * 65536)),
    box(
      'mdia',
      full('mdhd', 0, 0, u32(0), u32(0), u32(timescale), u32(0), u16(0x55c4), u16(0)),
      full('hdlr', 0, 0, u32(0), enc('vide'), zeros(12), enc('VideoHandler\0')),
      box('minf', full('vmhd', 0, 1, zeros(8)), box('dinf', full('dref', 0, 0, u32(1), full('url ', 0, 1))), stbl),
    ),
  );
  const moov = box(
    'moov',
    full('mvhd', 0, 0, u32(0), u32(0), u32(1000), u32(0), u32(0x00010000), u16(0x0100), zeros(10), MATRIX, zeros(24), u32(2)),
    trak,
    box('mvex', full('trex', 0, 0, u32(1), u32(1), u32(0), u32(0), u32(0))),
  );
  return concat([box('ftyp', enc('isom'), u32(0x200), enc('isom'), enc('iso6'), enc('mp41')), moov]);
}

// Fragmento: moof + mdat. samples: [{ data, duration, cts, key }] en orden de decodificación.
export function mediaSegment(seq, baseDecodeTime, samples) {
  const n = samples.length;
  const dataOffset = 96 + 16 * n; // tamaño fijo de moof + cabecera de mdat
  const table = samples.flatMap((s) => [...u32(s.duration), ...u32(s.data.length), ...u32(s.key ? 0x02000000 : 0x01010000), ...u32(s.cts)]);
  const moof = box(
    'moof',
    full('mfhd', 0, 0, u32(seq)),
    box(
      'traf',
      full('tfhd', 0, 0x020000, u32(1)), // default-base-is-moof
      full('tfdt', 1, 0, u64(baseDecodeTime)),
      full('trun', 1, 0x000f01, u32(n), u32(dataOffset), table), // v1: cts con signo
    ),
  );
  return concat([moof, box('mdat', ...samples.map((s) => s.data))]);
}

// ---------- Cadenas de códec para MediaSource ----------

const hex2 = (n) => n.toString(16).padStart(2, '0');

export function avcCodec(avcC) {
  return `avc1.${hex2(avcC[1])}${hex2(avcC[2])}${hex2(avcC[3])}`.toUpperCase().replace('AVC1', 'avc1');
}

export function hevcCodec(hvcC) {
  if (!hvcC || hvcC.length < 13) return 'hvc1.1.6.L120.90';
  const space = hvcC[1] >> 6;
  const tier = (hvcC[1] >> 5) & 1;
  const profile = hvcC[1] & 31;
  let compat = ((hvcC[2] << 24) | (hvcC[3] << 16) | (hvcC[4] << 8) | hvcC[5]) >>> 0;
  let rev = 0;
  for (let i = 0; i < 32; i++) {
    rev = ((rev << 1) | (compat & 1)) >>> 0;
    compat >>>= 1;
  }
  const constraints = [...hvcC.slice(6, 12)];
  while (constraints.length && constraints.at(-1) === 0) constraints.pop();
  const parts = [`${['', 'A', 'B', 'C'][space]}${profile}`, rev.toString(16).toUpperCase(), `${tier ? 'H' : 'L'}${hvcC[12]}`];
  if (constraints.length) parts.push(...constraints.map((b) => b.toString(16).toUpperCase()));
  return `hvc1.${parts.join('.')}`;
}

export function av1Codec(av1C) {
  if (!av1C || av1C.length < 4 || !(av1C[0] & 0x80)) return 'av01.0.08M.08';
  const profile = av1C[1] >> 5;
  const level = av1C[1] & 31;
  const tier = av1C[2] >> 7 ? 'H' : 'M';
  const high = (av1C[2] >> 6) & 1;
  const twelve = (av1C[2] >> 5) & 1;
  const depth = high ? (twelve ? 12 : 10) : 8;
  return `av01.${profile}.${String(level).padStart(2, '0')}${tier}.${String(depth).padStart(2, '0')}`;
}
