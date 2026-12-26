# Celio

App de Android para gestionar este teléfono u otro sin ordenador. Se conecta por **ADB inalámbrico** o por **Shizuku** en el propio dispositivo.

- **Apps:** instala `.apk`, `.apks`, `.apkm` y `.xapk`; extrae el APK de las instaladas; las duerme, desactiva, desinstala (también las del sistema) y recupera.
- **Archivos:** envía, trae, crea carpetas y elimina.
- **Red:** busca los dispositivos de la wifi y enseña su IP, nombre y servicios abiertos.
- **Optimizar:** cierra lo que está en segundo plano, vacía cachés, recompila apps y cambia la velocidad de las animaciones.
- **Terminal:** órdenes con permisos de `shell`, o de root si Shizuku lo tiene.

Requiere Android 8 o posterior. El vidrio refracta a partir de Android 13, desenfoca en Android 12 y es un tinte plano en los anteriores. El emparejamiento con código necesita Android 11 en el dispositivo de destino.

## Conectar

- **Shizuku:** instálalo, arráncalo y toca «Este teléfono con Shizuku».
- **Este teléfono sin Shizuku:** toca «Este teléfono por ADB inalámbrico» y escribe el código en la notificación.
- **Otro dispositivo:** activa su Depuración inalámbrica. Aparecerá en «Cerca de ti»; la primera vez hay que emparejarlo con el código.

## Cómo está hecha

| Parte | Tecnología |
| --- | --- |
| Interfaz | Kotlin y Jetpack Compose, sin Material, con sombreadores AGSL |
| ADB, emparejamiento y escáner de red | Rust, en [`core/`](core) |
| Órdenes locales | `UserService` de Shizuku |

El escáner es propio en vez de `nmap`: hace ping y prueba los puertos habituales sin añadir los 25 MB de `nmap` ni pedir root. Android oculta las direcciones MAC a las apps, así que solo se ven con el propio teléfono conectado.

## Compilar

Hacen falta JDK 21, el SDK de Android, el NDK (`ANDROID_NDK_HOME`), Rust y `cargo-ndk`.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
./gradlew :app:assembleRelease
```

El núcleo se puede probar sin Android: `cargo test` en `core/`, o `cargo run --example celio` contra un dispositivo real. `core/interop/pair_server.cc` es el otro lado del emparejamiento escrito con BoringSSL.

Cada etiqueta `v*` publica el APK en Releases.

### Firma

`app/dev.jks` es una clave de desarrollo compartida. **Antes de hacer público el repositorio o distribuir la app**, crea una propia y guárdala en los secretos `KEYSTORE_BASE64` y `KEYSTORE_PASSWORD` de Actions (alias `celio`), o en un `keystore.properties` local.

## Licencias de terceros

Los componentes de `ui/liquid` se adaptan de [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (Apache-2.0). Iconos de Lucide (ISC); tipografías Outfit y Figtree (OFL). Los textos están en [`licenses/`](licenses).
