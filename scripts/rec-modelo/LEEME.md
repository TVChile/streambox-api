# Modelo de gustos y de significado (30-12)

Lo que `scripts/rec-index.mjs` usa cada día está en `scripts/rec-datos/` y se hizo UNA vez desde una sesión con estos
scripts (Python: numpy, scipy, pyarrow, onnxruntime, tokenizers 0.21). No hace falta repetirlo: un título nuevo se ubica
solo con la tabla de palabras. Conviene rehacerlo cada varios meses (o si el catálogo cambia mucho).

| Archivo | Qué es |
|---|---|
| `taste.bin`, `taste_len.bin` | Vector de gusto (96 números) de lo que tiene notas de personas de verdad (películas y series) y su largo (negativo = viene de Amazon) |
| `guess.bin` | Vector de gusto de lo demás, ubicado por de qué trata |
| `sem.bin` | Vector de significado (128 números) de cada título |
| `words.bin` | Lo mismo para cada palabra (para lo que se escribe en la búsqueda y los títulos nuevos) |
| `map.bin` | Cómo pasar de significado a gusto (títulos nuevos) |
| `proj.bin` | Cómo pasar lo que lee el modelo grande (1.024 números) a los 128, y el centro de lo que se escribe |
| `etiquetas.json.gz` | Las etiquetas que la gente les puso a 8.800 películas en MovieLens, en español: temas y palabras para buscar |
| `cinemeta.json.gz` | Sinopsis (en español), géneros, duración y reparto de Cinemeta para los que aún no tienen ficha en la API |
| `frases.txt` | Cómo describiría la gente los títulos más conocidos, escrito a mano: «id de IMDb[s] frase / frase» (s = serie). Se puede editar directo |
| `fama.bin` | Por título, de 0 a 255: qué tan conocido es en Chile y para el público de hoy |
| `juntos.bin` | Por título, los 24 que más ven las mismas personas (Trakt) |
| `wiki.json.gz` | Qué página de Wikipedia es de qué título (lo usa `scripts/chile.mjs`) |

**Series (31-12, carpeta `series/`)**: `taste.bin`, `guess.bin` y `map.bin` salen ahora de ahí (después de `modelo.py`): `trakt.py`
(lo visto en Trakt) → `prep.py` (qué le gustó a cada persona y 979 personas apartadas para medir) → `m1.py` (quién ve qué junto) →
`mk.sh h` (con las personas apartadas, para medir con `ev.mjs`) o `mk.sh f` (con todas). `mk.sh` corre `base.py` (bloques de MovieLens
y Amazon), `gusto2.py` (todo en un solo espacio; los pesos se eligieron con `j2.py`) y `fama.py`. Lo de Chile: `wk.py` (visitas de
Wikipedia por país, 1 de cada 5 días desde 2023), `qid.mjs` (página → IMDb), `nfres.mjs` y `chile.py` (Top 10 de Netflix desde 2021).

Pasos: `ml1.py` y `ease.py` (matriz de MovieLens) → `gustos.py` (parecidos de MovieLens) → `amazon/`
(`meta.py`, `map.py`, `ui.py`, `GA=2.3 joint.py final`: películas y series en un solo espacio, ~3 min) → `docs.mjs` (texto de cada título) →
`encdocs.py`, `textos.py` y `enctxt.py` (bge-m3 en el procesador, ~2,5 h) → `etiquetas.py` y `traducir.mjs` (etiquetas y
sinopsis al español) → `modelo.py <salida>`. Para sumar solo los títulos nuevos: `docs2.mjs` → `encdocs2.py` → `modelo.py`. `evaluar.mjs` mide el
puntaje completo (`worker/src/gustos.js`) con personas que el modelo no vio.

`nucleo.c` es aparte: el cálculo rápido que usan la API (`worker/src/kernel.js`) y `rec-index.mjs`. Se compila a
`worker/src/nucleo.wasm` con el comando de su cabecera (`pip install ziglang`).

## Datos

- **MovieLens 32M** (GroupLens, Universidad de Minnesota): 32 millones de notas de 200.948 personas. F. Maxwell Harper y
  Joseph A. Konstan, «The MovieLens Datasets: History and Context», ACM TiiS 5(4), 2015, https://doi.org/10.1145/2827872.
  Uso no comercial; aquí no van las notas ni las personas, solo números sacados de ellas. No hay respaldo de GroupLens.
- **Amazon Reviews 2023** (McAuley Lab, UCSD; Hou y otros, «Bridging Language and Items for Retrieval and Recommendation»,
  2024), categoría Movies and TV: quién valoró bien qué. Aquí no van las valoraciones ni las personas, solo números sacados.
- **Trakt** (`jahb57/trakt_users_12k` en Hugging Face, perfiles públicos; no declara licencia): qué vieron 12.382 personas. Los
  nombres de usuario no se leen; aquí no va lo de nadie, solo números sacados del conjunto.
- **Wikimedia**, visitas diarias por país con privacidad diferencial (`country_project_page`), y Top 10 de Netflix por país (público).
- Notas y votos de IMDb (`title.ratings.tsv.gz`, uso personal y no comercial), bajados al armar el índice.
- Modelo de texto `BAAI/bge-m3` (licencia MIT). Palabras frecuentes en español: hermitdave/FrequencyWords (MIT / CC BY-SA).
- Traducción: `Helsinki-NLP/opus-mt-en-es` (Apache 2.0), con los pesos de `Xenova/opus-mt-en-es`.
- `queries.json`: 50 descripciones escritas a mano para medir la búsqueda por de qué trata.
