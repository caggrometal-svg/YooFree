# Diagnóstico inicial — YooFree IA

**Fecha:** 2026-12-23  
**Rama inspeccionada:** `feature/ai-camera-detection`  
**HEAD inspeccionado:** `af8ced5e4d542c2bebd67e60eaf19d78d67d5a03`  
**Alcance:** diagnóstico estático de repositorio mediante GitHub API. No se modificó `main`.

## 1. Acceso y estado del repositorio

- Repositorio: `caggrometal-svg/YooFree` (público).
- Permisos del conector: lectura y escritura.
- Rama `feature/ai-camera-detection`: existe y apunta al HEAD indicado.
- Rama por defecto: `main`.
- Estado CI del HEAD consultado: no se devolvieron status checks ni ejecuciones de workflow asociadas al evento `push`. Esto **no demuestra** que el proyecto compile o falle; significa que no hay evidencia CI visible para este commit en esa consulta.
- No se ejecutó Gradle en un entorno Android/Java durante esta fase. Compilación: **NO VALIDADA**.

## 2. Estructura Android relevante

- Módulo Android: `app`.
- Paquete/namespace: `br.yoofree.app`.
- Android Gradle Plugin: `8.5.2`.
- Kotlin: `2.0.20`.
- Gradle Wrapper: `8.9`.
- JDK configurado en workflow: Java 17.
- `compileSdk=34`, `targetSdk=34`, `minSdk=24`.
- `versionCode=25`, `versionName=1.0.20`.
- Jetpack Compose habilitado.
- Dependencia TFLite Task Vision: `org.tensorflow:tensorflow-lite-task-vision:0.4.4`.

### Modelo TFLite

No aparece ningún archivo `.tflite` dentro del árbol Git de la rama. En su lugar, `app/build.gradle.kts` declara una tarea `downloadPersonModel` que descarga EfficientDet-Lite0 desde TensorFlow Storage durante `preBuild` y exige un tamaño mayor de 1 MB.

Consecuencia: el modelo no está versionado en el repositorio; el build depende de acceso de red al host externo y de que la descarga sea válida. El árbol remoto por sí solo no permite verificar el contenido binario ni su integridad mediante SHA-256.

## 3. Permisos y configuración Android

El `AndroidManifest.xml` declara:

- `INTERNET`
- `ACCESS_NETWORK_STATE`
- `ACCESS_WIFI_STATE`
- `POST_NOTIFICATIONS`

No declara actualmente permisos/servicios para un servicio foreground de cámara/vigilancia, ni `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_CAMERA`. La aplicación tampoco declara un servicio Android en el manifiesto.

La captura de vídeo se realiza a través de la conexión de red/RTSP, no de la cámara física del teléfono; por tanto, no se debe añadir `CAMERA` sin una necesidad real. La gestión de notificaciones Android 13+ debe revisarse en ejecución: declarar `POST_NOTIFICATIONS` no equivale a haber obtenido el permiso en tiempo de ejecución.

## 4. Componentes IA encontrados

| Archivo | Hallazgo estático | Estado |
|---|---|---|
| `ai/PersonFrameDetector.kt` | EfficientDet-Lite0, score 0.45, máximo 5 resultados, tracking por centroide y expiración 5 s. Devuelve ID y centro normalizado; no expone score ni bounding box. | Código presente; precisión real NO VALIDADA |
| `ai/SuspiciousBehaviorMonitor.kt` | LONG_STAY 30 s; REPEATED_APPROACH 3 entradas/120 s; cooldown 60 s; zona normalizada. | Hay tests unitarios; cámara/personas reales NO VALIDADAS |
| `ai/AiEventStore.kt` | JPEG y CSV bajo `Android/data/br.yoofree.app/files/YooFree/AI-events/`. | Escritura real y zona horaria NO VALIDADAS |
| `ai/AiNotifier.kt` | Notificaciones Android. | Ejecución en Android NO VALIDADA |
| `CameraViewModel.kt` | Obtiene bitmap de 640×360 y ejecuta inferencia en executor separado; una inferencia pendiente como máximo. | Rendimiento/batería NO VALIDADOS |

### Hallazgos importantes para R2/R4

1. El detector descarta score y bounding box al construir `PersonBox`. El modo dry-run solicitado requiere ampliar la salida sin romper consumidores existentes.
2. No hay log de inferencia por frame con `frame_id`, score, bbox y duración.
3. `AiEventStore` usa `SimpleDateFormat` con zona horaria por defecto del dispositivo; no fija `America/Santiago`. El CSV guarda epoch millis, pero el nombre/visualización no garantiza GMT-03:00.
4. Las pruebas actuales de `SuspiciousBehaviorMonitor` cubren permanencia, reentradas y pérdida breve del tracker, pero no validan personas/cámara reales ni persistencia JPEG/CSV.

## 5. Voz Yoosee — R1

Archivos presentes:

- `ai/YooseeVoiceAnnouncer.kt`
- `rtsp/YooseeTalkback.kt`

Hallazgos:

1. El transporte actual abre TCP al puerto recibido por constructor (por defecto 554, no 5000) y envía `USER_CMD_SET ... AudioCtlCmd:OPEN` apuntando a `onvif0`.
2. La respuesta se considera aceptada si contiene `CSeq: 8`; no se valida explícitamente la línea de estado RTSP ni un código de aceptación del firmware.
3. El cierre envía `AudioCtlCmd:CLOSE` sobre `onvif1`, distinto del path de apertura.
4. El emisor anuncia PCM a 8 kHz por defecto y empaqueta tramas de 320 bytes + prefijo de 12 bytes. Aunque el constructor acepta 16 kHz, el tamaño fijo de trama no cambia.
5. El TTS se convierte actualmente a 8 kHz mono; no existe feature flag configurable 8/16 kHz.
6. La documentación del código menciona el proyecto público `realldz/yoosee-intercom`, pero el repositorio no incluye una referencia verificable (URL, commit o versión) que permita auditar qué revisión del protocolo se tomó.

**Conclusión R1:** voz experimental. No existe evidencia de aceptación ni reproducción en el dispositivo objetivo caaa / firmware 40.1.27. No se debe activar ni declarar funcional antes del probe en LAN.

## 6. Red, reconexión y descubrimiento

### Reconexión

`RtspClient.kt` declara cinco intentos, espera lineal de 2 segundos y máximo 10 segundos, no el backoff solicitado de 1, 2, 4, 8 y 30 segundos. El código documenta RTSP TCP; no se encontró evidencia en la inspección parcial de fallback UDP→TCP.

### Escaneo LAN

`LanScanner.kt`:

- Obtiene direcciones IPv4 de interfaces locales y genera rangos /24.
- Prueba TCP/554 y envía RTSP OPTIONS.
- No consulta ni identifica MAC mediante ARP/Neighbor Discovery.
- No asigna el nombre visible `caaa` ni compara la MAC objetivo.
- La cobertura /24 es una suposición; no maneja correctamente todas las máscaras/subredes posibles.

La detección del dispositivo por IP/MAC/nombre queda **NO VALIDADA**.

## 7. Build, firma y empaquetado

- El workflow `.github/workflows/build.yml` configura JDK 17, SDK Android 34 y ejecuta `testDebugUnitTest` + `assembleDebug`.
- `assembleRelease` solo se ejecuta si existe el secreto de keystore; de lo contrario, el workflow produce únicamente el APK debug.
- La firma depende de secretos GitHub o valores locales en `local.properties`. No se observó una contraseña de firma escrita directamente en el archivo Gradle inspeccionado.
- El workflow sube APKs como artefacto de Actions. No se encontró en la configuración inspeccionada un paso que calcule SHA-256 y tamaño y los registre en `docs/`.
- No hay evidencia de un APK generado por esta revisión de HEAD.

**Resultado:** APK debug/release, firma, tamaño y SHA-256 **NO VALIDADOS**.

## 8. Riesgos y orden propuesto para FASE 1

La FASE 1 debe comenzar por obtener un build reproducible y registrar errores reales, sin cambiar protocolos ni umbrales de IA:

1. Confirmar el entorno de build (JDK 17, Android SDK 34, Gradle 8.9) y ejecutar `./gradlew testDebugUnitTest assembleDebug --no-daemon --stacktrace`.
2. Si falla, corregir únicamente el primer error raíz reproducible y repetir tests/build.
3. Ejecutar `./gradlew assembleRelease --no-daemon --stacktrace` solo con firma configurada. Sin keystore, distinguir release no firmado de APK instalable firmado; no publicar secretos.
4. Verificar que la tarea de descarga de EfficientDet completa y que el modelo empaquetado existe dentro del APK.
5. Calcular SHA-256 y tamaño de los APK resultantes; adjuntarlos/documentarlos únicamente después de generar los binarios reales.
6. Revisar tests existentes y añadir pruebas de regresión solo cuando los errores reales lo justifiquen.

No se identifica un error de compilación confirmado en el análisis estático. Por tanto, no se debe presentar una lista de errores de compilación inventados.

## 9. Matriz de validación al cierre de FASE 0

| Área | Estado | Evidencia disponible |
|---|---|---|
| Acceso repo/rama | VALIDADO | API GitHub; rama y HEAD confirmados |
| Estructura y dependencias | VALIDADO estáticamente | Árbol Git y Gradle |
| Manifiesto/permisos | VALIDADO estáticamente | AndroidManifest.xml |
| Modelo EfficientDet dentro del repo | PARCIAL | No está versionado; tarea Gradle lo descarga |
| Compilación Android | NO VALIDADO | No se ejecutó Gradle |
| APK + SHA-256 | NO VALIDADO | No hay binario de esta revisión |
| Protocolo de voz en firmware 40.1.27 | NO VALIDADO | Sin log de cámara |
| Detección y reglas con personas reales | NO VALIDADO | Sin grabaciones/logs de prueba |
| JPEG/CSV y America/Santiago | PARCIAL | Código presente; zona horaria no fijada |
| MAC/nombre caaa en escaneo | NO VALIDADO | Scanner actual solo identifica IP/RTSP |
| Reconexión 1-2-4-8-30 s y UDP/TCP | PARCIAL | Cliente actual declara 2-10 s lineal; UDP no confirmado |

## 10. Próximo paso

FASE 0 queda documentada. El siguiente paso propuesto es FASE 1: build/test con el entorno Android descrito y corrección de errores únicamente cuando exista salida Gradle verificable.

**FASE 2 (probe de audio) no se inicia en este documento ni se ejecuta sin confirmación explícita del usuario.**
