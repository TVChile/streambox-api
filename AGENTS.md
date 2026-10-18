# Reglas del proyecto (para humanos e IAs)

Este proyecto corre en planes **gratuitos** (Cloudflare Workers + D1) y usa **cuentas con límite de reproducciones**. Superar un límite significa que el servicio deja de funcionar hasta el día siguiente (o que una cuenta queda bloqueada). Por eso hay una regla por encima de todas:

> **REGLA 1: consumir lo mínimo posible de cada límite.** Todo cambio debe justificar cuántas peticiones, lecturas, escrituras y reproducciones gasta. Si existe una forma de hacer lo mismo gastando menos, se usa esa. Un cambio que aumente el consumo sin necesidad es un error, aunque funcione.

## Límites que hay que proteger

| Servicio | Límite gratuito | Qué lo consume |
|---|---|---|
| Cloudflare Workers | 100.000 peticiones/día | cada petición a la API |
| Workers | 10 ms de CPU por petición | parsear JSON grandes, bucles sobre muchos datos |
| Workers | 50 subpeticiones (`fetch`) por petición | llamadas a fuentes, verificaciones, Cinemeta |
| D1 | 5.000.000 filas leídas/día | cada `SELECT` (las filas *recorridas*, no solo las devueltas) |
| D1 | 100.000 filas escritas/día | cada `INSERT`/`UPDATE`/`DELETE` |
| D1 | 5 GB | tamaño de la base |
| Cron Triggers | cada ejecución es una invocación | frecuencia del cron |
| Cuentas de Nuve+ (y similares) | límite de reproducciones por cuenta | **cada verificación de un enlace cuenta como una reproducción** |
| Cinemeta y otras APIs públicas | sin límite publicado: no abusar | cada ficha no cacheada |

## Reglas concretas

### Caché
1. **Siempre caché primero.** Orden: memoria de la instancia → tabla `kv` de D1 → origen. Nunca ir al origen si hay un dato válido.
2. **Stale-while-revalidate**: si el dato venció, se responde con el viejo y se refresca en segundo plano (`ctx.waitUntil`). El usuario nunca espera por un refresco.
3. Los TTL largos son la norma (catálogos 30 min, fichas 6 h, manifests 6 h). Para acortar un TTL hay que justificarlo.
4. No usar la Cache API de Cloudflare (`caches.default`): en `*.workers.dev` no funciona. Usar `kv` de D1 + memoria.

### D1
5. **Leer solo por clave primaria o índice.** Prohibido `SELECT *` sin `WHERE` sobre tablas grandes y prohibido `LIKE '%…%'`: la búsqueda va por la tabla FTS5.
6. **No escribir si nada cambió.** Usar `INSERT OR IGNORE` y escribir solo cuando el estado cambia (ej. una cuenta entra o sale de límite), nunca contadores por petición.
7. Agrupar escrituras con `db.batch()`.
8. Las tareas de limpieza (`DELETE` de caché vencida) van en el cron, no en peticiones de usuarios.

### Fuentes y cuentas
9. **Cada verificación gasta una reproducción.** Solo se verifica al tocar Reproducir, y solo el enlace que se va a reproducir (las alternativas, solo si ese falla); nunca por adelantado ni al abrir una ficha. Las cuentas se usan de a una (la siguiente cuando la anterior llega al límite). El play resuelve todo en una sola vuelta: el respaldo de una fuente sin límite (`PLAY_LIMITED_ADDONS` dice cuáles tienen límite) se verifica al mismo tiempo, y si la preferida avisa límite, da error o tarda más de `FAILOVER_MS` se entrega ese, sin hacer esperar al usuario probando más. Se reutiliza una verificación reciente (`PLAY_REUSE_SECONDS`) en vez de repetirla.
10. Al reproducir se entrega la **URL final ya verificada**, para que el reproductor no vuelva a pasar por la fuente.
11. Si una cuenta avisa límite, **se pausa hasta que se levante** y no se le pide nada más. Nunca reintentar en bucle contra una fuente limitada.
12. Respetar `RateLimit-Remaining`: frenar antes de llegar a cero (`RATE_LIMIT_RESERVE`).

13b. **El proxy de video (`/v1/media`) es caro**: cada bloque de 2 MB que pide el navegador es una petición al Worker (una película de 1,3 GB ≈ 650 peticiones). Solo se usa si el CDN no permite CORS. Nunca hacer pasar el video por la API si el navegador puede leerlo directo, y no reducir el tamaño de bloque.
13c. El reproductor web (`mkv-player.js`) y sus librerías (libav.js, ffmpeg.wasm) se cargan desde CDNs públicos; no servirlos desde la API. El video va del CDN de la fuente directo al navegador.

### Workers
13. Mantener el trabajo por petición pequeño: nada de recorrer todo el índice en memoria ni parsear JSON enormes en cada petición.
14. Contar las subpeticiones: un endpoint no debe acercarse a 50 `fetch`.
15. El cron solo trabaja cuando hay algo pendiente (índice incompleto o vencido); si no, termina tras una lectura.

### Pruebas y desarrollo
16. **No probar contra las fuentes reales en bucle.** Para probar lógica (rotación, señuelos, límites) usar fuentes simuladas locales. Contra las reales: una prueba puntual, nunca scripts repetitivos, ni benchmarks, ni recargas automáticas.
17. Desarrollar con `npm run dev` (simula Workers y D1 en local, sin gastar los límites de Cloudflare).
18. No añadir sondeos periódicos (*polling*) desde las apps: preferir una petición que espere o reintentos con espera creciente y tope.

### Al proponer un cambio
19. Indicar en la descripción del cambio (commit/PR) cómo afecta al consumo: peticiones, lecturas y escrituras de D1, subpeticiones y reproducciones. Si sube, explicar por qué es inevitable.
