//! Puente JNI con `app.celio.core.Native`.
//!
//! Kotlin guarda identificadores, no punteros: usar uno ya cerrado da una
//! `IOException` en vez de tumbar el proceso.

use std::{
    any::Any,
    collections::HashMap,
    io,
    panic::{catch_unwind, AssertUnwindSafe},
    sync::{
        atomic::{AtomicBool, AtomicI64, Ordering},
        Arc, LazyLock, Mutex,
    },
    time::Duration,
};

use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jint, jlong, jstring},
    JNIEnv,
};

use crate::{
    connection::Connection,
    key::AdbKey,
    pairing, scan,
    sync::{self, Pull, Push, Shell, ShellEvent},
};

type Object = Arc<dyn Any + Send + Sync>;
static OBJECTS: LazyLock<Mutex<HashMap<i64, Object>>> = LazyLock::new(Default::default);
static NEXT: AtomicI64 = AtomicI64::new(1);
static SCAN_CANCEL: AtomicBool = AtomicBool::new(false);

struct ShellHandle {
    shell: Mutex<Shell>,
    cancel: Box<dyn Fn() + Send + Sync>,
}

fn objects() -> std::sync::MutexGuard<'static, HashMap<i64, Object>> {
    OBJECTS.lock().unwrap_or_else(|e| e.into_inner())
}

fn store<T: Any + Send + Sync>(value: Arc<T>) -> jlong {
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    objects().insert(id, value);
    id
}

fn load<T: Any + Send + Sync>(id: jlong) -> io::Result<Arc<T>> {
    objects()
        .get(&id)
        .cloned()
        .and_then(|o| o.downcast::<T>().ok())
        .ok_or_else(|| io::Error::new(io::ErrorKind::NotConnected, "La conexión ya está cerrada"))
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Convierte errores y pánicos en `java.io.IOException`.
fn guard<T>(env: &mut JNIEnv, default: T, f: impl FnOnce(&mut JNIEnv) -> io::Result<T>) -> T {
    let message = match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(v)) => return v,
        Ok(Err(e)) => describe(&e),
        Err(_) => "Fallo interno del núcleo".to_owned(),
    };
    if !env.exception_check().unwrap_or(true) {
        let _ = env.throw_new("java/io/IOException", message);
    }
    default
}

fn describe(e: &io::Error) -> String {
    use io::ErrorKind::*;
    if e.raw_os_error().is_none() && e.get_ref().is_some() {
        return e.to_string();
    }
    match e.kind() {
        ConnectionRefused => "El dispositivo rechaza la conexión en ese puerto".into(),
        TimedOut | WouldBlock => "El dispositivo no responde. Comprueba que estáis en la misma red".into(),
        ConnectionReset | ConnectionAborted | BrokenPipe | UnexpectedEof => "El dispositivo cortó la conexión".into(),
        _ => e.to_string(),
    }
}

fn jni_error(e: jni::errors::Error) -> io::Error {
    io::Error::other(e.to_string())
}

fn text(env: &mut JNIEnv, s: &JString) -> io::Result<String> {
    Ok(env.get_string(s).map_err(jni_error)?.into())
}

fn bytes(env: &mut JNIEnv, data: &[u8]) -> io::Result<jbyteArray> {
    Ok(env.byte_array_from_slice(data).map_err(jni_error)?.into_raw())
}

fn string(env: &mut JNIEnv, s: &str) -> io::Result<jstring> {
    Ok(env.new_string(s).map_err(jni_error)?.into_raw())
}

fn load_key(env: &mut JNIEnv, key: &JByteArray) -> io::Result<AdbKey> {
    AdbKey::load(&env.convert_byte_array(key).map_err(jni_error)?, "celio@android")
}

macro_rules! export {
    ($(fn $name:ident($env:ident $(, $arg:ident: $ty:ty)*) -> $ret:ty = $default:expr; $body:block)*) => {$(
        #[no_mangle]
        pub extern "system" fn $name<'l>(mut env: JNIEnv<'l>, _: JClass<'l> $(, $arg: $ty)*) -> $ret {
            guard(&mut env, $default, |$env| $body)
        }
    )*};
}

const NULL: jbyteArray = std::ptr::null_mut();

export! {
    fn Java_app_celio_core_Native_generateKey(env) -> jbyteArray = NULL; {
        bytes(env, &AdbKey::generate()?)
    }

    fn Java_app_celio_core_Native_pair(env, host: JString<'l>, port: jint, code: JString<'l>, key: JByteArray<'l>) -> jstring = NULL; {
        let (host, code, key) = (text(env, &host)?, text(env, &code)?, load_key(env, &key)?);
        let guid = pairing::pair(&host, port as u16, &code, &key)?;
        string(env, &guid)
    }

    fn Java_app_celio_core_Native_connect(env, host: JString<'l>, port: jint, key: JByteArray<'l>) -> jlong = 0; {
        let (host, key) = (text(env, &host)?, load_key(env, &key)?);
        Ok(store(Connection::open(&host, port as u16, &key, Duration::from_secs(45))?))
    }

    fn Java_app_celio_core_Native_banner(env, id: jlong) -> jstring = NULL; {
        let banner = load::<Connection>(id)?.banner.clone();
        string(env, &banner)
    }

    fn Java_app_celio_core_Native_isAlive(_env, id: jlong) -> jboolean = 0; {
        Ok(load::<Connection>(id).is_ok_and(|c| c.is_alive()) as jboolean)
    }

    fn Java_app_celio_core_Native_disconnect(_env, id: jlong) -> () = (); {
        if let Ok(c) = load::<Connection>(id) {
            c.close();
        }
        objects().remove(&id);
        Ok(())
    }

    fn Java_app_celio_core_Native_shellOpen(env, id: jlong, command: JString<'l>) -> jlong = 0; {
        let command = text(env, &command)?;
        let shell = Shell::open(&load::<Connection>(id)?, &command)?;
        let cancel = Box::new(shell.canceller());
        Ok(store(Arc::new(ShellHandle { shell: Mutex::new(shell), cancel })))
    }

    // El primer byte es el canal: 1 salida, 2 error, 3 código de salida.
    fn Java_app_celio_core_Native_shellRead(env, id: jlong) -> jbyteArray = NULL; {
        let handle = load::<ShellHandle>(id)?;
        let event = lock(&handle.shell).next()?;
        let (channel, data) = match event {
            None => return Ok(NULL),
            Some(ShellEvent::Stdout(d)) => (1, d),
            Some(ShellEvent::Stderr(d)) => (2, d),
            Some(ShellEvent::Exit(code)) => (3, vec![code]),
        };
        let mut out = Vec::with_capacity(data.len() + 1);
        out.push(channel);
        out.extend_from_slice(&data);
        bytes(env, &out)
    }

    fn Java_app_celio_core_Native_shellClose(_env, id: jlong) -> () = (); {
        if let Ok(handle) = load::<ShellHandle>(id) {
            (handle.cancel)();
        }
        let removed = objects().remove(&id);
        drop(removed);
        Ok(())
    }

    fn Java_app_celio_core_Native_pushBegin(env, id: jlong, path: JString<'l>, mode: jint) -> jlong = 0; {
        let path = text(env, &path)?;
        Ok(store(Arc::new(Mutex::new(Some(Push::begin(&load::<Connection>(id)?, &path, mode as u32)?)))))
    }

    fn Java_app_celio_core_Native_pushChunk(env, id: jlong, data: JByteArray<'l>, len: jint) -> () = (); {
        let mut chunk = vec![0i8; len as usize];
        env.get_byte_array_region(&data, 0, &mut chunk).map_err(jni_error)?;
        // SAFETY: i8 y u8 tienen la misma representación.
        let chunk = unsafe { std::slice::from_raw_parts(chunk.as_ptr().cast::<u8>(), chunk.len()) };
        let push = load::<Mutex<Option<Push>>>(id)?;
        let mut push = lock(&push);
        push.as_mut().ok_or(io::ErrorKind::NotConnected)?.chunk(chunk)
    }

    fn Java_app_celio_core_Native_pushEnd(_env, id: jlong, mtime: jint, commit: jboolean) -> () = (); {
        let push = load::<Mutex<Option<Push>>>(id)?;
        objects().remove(&id);
        let taken = lock(&push).take();
        match taken {
            Some(p) if commit != 0 => p.finish(mtime as u32),
            _ => Ok(()),
        }
    }

    fn Java_app_celio_core_Native_pullBegin(env, id: jlong, path: JString<'l>) -> jlong = 0; {
        let path = text(env, &path)?;
        Ok(store(Arc::new(Mutex::new(Pull::begin(&load::<Connection>(id)?, &path)?))))
    }

    fn Java_app_celio_core_Native_pullChunk(env, id: jlong) -> jbyteArray = NULL; {
        let pull = load::<Mutex<Pull>>(id)?;
        let chunk = lock(&pull).chunk()?;
        match chunk {
            Some(data) => bytes(env, &data),
            None => Ok(NULL),
        }
    }

    fn Java_app_celio_core_Native_pullEnd(_env, id: jlong) -> () = (); {
        let removed = objects().remove(&id);
        drop(removed);
        Ok(())
    }

    // Por entrada: modo u32, tamaño u64, fecha i64, longitud u16 y nombre, en big endian.
    fn Java_app_celio_core_Native_list(env, id: jlong, path: JString<'l>) -> jbyteArray = NULL; {
        let path = text(env, &path)?;
        let mut out = Vec::new();
        for e in sync::list(&load::<Connection>(id)?, &path)? {
            out.extend_from_slice(&e.mode.to_be_bytes());
            out.extend_from_slice(&e.size.to_be_bytes());
            out.extend_from_slice(&e.mtime.to_be_bytes());
            out.extend_from_slice(&(e.name.len() as u16).to_be_bytes());
            out.extend_from_slice(e.name.as_bytes());
        }
        bytes(env, &out)
    }

    // Una línea por equipo: «ip milisegundos puerto,puerto».
    fn Java_app_celio_core_Native_scan(env, ip: JString<'l>, prefix: jint) -> jstring = NULL; {
        let ip = text(env, &ip)?.parse().map_err(|_| io::Error::other("Dirección IPv4 no válida"))?;
        SCAN_CANCEL.store(false, Ordering::Relaxed);
        let lines: Vec<String> = scan::scan(ip, prefix as u8, &SCAN_CANCEL)
            .iter()
            .map(|h| {
                let ports: Vec<_> = h.ports.iter().map(u16::to_string).collect();
                format!("{} {} {}", h.ip, h.millis, ports.join(","))
            })
            .collect();
        string(env, &lines.join("\n"))
    }

    fn Java_app_celio_core_Native_cancelScan(_env) -> () = (); {
        SCAN_CANCEL.store(true, Ordering::Relaxed);
        Ok(())
    }
}
