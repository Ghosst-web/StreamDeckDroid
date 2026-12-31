# GUSSTREAM

Estudio de streaming ligero para Android: escenas, simulcast RTMP/RTMPS/SRT y chat unificado.

**Estado: esqueleto inicial (0.1).** La lógica en Kotlin puro tiene pruebas. El código que depende de Android
todavía no se ha compilado ni probado en un dispositivo. Por defecto el transporte es **simulado**: no emite.

## Arquitectura

```
app ──> feature-studio ──> core-media ──> core-accounts
 │            └──────────> core-chat  ──> core-accounts
 └────> feature-overlays ─> core-media, core-chat

cámara/pantalla ─> SurfaceTexture ─> GlSceneCompositor ─┬─> preview
                                          ▲             └─> Surface de MediaCodec ─> vídeo ─┐
                          ChatOverlayRenderer                                               ├─> MultiTargetManager ─> N x StreamTransport
micro + audio interno ─> AndroidAudioPipeline (mezcla, AAC) ────────────────────────> audio ─┘
```

| Módulo | Contenido |
|---|---|
| `core-accounts` | Destinos, adaptadores Twitch/YouTube/Kick/genérico, repositorio cifrado con Keystore |
| `core-chat` | `ChatMessage`, conectores, filtro, comandos, `ChatAggregatorService` |
| `core-media` | `StreamEngine`, `EncoderPipeline`, `SceneCompositor`, `MultiTargetManager`, política térmica |
| `feature-studio` | `StudioScreen` (Compose) y ViewModel |
| `feature-overlays` | Chat incrustado (`ChatOverlayRenderer`) y burbuja flotante |
| `app` | Hilt, servicio en primer plano, onboarding, elección del backend |

Lo que no está en carpetas `android/` o `ui/` de los módulos core y overlays es Kotlin puro.

**Hilos:** `compositor` (todo GL), `video-encoder` (salida del códec), `audio`, `camera`, una corrutina por destino
y la UI en el hilo principal.

**Memoria:** el vídeo va de GPU a códec por Surface, sin copiar fotogramas a CPU. Cada muestra codificada se copia
una vez y se comparte entre destinos. Las colas son acotadas: un destino lento descarta y reanuda en keyframe.

**Simulcast:** una sola codificación para todos, así que manda el destino más restrictivo. La subida se multiplica
por el número de destinos. Revisa las condiciones de cada plataforma sobre emisión simultánea.

## Compilar

Requisitos: JDK 17, Android SDK 36 y una versión de Android Studio compatible con AGP 8.13.

```bash
./gradlew testDebugUnitTest
./gradlew :app:assembleDebug                                # transporte simulado
./gradlew :app:assembleDebug -Pstreamdeck.rootencoder=true  # RTMP/SRT con RootEncoder
```

Las versiones de `gradle/libs.versions.toml` son un conjunto conservador, no las últimas disponibles.

## Backend RTMP/SRT

La interfaz es `StreamTransport`. `app/src/rootencoder` la implementa con `RtmpClient` y `SrtClient` de
[RootEncoder](https://github.com/pedroSG94/RootEncoder) (Apache-2.0, vía JitPack, sin NDK propio).
**Ese adaptador no se ha compilado contra la librería:** compílalo y prueba contra un servidor local
(por ejemplo MediaMTX u SRS) antes de usar una plataforma real. Alternativas como libsrt o FFmpeg por NDK
encajan como otra implementación de `StreamTransport`; ten en cuenta su licencia y el tamaño del APK.

## Chat

| Plataforma | Estado |
|---|---|
| Twitch | IRC por WebSocket, lectura anónima conectada en la app. Para responder hace falta pasar token OAuth y login a `TwitchChatConnector`; la app aún no tiene ese inicio de sesión. |
| YouTube | `YouTubeChatConnector` listo; falta implementar `YouTubeChatApi` (OAuth, `liveChatMessages`, cuota). La app usa datos demo. |
| Kick (lectura) | La app lee el chat público por el WebSocket de la web de Kick (`KickPublicChatConnector`). No es oficial y puede dejar de funcionar. |
| Kick (envío) | La API oficial entrega mensajes por webhooks: necesitas un backend que implemente `KickRelay`. La app usa datos demo. |

Con los datos demo, "responder" solo hace eco local.

## Limitaciones reales de Android

- **Audio interno:** solo desde Android 10, con consentimiento de captura, para usos como multimedia y juegos, y si la
  app de origen lo permite. Muchas lo bloquean; las llamadas no se capturan.
- **DRM y pantallas seguras:** las ventanas con `FLAG_SECURE` y el vídeo protegido salen en negro. No se puede evitar.
- **Foreground services:** el directo debe iniciarse con la app visible. Android 14+ exige tipo y permiso por servicio,
  consentimiento de captura en cada sesión y un solo `VirtualDisplay` por consentimiento.
- **Cámara en segundo plano:** otra app puede quitártela. Los fabricantes pueden matar servicios para ahorrar batería.
- **Overlay:** la burbuja requiere "mostrar sobre otras apps" y **aparece en el directo** si capturas la pantalla.
- **Térmica:** el estado térmico existe desde Android 10 y su precisión depende del fabricante.
- **1080p60:** que el códec declare soportarlo no garantiza mantenerlo durante una hora.

## Pendiente conocido

- Orientación y recorte de la cámara (se asume captura 16:9) y proporción de la pantalla: validar en dispositivos reales.
- La prueba de bitrate es un valor introducido a mano.
- Los cambios de destinos o de escena no se guardan como perfiles de escena.
- HEVC: el codificador lo admite, pero la UI y el adaptador RootEncoder usan H.264.
- Sin Oboe: se usa `AudioRecord`. La "supresión" es `NoiseSuppressor` más una puerta de ruido básica.

## Roadmap

1. **0.2:** compilar en CI, prueba en dispositivos, transporte real validado, preset automático.
2. **0.3:** OAuth de Twitch y YouTube, relay de Kick, medición real de subida.
3. **0.4:** editor de escenas, capas de imagen, bitrate adaptativo por congestión.
4. **0.5:** HEVC/Enhanced RTMP, grabación local, Oboe si la latencia de monitor lo justifica.

## Licencia

Sin definir. Añade un archivo `LICENSE` antes de publicar (Apache-2.0 encaja con las dependencias).
