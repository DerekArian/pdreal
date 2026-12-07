# PeerDrop

Aplicación Android desarrollada en Kotlin y Jetpack Compose para transferir archivos de forma local y directa sin depender de la nube.

## Características

* **Envío directo P2P (TCP):** Transferencia directa por red local (Wi-Fi o hotspot) indicando la **IP destino** y el **puerto** (por defecto `8989`, configurable).
* **Envío a cualquier dispositivo:** Integración con el menú nativo de compartir de Android (como Quick Share o Bluetooth) para enviar archivos a equipos cercanos sin configurar IP ni puerto.
* **Cuentas y almacenamiento local:** Gestión de cuentas con almacenamiento local en JSON y hash de contraseña con sal (SHA).

## Uso rápido (Envío directo P2P)

1. Conecta el teléfono y el dispositivo receptor a la misma red local (no se requiere conexión a internet).
2. Inicia el receptor escuchando en el puerto configurado (por defecto `8989`), por ejemplo `receptor.py` en la PC.
3. Abre **PeerDrop**, selecciona los archivos, ingresa la IP local del receptor, verifica el puerto `8989` y pulsa **Envío directo P2P**.

## Requisitos y notas de red

* Android Studio y Kotlin / Jetpack Compose para compilar la aplicación.
* En Windows, asegúrate de que el perfil de red y el firewall permitan el tráfico entrante en el puerto `8989`.
