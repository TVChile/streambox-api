-- Tokens admin: la sesión genera uno con /v1/internal/admin-token (requiere API_KEY) y lo usa para
-- herramientas puntuales tipo /v1/internal/drmcheck (verificar manifests DRM desde los nodos de
-- Cloudflare, que sí alcanzan los CDN chilenos). Nada crítico se protege con esto: INTERNAL_KEY
-- sigue siendo la vía principal (verify, crawl, etc.). El token solo habilita herramientas que ya
-- están limitadas a hosts conocidos.
CREATE TABLE IF NOT EXISTS admin_tokens (
  name TEXT PRIMARY KEY,
  token TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
