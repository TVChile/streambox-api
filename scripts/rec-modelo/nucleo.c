// El cálculo pesado de las recomendaciones y la búsqueda (worker/src/kernel.js). Compilado a WebAssembly corre a toda
// velocidad desde el primer pedido; en JavaScript, una instancia recién despertada tardaba 15 a 40 ms y el plan gratis de
// Cloudflare corta a los ~10. Compilar (pip install ziglang):
//   python3 -m ziglang cc --target=wasm32-freestanding -O3 -msimd128 -nostdlib -Wl,--no-entry -Wl,--strip-all \
//     -Wl,--export=alloc -Wl,--export=dots -Wl,--export=nth -Wl,--export=score -Wl,--export=rank -Wl,--export=semtop -Wl,--export=noise -Wl,--export=tops \
//     -o worker/src/nucleo.wasm scripts/rec-modelo/nucleo.c
#include <wasm_simd128.h>
typedef unsigned char u8; typedef signed char i8; typedef unsigned short u16; typedef unsigned int u32;
extern u8 __heap_base;
static u32 top = 0;
void *memset(void *p, int c, unsigned long n) { u8 *a = p; while (n--) *a++ = (u8)c; return p; }

void *alloc(u32 bytes) {
  if (!top) top = (u32)&__heap_base;
  u32 p = (top + 15) & ~15u;
  top = p + bytes;
  u32 need = (top + 65535) >> 16, have = __builtin_wasm_memory_size(0);
  if (need > have && __builtin_wasm_memory_grow(0, need - have) == (u32)-1) return 0;
  return (void *)p;
}

// out[i] = (add ? out[i] : 0) + w * (q × fila i); enteros de 8 bits, d múltiplo de 16
void dots(const i8 *q, const i8 *p, int n, int d, float *out, float w, int add) {
  for (int i = 0; i < n; i++) {
    v128_t s = wasm_i32x4_const(0, 0, 0, 0);
    for (int k = 0; k < d; k += 16, p += 16) {
      v128_t a = wasm_v128_load(q + k), b = wasm_v128_load(p);
      s = wasm_i32x4_add(s, wasm_i32x4_add(wasm_i32x4_dot_i16x8(wasm_i16x8_extend_low_i8x16(a), wasm_i16x8_extend_low_i8x16(b)),
                                           wasm_i32x4_dot_i16x8(wasm_i16x8_extend_high_i8x16(a), wasm_i16x8_extend_high_i8x16(b))));
    }
    int t = wasm_i32x4_extract_lane(s, 0) + wasm_i32x4_extract_lane(s, 1) + wasm_i32x4_extract_lane(s, 2) + wasm_i32x4_extract_lane(s, 3);
    out[i] = (add ? out[i] : 0) + w * (float)t;
  }
}

// El k.º más grande entre los que se ven (flags & 1). kind: 0 películas, 1 series, 2 todo. k ≤ 128
float nth(const float *x, const u8 *flags, const u8 *kinds, int n, int k, int kind) {
  float h[128]; int m = 0;
  for (int i = 0; i < n; i++) {
    if (!(flags[i] & 1) || (kind < 2 && kinds[i] != kind)) continue;
    float v = x[i];
    if (m == k && v <= h[0]) continue;
    int j;
    if (m < k) { for (j = m++; j > 0 && h[j - 1] > v; j--) h[j] = h[j - 1]; h[j] = v; }
    else { for (j = 1; j < k && h[j] < v; j++) h[j - 1] = h[j]; h[j - 1] = v; }
  }
  return m == k ? h[0] : 0;
}

static inline float clamp(float v, float a, float b) { return v < a ? a : v > b ? b : v; }

// Puntaje de cada título (lo explica gustos.js, scoreAll). K: ver el orden abajo
void score(int n, const float *cf, const float *sv, const u32 *g, const u16 *co, const u8 *yr, const u8 *qual, const u8 *votes,
           const u8 *flags, const u8 *kinds, const float *ga, const float *ca, const float *K, float *P) {
  float wcf = K[0], wguess = K[1], cm0 = K[2], cm1 = K[3], wsv = K[4], vm = K[5], strong = K[6], wg = K[7], wc = K[8],
        t0 = K[9], t1 = K[10], kq = K[11], kv = K[12], vs = K[13];
  int now = (int)K[14], kids = (int)K[15], only = (int)K[16];
  u32 infantil = (u32)K[17], adultG = (u32)K[18], animada = (u32)K[19], anime = (u32)K[20];
  for (int i = 0; i < n; i++) {
    u8 f = flags[i];
    if (!(f & 1)) { P[i] = -1; continue; }
    int s = kinds[i];
    float v = wcf * (f & 8 ? 1.0f : wguess) * clamp(cf[i] / (s ? cm1 : cm0), -0.4f, 1.25f) + wsv * clamp(sv[i] / vm, -0.5f, 1.2f);
    float a = 0; int c = 0;
    for (u32 m = g[i]; m; m &= m - 1) { a += ga[__builtin_ctz(m)]; c++; }
    if (c > 1) a /= __builtin_sqrtf((float)c);
    float b = 0;
    for (u32 m = co[i]; m; m &= m - 1) { float x = ca[__builtin_ctz(m)]; if (x > b) b = x; }
    v = strong * v + wg * a + wc * b;
    if (v > 0) v *= s ? t1 : t0;
    v += kq * (qual[i] / 255.0f - 0.45f) + (kv + (s ? vs : 0)) * (votes[i] / 255.0f);
    if (yr[i] && now - yr[i] <= 1) v += 0.07f;
    if (kids) {
      u32 m = g[i];
      int who = f & 4 ? 1 : f & 2 ? -1 : f & 16 ? 0 : m & infantil ? -1 : m & adultG ? 1 : (m & animada) && !(m & anime) && !s ? -1 : 0;
      v += who > 0 ? (only ? -9.0f : -K[21]) : who < 0 ? K[22] : only ? -0.4f : -K[23];
    }
    P[i] = v;
  }
}

// De mayor a menor puntaje, por casilleros. Devuelve cuántos tienen más de -1
int rank(const float *P, int n, u16 *order, u16 *place, u32 *at) {
  float max = -1; int k = 0;
  for (int i = 0; i < n; i++) if (P[i] > max) max = P[i];
  float w = 65535.0f / (max + 1.00001f);
  memset(at, 0, 65537 * 4);
  for (int i = 0; i < n; i++) if (P[i] > -1) { at[(u32)((max - P[i]) * w) + 1]++; k++; }
  for (int b = 0; b < 65536; b++) at[b + 1] += at[b];
  for (int i = 0; i < n; i++) if (P[i] > -1) { u32 j = at[(u32)((max - P[i]) * w)]++; order[j] = (u16)i; place[i] = (u16)j; } else place[i] = 65535;
  return k;
}

// Un poco de azar propio del perfil y el día (0 a amp) a cada título que se ve
void noise(float *P, int n, u32 seed, float amp) {
  u32 r = seed | 1;
  for (int i = 0; i < n; i++) { r ^= r << 13; r ^= r >> 17; r ^= r << 5; if (P[i] > -1) P[i] += amp * ((float)(r >> 8) / 16777216.0f); }
}

// Los `limit` mejores de cada lista (filas por tema), según el lugar de cada título en `rank`. cuantos[t] = cuántos salieron
void tops(int lists, const u32 *off, const u16 *flat, const u16 *place, const u16 *order, int limit, u16 *out, u16 *cuantos) {
  for (int t = 0; t < lists; t++) {
    u16 *o = out + t * limit; int k = 0;
    for (u32 j = off[t]; j < off[t + 1]; j++) {
      u16 q = place[flat[j]];
      if (q == 65535 || (k == limit && q >= o[k - 1])) continue;
      int a = k < limit ? k++ : k - 1;
      for (; a > 0 && o[a - 1] > q; a--) o[a] = o[a - 1];
      o[a] = q;
    }
    for (int a = 0; a < k; a++) o[a] = order[o[a]];
    cuantos[t] = (u16)k;
  }
}

// Los que mejor calzan con lo escrito (semantico.js): m = cos/400 + 0,3·palabras; s = tope(m) + lo conocido. De mayor a menor
int semtop(int n, const float *cos, const float *bm, const u8 *votes, const u8 *flags, const u8 *kinds, int kind, float cap,
           float known, int limit, u16 *idx, float *S, float *M) {
  int k = 0;
  for (int i = 0; i < n; i++) {
    if (!(flags[i] & 1) || (kind < 2 && kinds[i] != kind)) continue;
    float m = cos[i] / 400.0f + 0.3f * bm[i], s = (m > cap ? cap : m) + known * votes[i] / 255.0f;
    if (k == limit && s <= S[k - 1]) continue;
    int j = k < limit ? k++ : k - 1;
    for (; j > 0 && S[j - 1] < s; j--) { S[j] = S[j - 1]; M[j] = M[j - 1]; idx[j] = idx[j - 1]; }
    S[j] = s; M[j] = m; idx[j] = (u16)i;
  }
  return k;
}
