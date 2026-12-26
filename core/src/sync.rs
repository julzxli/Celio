//! Servicio `sync:` (archivos) y `shell,v2` (órdenes).

use std::{
    io::{self, Read, Write},
    sync::Arc,
};

use crate::connection::{Connection, Stream};

const CHUNK: usize = 64 * 1024;

fn request(s: &mut Stream, id: &[u8; 4], arg: &[u8]) -> io::Result<()> {
    let mut packet = id.to_vec();
    packet.extend_from_slice(&(arg.len() as u32).to_le_bytes());
    packet.extend_from_slice(arg);
    s.write_all(&packet)
}

fn read_u32(s: &mut Stream) -> io::Result<u32> {
    let mut b = [0u8; 4];
    s.read_exact(&mut b)?;
    Ok(u32::from_le_bytes(b))
}

fn read_id(s: &mut Stream) -> io::Result<[u8; 4]> {
    let mut b = [0u8; 4];
    s.read_exact(&mut b)?;
    Ok(b)
}

fn read_failure(s: &mut Stream) -> io::Error {
    let read = |s: &mut Stream| -> io::Result<String> {
        let len = read_u32(s)?.min(CHUNK as u32);
        let mut text = vec![0u8; len as usize];
        s.read_exact(&mut text)?;
        Ok(String::from_utf8_lossy(&text).into_owned())
    };
    match read(s) {
        Ok(text) => io::Error::other(text),
        Err(e) => e,
    }
}

fn unexpected() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "Respuesta de archivos inesperada")
}

pub struct Push(Stream);

impl Push {
    pub fn begin(c: &Arc<Connection>, path: &str, mode: u32) -> io::Result<Self> {
        let mut s = c.stream("sync:")?;
        request(&mut s, b"SEND", format!("{path},{}", 0o100000 | mode).as_bytes())?;
        Ok(Self(s))
    }

    pub fn chunk(&mut self, data: &[u8]) -> io::Result<()> {
        // Varios DATA por mensaje: cada WRTE cuesta un viaje de ida y vuelta.
        let mut packet = Vec::with_capacity(data.len() + 8 * (data.len() / CHUNK + 1));
        for part in data.chunks(CHUNK) {
            packet.extend_from_slice(b"DATA");
            packet.extend_from_slice(&(part.len() as u32).to_le_bytes());
            packet.extend_from_slice(part);
        }
        match self.0.write_all(&packet) {
            // Si el dispositivo cortó, su motivo dice más que «canal cerrado».
            Err(e) if e.kind() == io::ErrorKind::BrokenPipe => Err(match read_id(&mut self.0) {
                Ok(id) if &id == b"FAIL" => read_failure(&mut self.0),
                _ => e,
            }),
            other => other,
        }
    }

    pub fn finish(mut self, mtime: u32) -> io::Result<()> {
        let mut packet = b"DONE".to_vec();
        packet.extend_from_slice(&mtime.to_le_bytes());
        self.0.write_all(&packet)?;
        match &read_id(&mut self.0)? {
            b"OKAY" => Ok(()),
            b"FAIL" => Err(read_failure(&mut self.0)),
            _ => Err(unexpected()),
        }
    }
}

pub struct Pull(Stream);

impl Pull {
    pub fn begin(c: &Arc<Connection>, path: &str) -> io::Result<Self> {
        let mut s = c.stream("sync:")?;
        request(&mut s, b"RECV", path.as_bytes())?;
        Ok(Self(s))
    }

    pub fn chunk(&mut self) -> io::Result<Option<Vec<u8>>> {
        match &read_id(&mut self.0)? {
            b"DATA" => {
                let len = read_u32(&mut self.0)? as usize;
                if len > CHUNK {
                    return Err(unexpected());
                }
                let mut data = vec![0u8; len];
                self.0.read_exact(&mut data)?;
                Ok(Some(data))
            }
            b"DONE" => Ok(None),
            b"FAIL" => Err(read_failure(&mut self.0)),
            _ => Err(unexpected()),
        }
    }
}

pub struct Entry {
    pub mode: u32,
    pub size: u64,
    pub mtime: i64,
    pub name: String,
}

pub fn list(c: &Arc<Connection>, path: &str) -> io::Result<Vec<Entry>> {
    let v2 = c.has_feature("ls_v2");
    let mut s = c.stream("sync:")?;
    request(&mut s, if v2 { b"LIS2" } else { b"LIST" }, path.as_bytes())?;
    let mut entries = Vec::new();
    loop {
        let id = read_id(&mut s)?;
        match &id {
            b"DNT2" | b"DENT" | b"DONE" => {}
            b"FAIL" => return Err(read_failure(&mut s)),
            _ => return Err(unexpected()),
        }
        let mut head = [0u8; 72];
        let head = if v2 { &mut head[..] } else { &mut head[..16] };
        s.read_exact(head)?;
        if &id == b"DONE" {
            return Ok(entries);
        }
        let u32_at = |i: usize| u32::from_le_bytes(head[i..i + 4].try_into().unwrap());
        let u64_at = |i: usize| u64::from_le_bytes(head[i..i + 8].try_into().unwrap());
        let (mode, size, mtime, len) = if v2 {
            (u32_at(20), u64_at(36), u64_at(52) as i64, u32_at(68))
        } else {
            (u32_at(0), u32_at(4) as u64, u32_at(8) as i64, u32_at(12))
        };
        if len > 4096 {
            return Err(unexpected());
        }
        let mut name = vec![0u8; len as usize];
        s.read_exact(&mut name)?;
        let name = String::from_utf8_lossy(&name).into_owned();
        if name != "." && name != ".." {
            entries.push(Entry { mode, size, mtime, name });
        }
    }
}

pub enum ShellEvent {
    Stdout(Vec<u8>),
    Stderr(Vec<u8>),
    Exit(u8),
}

pub struct Shell {
    stream: Stream,
    v2: bool,
    done: bool,
}

impl Shell {
    pub fn open(c: &Arc<Connection>, command: &str) -> io::Result<Self> {
        let v2 = c.has_feature("shell_v2");
        let service = if v2 { format!("shell,v2,raw:{command}") } else { format!("shell:{command}") };
        Ok(Self { stream: c.stream(&service)?, v2, done: false })
    }

    pub fn canceller(&self) -> impl Fn() + Send + Sync + 'static {
        self.stream.canceller()
    }

    /// `None` al terminar. Los dispositivos sin `shell_v2` no dan código de salida.
    pub fn next(&mut self) -> io::Result<Option<ShellEvent>> {
        if self.done {
            return Ok(None);
        }
        if !self.v2 {
            let mut buf = vec![0u8; 16 * 1024];
            let n = self.stream.read(&mut buf)?;
            buf.truncate(n);
            self.done = n == 0;
            return Ok((n > 0).then_some(ShellEvent::Stdout(buf)));
        }
        loop {
            let mut id = [0u8; 1];
            if self.stream.read(&mut id)? == 0 {
                self.done = true;
                return Ok(None);
            }
            let len = read_u32(&mut self.stream)? as usize;
            if len > 1024 * 1024 {
                return Err(unexpected());
            }
            let mut data = vec![0u8; len];
            self.stream.read_exact(&mut data)?;
            match id[0] {
                1 => return Ok(Some(ShellEvent::Stdout(data))),
                2 => return Ok(Some(ShellEvent::Stderr(data))),
                3 => {
                    self.done = true;
                    return Ok(Some(ShellEvent::Exit(data.first().copied().unwrap_or(0))));
                }
                _ => {}
            }
        }
    }
}
