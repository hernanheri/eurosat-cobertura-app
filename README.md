# App móvil · Cobertura IA (Android)

Proyecto integrador · Tema 5 · TecNM. Clasifica imágenes satelitales en 10 coberturas del suelo con el
**modelo RGB** exportado por el notebook. La red corre **en el teléfono** (TensorFlow Lite / LiteRT); solo el
mapa satelital necesita internet.

> El modelo multiespectral (B4–B8 + NDVI) **no** va en el teléfono: las imágenes del mapa solo traen RGB.
> Ese modelo se evalúa en Colab y en la app web: <https://github.com/hernanheri/eurosat-cobertura-web>

**Descargar el APK:** <https://github.com/hernanheri/eurosat-cobertura-app/releases/latest>

App web: <https://eurosat-cobertura-web.onrender.com>

## Qué hace

- **Mapa satelital:** el usuario busca su terreno (arrastrando, con **Mi ubicación** por GPS o escribiendo
  coordenadas) sobre el mosaico **Sentinel-2 cloudless 2025** de EOX, el mismo satélite y resolución (10 m)
  que EuroSAT. El recuadro central mide **640 m × 640 m**, igual que una imagen de EuroSAT, y siempre se
  recorta del nivel de zoom 14, así que la escala es la del entrenamiento aunque el mapa esté más cerca.
  - **Clasificar terreno:** clasifica ese recuadro.
  - **Cobertura alrededor:** clasifica 5 × 5 recuadros (≈ 3.2 km) y los pinta con el color de su clase.
- Elegir de la **galería** o **compartir** una imagen desde otra app.
- **10 ejemplos de EuroSAT** incluidos para probar sin buscar imágenes.
- Muestra la imagen, lo que ve la red (64 × 64), la clase, la confianza con la marca del **umbral**
  ("No concluyente" si queda por debajo) y la probabilidad de las 10 clases.
- **Parcela e historial:** cada diagnóstico se guarda en el teléfono con fecha, parcela, clase, confianza,
  modelo, tiempo y coordenadas (si vino del mapa). Funciona **sin internet**: los pendientes se mandan solos a
  `POST /resultados` de la app web cuando vuelve la red (o con **Enviar ahora**), sin duplicar.
- **Ajustes:** servidor de la app web, **Medir tiempos con el servidor** (separa red y servidor),
  **Rendimiento en este teléfono** (carga, 1.ª inferencia y siguientes), cambiar el umbral y usar el modelo **cuantizado**. El botón **Comparar** corre los dos modelos
  20 veces y muestra tamaño, clase y tiempo promedio en ese teléfono.

## Compilar

Requisitos: Android SDK (platform android-33,
build-tools 34) y JDK 17 (`~/.jdks`).

```bash
cd PI_EuroSAT_App
sh build.sh            # → build/CoberturaIA.apk
sh build.sh install    # además lo instala en el teléfono conectado por USB o en el emulador
```

No usa Gradle: `build.sh` compila con aapt2, javac, d8 y apksigner, y descarga LiteRT 1.4.2
(TensorFlow Lite de Google) si no está en `libs/`.

## Poner tu modelo de Colab

Copia de la carpeta `modelos/` que genera el notebook a la carpeta `modelos/` de este proyecto:

```
modelos/config.json   modelos/modelo.tflite   modelos/modelo_q.tflite
```

y vuelve a correr `sh build.sh`. El umbral, los nombres de las clases y el modelo principal se leen de
`config.json`, así que no hay que cambiar código.

> Los modelos que vienen ahora en `modelos/` son **de prueba**: se entrenaron fuera de Colab para comprobar
> que la app funciona. Reemplázalos con los tuyos antes de entregar.

## Estructura

```
AndroidManifest.xml
build.sh                     compila e instala
src/mx/tecnm/eurosat/
  Clasificador.java          lee config.json, carga el .tflite y clasifica (mismo preprocesamiento que el notebook)
  MainActivity.java          pantalla principal: mapa, galería, ejemplos, resultado, ajustes
  MapaActivity.java          mapa de teselas Sentinel-2, GPS, recorte de 640 m y cobertura alrededor
assets/ejemplos/             una imagen de EuroSAT por clase
modelos/                     config.json + modelo.tflite + modelo_q.tflite (se copian al APK)
libs/                        LiteRT (se descarga solo)
res/                         ícono, tema y nombre
```

## Preprocesamiento (igual que en el entrenamiento)

Recorte cuadrado central → 64 × 64 bilineal → píxeles R, G, B de 0 a 255 en float. La división entre 255
la hace la capa `Rescaling` que va dentro del modelo.

## Limitaciones

- Se entrenó con imágenes de Europa; los cultivos de la Huasteca (maíz, caña) pueden verse distintos.
- El recuadro de 640 m da la cobertura que **domina** en esa área: una parcela chica sale mezclada con lo
  que la rodea.
- Las imágenes del mapa son de un mosaico sin nubes (RGB ya procesado), no las bandas crudas del satélite.

## Créditos de la imagen satelital

Sentinel-2 cloudless 2025 by EOX IT Services GmbH (<https://s2maps.eu>), licencia CC BY-NC-SA 4.0
(contiene datos Copernicus Sentinel modificados). Uso escolar, no comercial.

## Requisito de Kotlin

Los lineamientos piden Kotlin; esta app está en **Java** porque se compila sin Gradle (`build.sh`). La lógica
es la misma y LiteRT tiene la misma API en los dos lenguajes. Si se exige Kotlin, se puede convertir con
Android Studio (Code → Convert Java File to Kotlin File).

## Declaración de uso de IA

| Herramienta | Modelo | Dónde se usó | Para qué | % aprox. |
|---|---|---|---|---|
| Claude Code (Anthropic) | Claude Opus | `src/`, `AndroidManifest.xml`, `build.sh`, `res/` | generar y depurar la app, mapa satelital, historial y sincronización | _por definir_ |

Evidencia: historial de commits de este repositorio. El equipo probó la app en un Galaxy S8 y revisó el código.
