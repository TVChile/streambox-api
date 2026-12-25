// Lista de la guía (EPG) para la app, armada AL MOMENTO (Pages Function; pedido del usuario, 07-11).
//
// La app baja /epg/index.json al abrir En vivo y luego un archivo por canal de esa lista. Antes era un
// archivo fijo que se armaba 2 veces al día: un canal recién conectado en /tv (tvg-id) no tenía guía hasta
// el próximo refresco. Ahora se toma el catálogo completo (/epg/all.json, archivo estático) y se dejan
// los canales de siempre (inApp) más los que empareja algún canal de /tv en este momento (GET /v1/live),
// con el mismo emparejamiento que la app (tv/Epg.kt): tvg-id igual sin mayúsculas, o un trozo de la
// dirección. Si algo falla, se entrega el index.json fijo (nunca queda sin guía).
//
// Consumo (REGLA 1): 1 invocación de Pages Functions por apertura de En vivo (cuenta en las 100.000/día de
// Workers) y como mucho 1 petición a la API por minuto y por instancia (la respuesta vive 60 s en memoria;
// /v1/live además vive 60 s en la memoria del Worker). 0 escrituras.

let memo = { at: 0, body: null };

export async function onRequestGet({ request, env }) {
  if (memo.body && Date.now() - memo.at < 60_000) return reply(memo.body);
  try {
    const asset = (p) => env.ASSETS.fetch(new URL(p, request.url));
    const [allRes, cfgRes] = await Promise.all([asset('/epg/all.json'), asset('/config.js')]);
    if (!allRes.ok || !cfgRes.ok) throw new Error('sin all.json o config.js');
    const all = await allRes.json();
    const cfg = await cfgRes.text();
    const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
    if (!base) throw new Error('sin API_BASE');
    const api = (p) => fetch(`${base.replace(/\/$/, '')}${p}${key ? `?key=${encodeURIComponent(key)}` : ''}`);
    // Programación propia (09-12, editada en /epg) y canales simulados editados/creados en /tv: van PRIMERO
    const [liveRes, manRes, simRes] = await Promise.all([
      api('/v1/live'),
      api('/v1/epgman').catch(() => null),
      api('/v1/sim').catch(() => null),
    ]);
    if (!liveRes.ok) throw new Error(`/v1/live ${liveRes.status}`);
    const live = (await liveRes.json()).channels || [];
    const manual = manRes && manRes.ok ? ((await manRes.json()).channels || []) : [];
    const sims = simRes && simRes.ok ? ((await simRes.json()).channels || []) : [];
    const chans = all.channels || [];
    const used = new Set();
    // El canal y sus enlaces de respaldo (cada respaldo puede tener su propia guía: tvgId del respaldo, 09-11)
    for (const l of live.flatMap((x) => [x, ...(x.backups || []).map((b) => ({ tvgId: b.tvgId || x.tvgId, url: b.url }))])) {
      const tvg = String(l.tvgId || '').toLowerCase();
      const g = chans.find((c) => (tvg && (c.tvgId || []).some((t) => String(t).toLowerCase() === tvg)) || (c.urlHas || []).some((u) => String(l.url || '').includes(u)));
      if (g) used.add(g.id);
    }
    const own = manual.map((m) => {
      const l = live.find((x) => x.id === m.liveId);
      const tvg = [m.id, ...(l && l.tvgId ? [String(l.tvgId).toLowerCase()] : [])];
      return { id: m.id, name: m.name, source: 'manual', sources: ['manual'], tz: 'America/Santiago', url: `m/${m.id}.json`, tvgId: [...new Set(tvg)], urlHas: l && l.url ? [l.url] : [] };
    });
    const simOwn = sims.map((s) => ({
      id: `sim-${s.id}`,
      name: s.name,
      source: 'sim',
      sources: ['sim'],
      tz: 'America/Santiago',
      url: `s/${s.id}.json`,
      tvgId: [`sim-${s.id}`],
      urlHas: [`sim:${s.id}`],
    }));
    const ownIds = new Set([...own, ...simOwn].map((c) => c.id));
    const channels = [...own, ...simOwn, ...chans.filter((c) => !ownIds.has(c.id) && (c.inApp || used.has(c.id))).map(({ inApp, ...c }) => c)];
    memo = { at: Date.now(), body: JSON.stringify({ updated: all.updated, sources: all.sources, live: true, channels }) };
    return reply(memo.body);
  } catch {
    // El archivo fijo de siempre (armado en el último refresco de la guía)
    const res = await env.ASSETS.fetch(request);
    return new Response(res.body, { status: res.status, headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'public, max-age=60', 'Access-Control-Allow-Origin': '*' } });
  }
}

function reply(body) {
  return new Response(body, { headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'public, max-age=60', 'Access-Control-Allow-Origin': '*' } });
}
