//! Emparejamiento con código de seis cifras (Android 11 o posterior).

use std::{
    io::{self, Read, Write},
    net::TcpStream,
    time::Duration,
};

use aes_gcm::{aead::Aead, Aes128Gcm, KeyInit, Nonce};
use hkdf::Hkdf;
use rustls::StreamOwned;
use sha2::Sha256;

use crate::{
    key::AdbKey,
    spake2::{Role, Spake2},
    tls,
};

const PEER_INFO: usize = 8192;
const MSG_SPAKE2: u8 = 0;
const MSG_PEER_INFO: u8 = 1;

fn bad(msg: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg.to_owned())
}

fn send(s: &mut impl Write, kind: u8, payload: &[u8]) -> io::Result<()> {
    let mut packet = vec![1u8, kind];
    packet.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    packet.extend_from_slice(payload);
    s.write_all(&packet)?;
    s.flush()
}

fn receive(s: &mut impl Read, kind: u8) -> io::Result<Vec<u8>> {
    let mut head = [0u8; 6];
    s.read_exact(&mut head)?;
    let len = u32::from_be_bytes(head[2..].try_into().unwrap()) as usize;
    if head[0] != 1 || head[1] != kind || len == 0 || len > PEER_INFO * 2 {
        return Err(bad("Respuesta de emparejamiento inesperada"));
    }
    let mut payload = vec![0u8; len];
    s.read_exact(&mut payload)?;
    Ok(payload)
}

/// Empareja y devuelve el identificador del dispositivo.
pub fn pair(host: &str, port: u16, code: &str, key: &AdbKey) -> io::Result<String> {
    let tcp = crate::connect_tcp(host, port, Duration::from_secs(8))?;
    tcp.set_read_timeout(Some(Duration::from_secs(15)))?;
    let mut s: StreamOwned<_, TcpStream> = StreamOwned::new(tls::client(key)?, tcp);
    while s.conn.is_handshaking() {
        s.conn.complete_io(&mut s.sock)?;
    }

    let mut password = code.as_bytes().to_vec();
    let exported = s.conn.export_keying_material([0u8; 64], b"adb-label\0", None).map_err(tls::error)?;
    password.extend_from_slice(&exported);

    let spake = Spake2::new(Role::Client, &password);
    send(&mut s, MSG_SPAKE2, &spake.message)?;
    let theirs = receive(&mut s, MSG_SPAKE2)?;
    let shared = spake.finish(&theirs).ok_or_else(|| bad("Mensaje SPAKE2 no válido"))?;

    let mut aes_key = [0u8; 16];
    Hkdf::<Sha256>::new(None, &shared)
        .expand(b"adb pairing_auth aes-128-gcm key", &mut aes_key)
        .expect("longitud válida");
    let cipher = Aes128Gcm::new(&aes_key.into());
    // Cada sentido lleva su contador y solo cruza un mensaje: el nonce es cero.
    let nonce = Nonce::default();

    let mut info = vec![0u8; PEER_INFO]; // tipo 0: clave pública RSA
    let line = key.public_line();
    info[1..1 + line.len()].copy_from_slice(&line);
    let sealed = cipher.encrypt(&nonce, info.as_slice()).map_err(|_| bad("No se pudo cifrar"))?;
    send(&mut s, MSG_PEER_INFO, &sealed)?;

    let wrong_code = || io::Error::new(io::ErrorKind::PermissionDenied, "El código no coincide");
    // Con un código incorrecto, `adbd` corta en vez de responder.
    let reply = receive(&mut s, MSG_PEER_INFO).map_err(|e| match e.kind() {
        io::ErrorKind::UnexpectedEof | io::ErrorKind::ConnectionReset | io::ErrorKind::ConnectionAborted => wrong_code(),
        _ => e,
    })?;
    let peer = cipher.decrypt(&nonce, reply.as_slice()).map_err(|_| wrong_code())?;
    let end = peer.iter().skip(1).position(|b| *b == 0).map_or(peer.len(), |i| i + 1);
    Ok(String::from_utf8_lossy(&peer[1..end]).into_owned())
}
