//! Transporte ADB: saludo, autenticación y flujos multiplexados.

use std::{
    collections::{HashMap, VecDeque},
    io::{self, Read, Write},
    net::{Shutdown, TcpStream},
    sync::{
        atomic::{AtomicU32, Ordering},
        Arc, Condvar, Mutex, MutexGuard, Weak,
    },
    thread,
    time::{Duration, Instant},
};


use rustls::ClientConnection;

use crate::{key::AdbKey, tls};

const fn command(s: &[u8; 4]) -> u32 {
    u32::from_le_bytes(*s)
}
const CNXN: u32 = command(b"CNXN");
const AUTH: u32 = command(b"AUTH");
const STLS: u32 = command(b"STLS");
const OPEN: u32 = command(b"OPEN");
const OKAY: u32 = command(b"OKAY");
const CLSE: u32 = command(b"CLSE");
const WRTE: u32 = command(b"WRTE");

const VERSION: u32 = 0x0100_0001;
const STLS_VERSION: u32 = 0x0100_0000;
const MAX_DATA: u32 = 1024 * 1024;
const BANNER: &[u8] = b"host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir\0";

struct Message {
    command: u32,
    arg0: u32,
    arg1: u32,
    data: Vec<u8>,
}

fn encode(command: u32, arg0: u32, arg1: u32, data: &[u8]) -> Vec<u8> {
    let sum = data.iter().fold(0u32, |a, b| a.wrapping_add(*b as u32));
    let mut out = Vec::with_capacity(24 + data.len());
    for v in [command, arg0, arg1, data.len() as u32, sum, !command] {
        out.extend_from_slice(&v.to_le_bytes());
    }
    out.extend_from_slice(data);
    out
}

fn read_message(r: &mut impl Read) -> io::Result<Message> {
    let mut head = [0u8; 24];
    r.read_exact(&mut head)?;
    let word = |i: usize| u32::from_le_bytes(head[i * 4..i * 4 + 4].try_into().unwrap());
    if word(5) != !word(0) || word(3) > MAX_DATA {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "El puerto no responde como ADB"));
    }
    let mut data = vec![0u8; word(3) as usize];
    r.read_exact(&mut data)?;
    Ok(Message { command: word(0), arg0: word(1), arg1: word(2), data })
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Mitad de escritura. En TLS, el estado criptográfico se comparte con el lector.
struct Writer {
    sock: TcpStream,
    tls: Option<Arc<Mutex<ClientConnection>>>,
}

impl Writer {
    fn send(&mut self, packet: &[u8]) -> io::Result<()> {
        let Some(tls) = &self.tls else { return self.sock.write_all(packet) };
        // Trozos del búfer interno de rustls, para no perder bytes ni crecer sin límite.
        for chunk in packet.chunks(32 * 1024) {
            let mut conn = lock(tls);
            conn.writer().write_all(chunk)?;
            while conn.wants_write() {
                conn.write_tls(&mut self.sock)?;
            }
        }
        Ok(())
    }
}

/// Mitad de lectura: espera en el socket sin retener el cerrojo de TLS.
struct Reader {
    sock: TcpStream,
    tls: Option<Arc<Mutex<ClientConnection>>>,
    raw: Vec<u8>,
    start: usize,
    end: usize,
}

impl Read for Reader {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let Some(tls) = &self.tls else { return self.sock.read(buf) };
        loop {
            {
                let mut conn = lock(tls);
                match conn.reader().read(buf) {
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => {}
                    other => return other,
                }
                if self.start < self.end {
                    let mut pending = &self.raw[self.start..self.end];
                    self.start += conn.read_tls(&mut pending)?;
                    conn.process_new_packets().map_err(tls::error)?;
                    while conn.wants_write() {
                        conn.write_tls(&mut self.sock)?;
                    }
                    continue;
                }
            }
            self.start = 0;
            self.end = self.sock.read(&mut self.raw)?;
            if self.end == 0 {
                return Err(io::ErrorKind::UnexpectedEof.into());
            }
        }
    }
}

#[derive(Default)]
struct StreamState {
    remote: u32,
    ready: bool,
    closed: bool,
    incoming: VecDeque<Vec<u8>>,
}

struct Shared {
    state: Mutex<StreamState>,
    changed: Condvar,
}

pub struct Connection {
    writer: Mutex<Writer>,
    /// Copia del socket para cortar sin esperar al cerrojo de escritura.
    control: TcpStream,
    streams: Mutex<Option<HashMap<u32, Weak<Shared>>>>,
    next_id: AtomicU32,
    max_data: usize,
    pub banner: String,
}

impl Connection {
    /// `auth_wait` es cuánto esperar a que acepten el aviso en la pantalla del dispositivo.
    pub fn open(host: &str, port: u16, key: &AdbKey, auth_wait: Duration) -> io::Result<Arc<Self>> {
        let mut sock = crate::connect_tcp(host, port, Duration::from_secs(6))?;
        sock.set_read_timeout(Some(Duration::from_secs(10)))?;
        sock.set_write_timeout(Some(Duration::from_secs(30)))?;
        sock.write_all(&encode(CNXN, VERSION, MAX_DATA, BANNER))?;

        let mut reader = Reader { sock: sock.try_clone()?, tls: None, raw: vec![0; 64 * 1024], start: 0, end: 0 };
        let mut tried_signature = false;
        let hello = loop {
            let msg = read_message(&mut reader).map_err(|e| {
                if tried_signature && matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) {
                    io::Error::new(io::ErrorKind::PermissionDenied, "Nadie aceptó la depuración en el dispositivo")
                } else if reader.tls.is_some() && !matches!(e.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) {
                    io::Error::new(io::ErrorKind::PermissionDenied, "El dispositivo no reconoce a Celio. Emparéjalo primero")
                } else {
                    e
                }
            })?;
            match msg.command {
                CNXN => break msg,
                STLS if reader.tls.is_none() => {
                    sock.write_all(&encode(STLS, STLS_VERSION, 0, &[]))?;
                    let mut conn = tls::client(key)?;
                    while conn.is_handshaking() {
                        conn.complete_io(&mut sock)?;
                    }
                    reader.tls = Some(Arc::new(Mutex::new(conn)));
                }
                AUTH if msg.arg0 == 1 && !tried_signature => {
                    tried_signature = true;
                    sock.write_all(&encode(AUTH, 2, 0, &key.sign_token(&msg.data)?))?;
                }
                AUTH if msg.arg0 == 1 => {
                    sock.set_read_timeout(Some(auth_wait))?;
                    sock.write_all(&encode(AUTH, 3, 0, &key.public_line()))?;
                }
                _ => return Err(io::Error::new(io::ErrorKind::InvalidData, "Saludo ADB inesperado")),
            }
        };
        sock.set_read_timeout(None)?;

        let connection = Arc::new(Self {
            control: sock.try_clone()?,
            writer: Mutex::new(Writer { sock, tls: reader.tls.clone() }),
            streams: Mutex::new(Some(HashMap::new())),
            next_id: AtomicU32::new(1),
            max_data: (hello.arg1.clamp(4096, MAX_DATA)) as usize,
            banner: String::from_utf8_lossy(&hello.data).trim_end_matches('\0').to_owned(),
        });
        let weak = Arc::downgrade(&connection);
        thread::Builder::new().name("celio-adb".into()).spawn(move || {
            while let Ok(msg) = read_message(&mut reader) {
                let Some(conn) = weak.upgrade() else { break };
                if conn.dispatch(msg).is_err() {
                    break;
                }
            }
            let _ = reader.sock.shutdown(Shutdown::Both);
            if let Some(conn) = weak.upgrade() {
                conn.fail_streams();
            }
        })?;
        Ok(connection)
    }

    pub fn has_feature(&self, name: &str) -> bool {
        self.banner
            .split(';')
            .filter_map(|p| p.split("features=").nth(1))
            .any(|list| list.split(',').any(|f| f == name))
    }

    pub fn is_alive(&self) -> bool {
        lock(&self.streams).is_some()
    }

    pub fn close(&self) {
        let _ = self.control.shutdown(Shutdown::Both);
        self.fail_streams();
    }

    fn send(&self, command: u32, arg0: u32, arg1: u32, data: &[u8]) -> io::Result<()> {
        let sent = lock(&self.writer).send(&encode(command, arg0, arg1, data));
        if sent.is_err() {
            // Un mensaje a medias deja el protocolo sin arreglo.
            self.close();
        }
        sent
    }

    fn fail_streams(&self) {
        for shared in lock(&self.streams).take().into_iter().flatten().filter_map(|(_, s)| s.upgrade()) {
            lock(&shared.state).closed = true;
            shared.changed.notify_all();
        }
    }

    fn dispatch(&self, msg: Message) -> io::Result<()> {
        let shared = match lock(&self.streams).as_ref() {
            Some(map) => map.get(&msg.arg1).and_then(Weak::upgrade),
            None => return Err(io::ErrorKind::NotConnected.into()),
        };
        let Some(shared) = shared else {
            // Flujo que ya cerramos: que el dispositivo también lo suelte.
            return if msg.command == WRTE { self.send(CLSE, msg.arg1, msg.arg0, &[]) } else { Ok(()) };
        };
        let mut state = lock(&shared.state);
        match msg.command {
            OKAY => {
                state.remote = msg.arg0;
                state.ready = true;
            }
            WRTE => state.incoming.push_back(msg.data),
            CLSE => state.closed = true,
            _ => {}
        }
        drop(state);
        shared.changed.notify_all();
        Ok(())
    }

    pub fn stream(self: &Arc<Self>, service: &str) -> io::Result<Stream> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let shared = Arc::new(Shared { state: Mutex::default(), changed: Condvar::new() });
        match lock(&self.streams).as_mut() {
            Some(map) => map.insert(id, Arc::downgrade(&shared)),
            None => return Err(io::Error::new(io::ErrorKind::NotConnected, "Se perdió la conexión")),
        };
        let stream = Stream { connection: self.clone(), shared, id, current: Vec::new(), offset: 0 };
        self.send(OPEN, id, 0, format!("{service}\0").as_bytes())?;
        stream.wait_ready()?;
        // Una orden corta puede haber terminado ya; solo es rechazo si nunca se abrió.
        if lock(&stream.shared.state).remote == 0 {
            return Err(io::Error::new(io::ErrorKind::Unsupported, "El dispositivo rechazó la orden"));
        }
        Ok(stream)
    }
}

pub struct Stream {
    connection: Arc<Connection>,
    shared: Arc<Shared>,
    id: u32,
    current: Vec<u8>,
    offset: usize,
}

impl Stream {
    /// Espera el OKAY pendiente. `false` si el otro lado cerró.
    fn wait_ready(&self) -> io::Result<bool> {
        let deadline = Instant::now() + Duration::from_secs(60);
        let mut state = lock(&self.shared.state);
        while !state.ready && !state.closed {
            let left = deadline.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Err(io::Error::new(io::ErrorKind::TimedOut, "El dispositivo dejó de responder"));
            }
            state = self.shared.changed.wait_timeout(state, left).unwrap_or_else(|e| e.into_inner()).0;
        }
        Ok(state.ready && !state.closed)
    }

    pub fn has_feature(&self, name: &str) -> bool {
        self.connection.has_feature(name)
    }

    /// Permite cancelar desde otro hilo una lectura bloqueada.
    pub fn canceller(&self) -> impl Fn() + Send + Sync + 'static {
        let shared = Arc::downgrade(&self.shared);
        move || {
            if let Some(s) = shared.upgrade() {
                lock(&s.state).closed = true;
                s.changed.notify_all();
            }
        }
    }
}

impl Write for Stream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        if !self.wait_ready()? {
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "El dispositivo cerró el canal"));
        }
        let n = buf.len().min(self.connection.max_data);
        let remote = {
            let mut state = lock(&self.shared.state);
            state.ready = false;
            state.remote
        };
        self.connection.send(WRTE, self.id, remote, &buf[..n])?;
        Ok(n)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Read for Stream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        while self.offset == self.current.len() {
            let mut state = lock(&self.shared.state);
            let remote = loop {
                if let Some(data) = state.incoming.pop_front() {
                    self.current = data;
                    self.offset = 0;
                    break (!state.closed).then_some(state.remote);
                }
                if state.closed {
                    return Ok(0);
                }
                state = self.shared.changed.wait(state).unwrap_or_else(|e| e.into_inner());
            };
            drop(state);
            if let Some(remote) = remote {
                // Se confirma al consumir, así el dispositivo no se adelanta.
                self.connection.send(OKAY, self.id, remote, &[])?;
            }
        }
        let n = buf.len().min(self.current.len() - self.offset);
        buf[..n].copy_from_slice(&self.current[self.offset..self.offset + n]);
        self.offset += n;
        Ok(n)
    }
}

impl Drop for Stream {
    fn drop(&mut self) {
        if let Some(map) = lock(&self.connection.streams).as_mut() {
            map.remove(&self.id);
        }
        let remote = lock(&self.shared.state).remote;
        if remote != 0 && self.connection.is_alive() {
            let _ = self.connection.send(CLSE, self.id, remote, &[]);
        }
    }
}
