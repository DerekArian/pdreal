# PeerDrop

## Qué es la app
**PeerDrop** es una aplicación móvil para Android desarrollada en Kotlin y Jetpack Compose que permite transferir archivos directamente entre dispositivos dentro de una misma red local (Wi-Fi o punto de acceso), sin depender de servidores externos, cables ni conexión a internet.

## Por qué esta idea y no otra
Compartir archivos entre teléfonos y computadoras suele requerir servicios en la nube que consumen datos móviles, comprimen archivos o exigen iniciar sesión en plataformas de terceros. PeerDrop resuelve este problema ofreciendo transferencias directas punto a punto (P2P) por TCP en red local, manteniendo los archivos privados en los dispositivos del usuario y aprovechando el menú nativo de compartir de Android para mayor rapidez.

## Tecnologías usadas en la app y en el desarrollo
* **Lenguaje:** Kotlin
* **Interfaz de usuario:** Jetpack Compose y Material 3
* **Redes y transferencia:** Sockets TCP cliente (`java.net.Socket` mediante corrutinas en `Dispatchers.IO`) en el puerto por defecto `8989` (búfer de 64 KB) y menú nativo de compartir de Android (`Intent.ACTION_SEND` / `ACTION_SEND_MULTIPLE`)
* **Seguridad y almacenamiento local:** Hash **SHA-256** con sal (`salt`) para credenciales y persistencia local en formato JSON
* **Entorno y herramientas de desarrollo:** Android Studio, Gradle (Kotlin DSL) y Git / GitHub

## Prerrequisitos
* Dispositivo físico o emulador con **Android 7.0 (API 24) o superior** (`minSdk = 24`, compilado con `targetSdk = 37`).
* Conexión a la misma red local (Wi-Fi o hotspot) entre el teléfono emisor y el dispositivo receptor.
* Permiso habilitado en Android para instalar aplicaciones desde fuentes desconocidas (al instalar el `.apk` manualmente).
* En caso de recibir archivos en una PC con Windows mediante receptor TCP, permitir el tráfico entrante en el puerto `8989` en el firewall.

## Cómo instalar el .apk
1. Descarga el archivo `peerdrop.apk` desde la sección **Releases** del repositorio.
2. Abre el archivo descargado desde el gestor de archivos de tu dispositivo Android.
3. Si el sistema lo solicita, activa la opción **Permitir desde esta fuente** para autorizar la instalación.
4. Pulsa **Instalar** y abre **PeerDrop** desde tu cajón de aplicaciones.

## Requisitos para desarrollar la app
* **Android Studio** (Ladybug o superior recomendado).
* **JDK 17** configurado en el entorno de compilación.
* **Android SDK** instalado con plataforma de compilación actualizada y herramientas de Gradle.
* Git instalado para clonar y gestionar el control de versiones del proyecto.

## Cómo se desarrolla la app (estructura)
El proyecto sigue la estructura estándar de una aplicación Android con Gradle (`com.example.peerdropdev`, versión `1.0`):

* `app/src/main/java/com/example/peerdropdev/` — Código fuente principal en Kotlin, incluyendo `MainActivity.kt`, `MainScreen.kt` (interfaz en Jetpack Compose, transferencia por sockets TCP, compartir archivos, cuentas y persistencia JSON) y el subpaquete `ui/theme/`.
* `app/src/main/res/` — Recursos gráficos, íconos de la aplicación, temas y cadenas de texto.
* `app/src/main/AndroidManifest.xml` — Declaración de permisos de red, actividades e intents para compartir archivos.
* `app/build.gradle.kts` y `settings.gradle.kts` — Configuración de dependencias, versiones de SDK y módulos de Gradle.

## Características y uso rápido
* **Envío directo P2P (TCP):** Selecciona uno o varios archivos, ingresa la dirección IP local del receptor, verifica el puerto `8989` y pulsa **Envío directo P2P**.
* **Envío a cualquier dispositivo:** Integración con el menú nativo de compartir de Android (como Quick Share o Bluetooth) para enviar archivos sin configurar IP ni puerto.
* **Cuentas locales:** Registro e inicio de sesión almacenados localmente en JSON con contraseñas protegidas mediante hash **SHA-256** con sal.

## Release y enlace de descarga
* **Última versión:** [PeerDrop v1.0.0](https://github.com/DerekArian/pdreal/releases/latest)
* **Descarga directa del instalador:** [peerdrop.apk](https://github.com/DerekArian/pdreal/releases/latest/download/peerdrop.apk)
