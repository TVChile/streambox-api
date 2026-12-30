# Modelo de gustos y de significado (30-12)

Lo que `scripts/rec-index.mjs` usa cada día está en `scripts/rec-datos/` y se hizo UNA vez desde una sesión con estos
scripts (Python: numpy, scipy, pyarrow, onnxruntime, tokenizers 0.21). No hace falta repetirlo: un título nuevo se ubica
solo con la tabla de palabras. Conviene rehacerlo cada varios meses (o si el catálogo cambia mucho).

| Archivo | Qué es |
|---|---|
| `taste.bin` | Vector de gusto (96 números) de las películas con notas de personas de verdad |
| `guess.bin` | Vector de gusto de lo demás, ubicado por de qué trata |
| `sem.bin` | Vector de significado (128 números) de cada título |
| `words.bin` | Lo mismo para cada palabra (para lo que se escribe en la búsqueda y los títulos nuevos) |
| `map.bin` | Cómo pasar de significado a gusto (títulos nuevos) |

Pasos: `ml1.py` y `ease.py` (matriz de MovieLens) → `gustos.py` (vectores de gusto) → `docs.mjs` (texto de cada título) →
`encdocs.py`, `textos.py` y `enctxt.py` (bge-m3 en el procesador, ~50 min) → `modelo.py <salida>`. `evaluar.mjs` mide el
puntaje completo (`worker/src/gustos.js`) con personas que el modelo no vio.

## Datos

- **MovieLens 32M** (GroupLens, Universidad de Minnesota): 32 millones de notas de 200.948 personas. F. Maxwell Harper y
  Joseph A. Konstan, «The MovieLens Datasets: History and Context», ACM TiiS 5(4), 2015, https://doi.org/10.1145/2827872.
  Uso no comercial; aquí no van las notas ni las personas, solo números sacados de ellas. No hay respaldo de GroupLens.
- Notas y votos de IMDb (`title.ratings.tsv.gz`, uso personal y no comercial), bajados al armar el índice.
- Modelo de texto `BAAI/bge-m3` (licencia MIT). Palabras frecuentes en español: hermitdave/FrequencyWords (MIT / CC BY-SA).
