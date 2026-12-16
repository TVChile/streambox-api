// /lgprueba/lgprueba.apk (16-12, la app de LG corriendo en Android: 32 MB con Node), igual que /subir/subir.apk.
// (scripts/deploy-web.mjs) la APK grande se parte en trozos estáticos (/lgprueba/lgprueba.apk.0, .1…) con su lista
// (/lgprueba/parts.json) y aquí se entregan pegados, como un solo archivo. Si no está partida, se entrega la estática.
// No reanuda a mitad (Range): responde entera con 200 y el actualizador de la app empieza de nuevo (ya lo hace así).
// Consumo: 1 invocación de la función por descarga; los trozos se pasan tal cual (casi sin procesador).
export async function onRequest({ request, env }) {
  const base = new URL(request.url);
  const meta = await env.ASSETS.fetch(new URL('/lgprueba/parts.json', base)).then((r) => (r.ok ? r.json() : null)).catch(() => null);
  if (!meta?.sizes?.length) return env.ASSETS.fetch(request);
  const total = meta.sizes.reduce((a, b) => a + b, 0);
  const headers = {
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Disposition': 'attachment; filename="lgprueba.apk"',
    'Cache-Control': 'no-cache',
    'Content-Length': String(total),
  };
  if (request.method === 'HEAD') return new Response(null, { headers });
  const { readable, writable } = new FixedLengthStream(total);
  (async () => {
    for (let i = 0; i < meta.sizes.length; i++) {
      const r = await env.ASSETS.fetch(new URL(`/lgprueba/lgprueba.apk.${i}`, base));
      if (!r.ok || !r.body) throw new Error(`falta el trozo ${i}`);
      await r.body.pipeTo(writable, { preventClose: true });
    }
    await writable.close();
  })().catch((e) => writable.abort(e).catch(() => {}));
  return new Response(readable, { headers });
}
