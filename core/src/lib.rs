//! Núcleo nativo de Celio: habla ADB directamente, sin el binario `adb`.

mod bridge;
pub mod connection;
pub mod key;
pub mod pairing;
pub mod scan;
pub mod spake2;
pub mod sync;
mod tls;

use std::{
    io,
    net::{TcpStream, ToSocketAddrs},
    time::Duration,
};

pub(crate) fn connect_tcp(host: &str, port: u16, timeout: Duration) -> io::Result<TcpStream> {
    let mut last = io::Error::new(io::ErrorKind::NotFound, "Dirección no encontrada");
    for addr in (host, port).to_socket_addrs()? {
        match TcpStream::connect_timeout(&addr, timeout) {
            Ok(s) => {
                s.set_nodelay(true)?;
                return Ok(s);
            }
            Err(e) => last = e,
        }
    }
    Err(last)
}
