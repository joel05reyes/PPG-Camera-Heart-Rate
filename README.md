# Ritmo cardíaco con la cámara del celular (PPG)

[![Compilación](https://github.com/joel05reyes/PPG-Camera-Heart-Rate/actions/workflows/android.yml/badge.svg)](https://github.com/joel05reyes/PPG-Camera-Heart-Rate/actions/workflows/android.yml) ![Android](https://img.shields.io/badge/Android-12%2B-green) ![Kotlin](https://img.shields.io/badge/Kotlin-1.9-purple) ![License](https://img.shields.io/badge/License-MIT-green)

> *Android app that estimates heart rate from a fingertip video: per-frame RGB averaging, zero-phase Butterworth filtering, peak detection and signal-quality checks, written in Kotlin.*

Aplicación Android que estima el ritmo cardíaco por fotopletismografía (PPG). Se cubre la cámara frontal con la yema del dedo y la app mide los cambios de color que produce cada pulso de sangre.

Desarrollada para la Práctica 8 de **Bioingeniería II** (Ingeniería Electrónica, Universidad Distrital Francisco José de Caldas).

## Cómo funciona

```
Video (7 s) ─▶ promedio R, G, B por fotograma ─▶ descarta los 2 s iniciales ─▶ pasa-altos 0,4 Hz ─▶ pasa-bajos 4 Hz ─▶ picos en R ─▶ validación ─▶ BPM
```

| Etapa | Diseño |
|---|---|
| Captura | CameraX con la cámara frontal, sin flash. Solicita 60 FPS y resolución UHD si el teléfono la admite |
| Extracción | `MediaCodec` decodifica el video y promedia R, G y B en cada fotograma, convirtiendo desde YUV |
| Filtrado | Butterworth de 2.º orden, 0,4–4 Hz, aplicado hacia adelante y hacia atrás para no introducir desfase |
| Picos | Máximos locales del canal R, separados al menos 0,35 s |
| BPM | 60 / mediana de los intervalos entre picos |
| Validación | Mínimo 3 picos, entre 40 y 180 BPM, intervalos regulares y autocorrelación de al menos 0,5 a un latido |

Los filtros IIR y el detector de picos están implementados desde cero en [`PPGProcessor.kt`](app/src/main/java/com/ppg/heartrate/processing/PPGProcessor.kt). Si la señal no pasa la validación, la app pide repetir la medición en lugar de mostrar un resultado.

## Uso

1. Cubre suavemente la cámara frontal con la yema del dedo índice.
2. Comprueba que la vista previa se vea roja y uniforme.
3. Pulsa **Capturar señal PPG** y no muevas el dedo durante 7 segundos.

La app muestra los BPM y las gráficas de las señales crudas, filtradas y con los picos detectados. También permite analizar un video guardado en el teléfono.

## Compilar

Con Android Studio, abre la carpeta del proyecto y ejecútalo en un teléfono con Android 12 o superior. Desde la terminal, con JDK 21 y el SDK de Android:

```bash
./gradlew testDebugUnitTest assembleDebug
```

GitHub Actions compila la app y ejecuta las pruebas en cada cambio.

## Pruebas

Las [pruebas unitarias](app/src/test/java/com/ppg/heartrate/processing/PPGProcessorTest.kt) usan señales sintéticas. Comprueban que el algoritmo:

- estima entre 60 y 120 BPM con un error máximo de 6 BPM, a 30 y 60 FPS;
- rechaza el ruido, las señales planas y los videos demasiado cortos.

## Limitaciones

- No se ha comparado con un oxímetro ni con un equipo clínico de referencia.
- La ventana útil es de unos 5 s, así que la medición se basa en pocos latidos.
- En simulaciones con ruido, por encima de unos 140 BPM el detector puede omitir latidos y marcar la mitad del ritmo real.
- La luz ambiental, la presión del dedo y el movimiento afectan la señal.
- Es un prototipo académico, no un dispositivo médico. Las categorías que muestra no son un diagnóstico.

## Estructura

```
app/src/main/java/com/ppg/heartrate/
├── ui/           Captura y pantalla de resultados
├── processing/   Extracción de fotogramas, filtros, picos y validación
└── utils/        Gráficas (MPAndroidChart)
```

## Autores

[Joel Eduardo Reyes Barrios](https://github.com/joel05reyes) · [Hosman Javier Nieto Cruz](https://github.com/oHs-coder) · [Estefanía Polo Molano](https://github.com/Esteffannia). Universidad Distrital Francisco José de Caldas, Bogotá.

## Licencia y atribución

[MIT](LICENSE). **Si usas o te basas en este trabajo, menciona a sus autores** ([`CITATION.cff`](CITATION.cff)).
