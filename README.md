<p align="center">
  <img src="docs/portada.png" alt="Celio: gestiona Android por ADB inalámbrico o Shizuku, sin root ni ordenador" width="100%">
</p>

<p align="center">
  <img alt="Android 8 o posterior" src="https://img.shields.io/badge/Android-8%2B-C71F63?style=flat-square&logo=android&logoColor=white">
  <img alt="Kotlin 2.5" src="https://img.shields.io/badge/Kotlin-2.5-C71F63?style=flat-square&logo=kotlin&logoColor=white">
  <img alt="Núcleo en Rust" src="https://img.shields.io/badge/n%C3%BAcleo-Rust-C71F63?style=flat-square&logo=rust&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/interfaz-Compose-C71F63?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img alt="APK de 4 MB" src="https://img.shields.io/badge/APK-4%20MB-C71F63?style=flat-square">
</p>

Celio es un gestor de dispositivos Android sin root. Implementa el protocolo ADB de forma nativa en Rust, sin incluir el binario `adb`, y usa el `UserService` de Shizuku para actuar sobre el propio teléfono. Las dos vías ofrecen la misma interfaz `Device`, así que cada función sirve igual en local y en remoto.

<table>
  <tr>
    <td width="25%"><img src="docs/inicio.png" alt="Inicio con un dispositivo conectado"></td>
    <td width="25%"><img src="docs/apps.png" alt="Lista de apps"></td>
    <td width="25%"><img src="docs/red.png" alt="Explorador de red"></td>
    <td width="25%"><img src="docs/oscuro.png" alt="Tema Frambuesa en modo oscuro"></td>
  </tr>
  <tr>
    <td align="center">Inicio</td>
    <td align="center">Apps</td>
    <td align="center">Red</td>
    <td align="center">Tema oscuro</td>
  </tr>
</table>

## Funciones

| | Qué hace | Cómo |
| --- | --- | --- |
| 📦 **Apps** | Instala `.apk`, `.apks`, `.apkm` y `.xapk` | Sesiones de `pm install-create`, filtrando los *splits* de otras ABI |
| 🧊 | Extrae, duerme, desactiva, desinstala y recupera | `appops`, *standby buckets*, `pm uninstall --user 0`, `install-existing` |
| 📁 **Archivos** | Envía, trae, crea y elimina | Servicio `sync:` de ADB (`SEND`, `RECV`, `LIS2`) |
| 📡 **Red** | Encuentra dispositivos con su IP, nombre y servicios | ICMP sin privilegios, sondeo TCP, mDNS inverso y NetBIOS |
| ⚡ **Optimizar** | Libera memoria y cachés, recompila apps | `am kill-all`, `pm trim-caches`, `cmd package compile` |
| 💻 **Terminal** | Órdenes con permisos de `shell` o root | `shell,v2` con salida, errores y código separados |

## Arquitectura

```mermaid
flowchart LR
    UI["Interfaz<br/>Compose + AGSL"] --> Hub["Hub<br/>estado y trabajos"]
    Hub --> Device{{"Device"}}
    Device --> Adb["AdbDevice"]
    Device --> Shizuku["ShizukuDevice"]
    Adb -- JNI --> Core["celio-core<br/>Rust"]
    Core -- "TCP / TLS 1.3" --> Adbd["adbd<br/>este u otro dispositivo"]
    Shizuku -- "Binder + pipes" --> Service["ShellService<br/>uid 2000 o 0"]
```

| Capa | Tecnología | Dónde |
| --- | --- | --- |
| Interfaz | Kotlin y Jetpack Compose, sin Material | [`ui/`](app/src/main/java/app/celio/ui) |
| Vidrio y anillo | Sombreadores AGSL: refracción, desenfoque y metabolas | [`Glass.kt`](app/src/main/java/app/celio/ui/Glass.kt), [`Ring.kt`](app/src/main/java/app/celio/ui/Ring.kt) |
| Lógica de dispositivo | Corrutinas sobre `Device` | [`core/`](app/src/main/java/app/celio/core) |
| ADB, emparejamiento y escáner | Rust, unido por JNI | [`core/`](core) |

### Núcleo ADB

- **Transporte:** flujos multiplexados sobre un socket, con mensajes de hasta 1 MiB y confirmación al consumir.
- **Autenticación:** TLS 1.3 con certificado RSA-2048 (Depuración inalámbrica) o firma del token `AUTH` (ADB por TCP clásico).
- **Emparejamiento:** SPAKE2 sobre Ed25519 en la variante de BoringSSL, ligado a la sesión con *keying material* exportado, HKDF-SHA256 y AES-128-GCM.
- **Interoperabilidad:** [`pair_server.cc`](core/interop/pair_server.cc) es el otro lado del emparejamiento escrito con BoringSSL, la biblioteca que usa Android.

### Explorador de red

Equivale a un `nmap -sn` seguido de un sondeo de 24 puertos habituales. Es propio porque `nmap` añadiría unos 25 MB. Android oculta las MAC a las apps, así que solo aparecen con el propio teléfono conectado.

## Compatibilidad

| Android | Vidrio | Conexión |
| --- | --- | --- |
| 13 o posterior | Refracción, desenfoque y brillo | Todas |
| 12 | Desenfoque | Todas |
| 11 | Tinte plano | Todas |
| 8 a 10 | Tinte plano | Shizuku y ADB por TCP; puede controlar dispositivos más nuevos |

## Conectar

<details open>
<summary><b>Este teléfono con Shizuku</b></summary>

Instala y arranca Shizuku, toca «Este teléfono con Shizuku» y autoriza a Celio.
</details>

<details>
<summary><b>Este teléfono sin Shizuku</b></summary>

Toca «Este teléfono por ADB inalámbrico». Celio abre Opciones de desarrollador: activa Depuración inalámbrica, elige vincular con código y escríbelo en la notificación de Celio.
</details>

<details>
<summary><b>Otro dispositivo</b></summary>

Activa su Depuración inalámbrica en la misma wifi. Aparece en «Cerca de ti»; la primera vez hay que emparejarlo con el código.
</details>

## Compilar

Necesitas JDK 21, el SDK de Android, el NDK en `ANDROID_NDK_HOME` y Rust.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
./gradlew :app:assembleRelease
```

El núcleo se prueba sin Android:

```sh
cd core
cargo test
cargo run --example celio -- shell 192.168.1.20 5555 getprop ro.product.model
```

GitHub Actions compila cada cambio, ejecuta las pruebas y recorre la app en un emulador. Cada etiqueta `v*` publica el APK en Releases.

> [!IMPORTANT]
> `app/dev.jks` es una clave de desarrollo compartida. Antes de hacer público el repositorio o distribuir la app, crea una propia y guárdala en los secretos `KEYSTORE_BASE64` y `KEYSTORE_PASSWORD` de Actions (alias `celio`), o en un `keystore.properties` local.

## Licencias de terceros

Los componentes de `ui/liquid` se adaptan de [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (Apache-2.0). Los iconos son de Lucide (ISC) y las tipografías, Outfit y Figtree (OFL). Los textos completos están en [`licenses/`](licenses).
