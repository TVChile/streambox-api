# Celular «como Netflix» (15-12): maquetas aprobadas por el usuario

El usuario pidió «transformar la app de celular por completo y que parezca más Netflix». Se le mostraron maquetas y eligió:

| Pantalla | Maqueta | Estado |
|---|---|---|
| Inicio | `1-inicio-elegido.jpg` (opción «B»: carátula a pantalla completa) | **Hecho**, APK 1.9.459 |
| Ficha | `2-ficha-elegida.jpg` (opción «B»: imagen grande con logo al centro, pestañas) | **Hecho**, APK 1.9.459 |
| «Continuar viendo» | `3-continuar-viendo-elegido.jpg` (opción «1»: imagen del capítulo, nombre debajo) | **Hecho**, APK 1.9.459 |
| Búsqueda | `4-busqueda-pendiente.jpg` | **Hecho**, APK 1.9.459 |
| Mi perfil | `5-mi-perfil-pendiente.jpg` | **Hecho**, APK 1.9.459 |

`maqueta-busqueda-y-perfil.html` es el HTML de la primera maqueta (las imágenes de `img/` no se guardaron; las medidas y colores
están en su CSS). `6-inicio-filas-referencia.jpg` muestra cómo se ven las filas al bajar.

Ajustes que el usuario pidió sobre las maquetas (ya aplicados en lo hecho): más espacio entre la portada y «Continuar viendo»; en
la ficha, el ícono de tráiler igual al de la TV (`ic_trailer`). Se mantiene el **azul** de la app (no el rojo de Netflix) y la
letra grande (la usa gente mayor: nada bajo 13 sp, grises no más oscuros que `#A8A8AE`).

## Cómo se pidió (ya hecho en la APK 1.9.459; queda como referencia)

1. **Búsqueda** (`phone/PhoneSearchActivity.kt`, `res/layout/activity_phone_search.xml`), como `4-busqueda-pendiente.jpg`:
   - Buscador arriba: rectángulo gris `#2A2A2E` (radio 6 dp, alto 46–48 dp) con lupa a la izquierda, «Buscar series, películas…»
     y micrófono a la derecha (la voz ya existe: `VoiceSearch.kt`). La pantalla puede ir detrás de la hora como el inicio
     (ver `MainActivity.topBar()`), o no: lo importante es el estilo.
   - Sin escribir: «Búsquedas recientes» (las píldoras con ícono de historial ya existen) y debajo **«Series y películas
     recomendadas»**: lista vertical, cada fila con la imagen ANCHA del título a la izquierda (~150x78 dp, el fondo de Cinemeta
     `CatalogUi.backdropOf(id)`), el nombre (15–16 sp, negrita) y un círculo con ▶ a la derecha (toca = reproducir con
     `PlayLauncher.playBest` tras pedir la ficha, como `MainActivity.playHero`; tocar el resto = abrir la ficha). Las
     recomendadas salen de lo que ya se muestra hoy en «Sugerencias para ti» / el inicio guardado (0 peticiones).
     Las categorías (píldoras) pueden quedar debajo o quitarse: preguntarle al usuario si no se sabe.
   - Escribiendo: los resultados en cuadrícula de 3 carátulas (ya existe) — mismo tamaño que «Similares» de la ficha.
   - No cambiar la lógica de búsqueda (`LiveSearch`, todo junto una sola vez).
2. **Mi perfil** (`phone/PhoneSettingsActivity.kt`), como `5-mi-perfil-pendiente.jpg`:
   - Arriba al centro la imagen del perfil **cuadrada con esquinas redondeadas** (76 dp; hoy es un círculo de 92 dp), el nombre
     con «▾» (tocar = «¿Quién está viendo?», `FamilyActivity.MODE_WHO`) y debajo «Familia X · Cambiar de perfil».
   - Fila **«Mi lista»** con «Ver todo ›» (carátulas de `MyList.load`, mismo `CardsAdapter`).
   - Después los ajustes como filas con un **círculo oscuro `#1F1F23` con ícono** a la izquierda, el nombre (16 sp, negrita),
     el valor debajo (13 sp, `#A8A8AE`) y «›» a la derecha: Familia y perfiles, Dispositivo, Tamaño de letra, Imagen y
     reproductor, Buscar actualizaciones… (las mismas opciones que hoy; solo cambia cómo se ven). Sin familia: «Crear o
     unirse a una familia».
   - En la barra de abajo, la imagen del perfil también cuadrada redondeada (hoy círculo: `PhoneNav.paintProfile`,
     `TvSidebar.showProfile` usa `circleCrop` — hacer una variante redondeada solo para el celular).
3. **Mostrar capturas antes de publicar** (el usuario lo pide siempre): `CapturasTest` (`celBusqueda`, `celMiPerfil`,
   `celMiPerfilSinFamilia`, `celInicio`, `celFicha*`), `cd android && ./gradlew :app:testReleaseUnitTest --tests '*CapturasTest.cel*' -Pcapturas=<carpeta>`.
4. Cuando apruebe: subir `versionCode`/`versionName` en `android/app/build.gradle.kts` (la última publicada es **1.9.458 / 498**:
   la siguiente es **1.9.459 / 499**), `npm run build:apk`, commit y push a `main`, revisar que «Publicar» termine bien y que
   `https://tvchile.pages.dev/apk/version.json` diga la versión nueva. LG: no corresponde (es la interfaz del celular).

## Qué ya está hecho (para no rehacerlo)

- Búsqueda: `res/layout/activity_phone_search.xml` (`pm_phone_search_field`), `phone/PhoneSearchActivity.kt` (`suggest`, `flow`,
  `playCard`), `phone/SearchSuggest.kt` (`SuggestAdapter`: recientes, recomendadas con imagen ancha y ▶, categorías al final;
  `FlowLayout`). Las categorías quedaron al final (el usuario aprobó las capturas así).
- Mi perfil: `phone/PhoneSettingsActivity.kt` (`header`, `myList`, `rows`, `rowView`; íconos `ic_prof_*`; la versión al final,
  7 toques = modo prueba) y `phone/PhoneMyListActivity.kt` («Ver todo» de Mi lista). Barra de abajo: imagen del perfil cuadrada
  (`TvSidebar.showProfile(…, square = true)`, `PhoneNav.paintProfile`); casa estilo Netflix y persona **rellenas solo en la
  sección abierta**, de línea si no (`ic_nav_home`/`ic_nav_home_on`, `ic_nav_profile`/`ic_nav_profile_on`).

- Inicio: `res/layout/item_hero.xml`, `item_hero_page.xml`, `activity_main.xml` (`homeTop`: «Para ti» + lupa),
  `phone/Adapters.kt` (`HomeAdapter.HeroVH`, `heroH`, `heroTags`, `HeroPagesAdapter`, `brokenHeroes`), `MainActivity.topBar()`.
- «Continuar viendo»: `res/layout/item_cw_phone.xml` (solo celular; la TV sigue con `item_cw.xml`).
- Ficha: `res/layout/phone_detail_header.xml`, `activity_phone_detail.xml` (`topFade`), `phone/PhoneDetailActivity.kt`
  (pestañas `Tab`, `buildTabs`, `loadSimilar`, `detailsView`, `seasonBtn`, `action()`), íconos `ic_restart`, degradados
  `pm_phone_detail_fade2`, `pm_home_hero_fade`, `pm_top_shade`, `pm_season_btn`.
- Pruebas que pasaron: `CatalogoTest`, `FugasTest`, `FamilyTest`, `FichaRapidaTest` y las capturas `celInicio`,
  `celInicioFilas`, `celFicha*` (nuevas: `celFichaSerieEpisodios`, `celFichaSimilares`).
