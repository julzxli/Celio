//! Escáner de red local sin privilegios: ping ICMP y puertos TCP conocidos.
//!
//! Hace lo que `nmap -sn` y un `nmap -F` breve, sin arrastrar sus 25 MB.

use std::{
    collections::BTreeMap,
    io,
    net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream},
    os::fd::{AsRawFd, FromRawFd, OwnedFd},
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Mutex,
    },
    thread,
    time::{Duration, Instant},
};

/// Un puerto que rechaza también delata al equipo, así que pocos bastan.
const PROBES: [u16; 6] = [80, 443, 22, 445, 5555, 62078];
/// Lo que se mira en cada equipo encontrado.
pub const PORTS: [u16; 24] = [
    21, 22, 23, 53, 80, 139, 443, 445, 515, 548, 554, 631, 1883, 3389, 5000, 5555, 7000, 8008, 8009, 8080, 8443, 9100,
    32400, 62078,
];
const WORKERS: usize = 64;

#[derive(Clone, Debug, PartialEq)]
pub struct Host {
    pub ip: Ipv4Addr,
    pub millis: u32,
    pub ports: Vec<u16>,
}

/// Direcciones de la subred. Las mayores que /22 se recortan al /24 propio.
pub fn hosts(ip: Ipv4Addr, prefix: u8) -> Vec<Ipv4Addr> {
    let prefix = if prefix < 22 { 24 } else { prefix.min(32) };
    let mask = if prefix == 0 { 0 } else { u32::MAX << (32 - prefix) };
    let base = u32::from(ip) & mask;
    let last = base | !mask;
    if prefix >= 31 {
        return (base..=last).map(Ipv4Addr::from).collect();
    }
    (base + 1..last).map(Ipv4Addr::from).collect()
}

enum Probe {
    Open,
    Refused,
    Silent,
}

fn probe(ip: Ipv4Addr, port: u16, timeout: Duration) -> Probe {
    match TcpStream::connect_timeout(&SocketAddr::new(IpAddr::V4(ip), port), timeout) {
        Ok(_) => Probe::Open,
        Err(e) if e.kind() == io::ErrorKind::ConnectionRefused => Probe::Refused,
        Err(_) => Probe::Silent,
    }
}

/// Ping a toda la subred con un socket ICMP de datagramas (Android lo permite sin root).
fn ping_all(targets: &[Ipv4Addr], wait: Duration) -> io::Result<BTreeMap<Ipv4Addr, u32>> {
    // SAFETY: llamadas libc con punteros a locales vivas y longitudes exactas; el
    // descriptor pasa a `OwnedFd`, que lo cierra.
    unsafe {
        let raw = libc::socket(libc::AF_INET, libc::SOCK_DGRAM | libc::SOCK_CLOEXEC, libc::IPPROTO_ICMP);
        if raw < 0 {
            return Err(io::Error::last_os_error());
        }
        let fd = OwnedFd::from_raw_fd(raw);
        let start = Instant::now();
        let mut sent = BTreeMap::new();
        let mut found = BTreeMap::new();
        for round in 0..2u16 {
            for (i, ip) in targets.iter().enumerate() {
                if found.contains_key(ip) {
                    continue;
                }
                let mut packet = [0u8; 16];
                packet[0] = 8; // echo request; el núcleo pone identificador y suma
                packet[6..8].copy_from_slice(&((i as u16) | (round << 15)).to_be_bytes());
                let mut to: libc::sockaddr_in = std::mem::zeroed();
                to.sin_family = libc::AF_INET as _;
                to.sin_addr.s_addr = u32::from(*ip).to_be();
                sent.insert(*ip, start.elapsed());
                libc::sendto(
                    fd.as_raw_fd(),
                    packet.as_ptr().cast(),
                    packet.len(),
                    libc::MSG_DONTWAIT,
                    (&raw const to).cast(),
                    size_of::<libc::sockaddr_in>() as _,
                );
                if i % 32 == 31 {
                    thread::sleep(Duration::from_millis(4));
                }
            }
            let deadline = Instant::now() + wait / 2;
            loop {
                let left = deadline.saturating_duration_since(Instant::now()).as_millis() as i32;
                let mut poll = libc::pollfd { fd: fd.as_raw_fd(), events: libc::POLLIN, revents: 0 };
                if left <= 0 || libc::poll(&mut poll, 1, left) <= 0 {
                    break;
                }
                let mut buf = [0u8; 128];
                let mut from: libc::sockaddr_in = std::mem::zeroed();
                let mut len = size_of::<libc::sockaddr_in>() as libc::socklen_t;
                let n = libc::recvfrom(
                    fd.as_raw_fd(),
                    buf.as_mut_ptr().cast(),
                    buf.len(),
                    libc::MSG_DONTWAIT,
                    (&raw mut from).cast(),
                    &mut len,
                );
                if n > 0 && buf[0] == 0 {
                    let ip = Ipv4Addr::from(u32::from_be(from.sin_addr.s_addr));
                    if let Some(at) = sent.get(&ip) {
                        found.entry(ip).or_insert((start.elapsed().saturating_sub(*at)).as_millis() as u32);
                    }
                }
            }
        }
        Ok(found)
    }
}

/// Reparte `items` entre hilos.
fn parallel<T: Sync>(items: &[T], cancel: &AtomicBool, work: impl Fn(&T) + Sync) {
    let next = AtomicUsize::new(0);
    thread::scope(|scope| {
        for _ in 0..WORKERS.min(items.len()) {
            scope.spawn(|| {
                while !cancel.load(Ordering::Relaxed) {
                    let Some(item) = items.get(next.fetch_add(1, Ordering::Relaxed)) else { break };
                    work(item);
                }
            });
        }
    });
}

pub fn scan(ip: Ipv4Addr, prefix: u8, cancel: &AtomicBool) -> Vec<Host> {
    let targets = hosts(ip, prefix);
    let alive = Mutex::new(ping_all(&targets, Duration::from_millis(1600)).unwrap_or_default());

    // Los que ignoran el ping (Windows, algunos móviles) se buscan por TCP.
    let silent: Vec<_> = {
        let found = alive.lock().unwrap();
        targets.into_iter().filter(|t| !found.contains_key(t)).collect()
    };
    parallel(&silent, cancel, |ip| {
        for port in PROBES {
            let start = Instant::now();
            if !matches!(probe(*ip, port, Duration::from_millis(250)), Probe::Silent) {
                alive.lock().unwrap().insert(*ip, start.elapsed().as_millis() as u32);
                break;
            }
            if cancel.load(Ordering::Relaxed) {
                break;
            }
        }
    });

    let alive = alive.into_inner().unwrap();
    let checks: Vec<_> = alive.keys().flat_map(|ip| PORTS.map(|p| (*ip, p))).collect();
    let open = Mutex::new(BTreeMap::<Ipv4Addr, Vec<u16>>::new());
    parallel(&checks, cancel, |(ip, port)| {
        if matches!(probe(*ip, *port, Duration::from_millis(500)), Probe::Open) {
            open.lock().unwrap().entry(*ip).or_default().push(*port);
        }
    });
    let mut open = open.into_inner().unwrap();
    alive
        .into_iter()
        .map(|(ip, millis)| {
            let mut ports = open.remove(&ip).unwrap_or_default();
            ports.sort_unstable();
            Host { ip, millis, ports }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn subnet_ranges() {
        let ip = Ipv4Addr::new(192, 168, 1, 77);
        let h = hosts(ip, 24);
        assert_eq!((h.len(), h[0], h[253]), (254, Ipv4Addr::new(192, 168, 1, 1), Ipv4Addr::new(192, 168, 1, 254)));
        assert_eq!(hosts(ip, 16).len(), 254);
        assert_eq!(hosts(ip, 23).len(), 510);
        assert_eq!(hosts(ip, 30).len(), 2);
        assert_eq!(hosts(ip, 32), vec![ip]);
    }

    #[test]
    fn finds_loopback() {
        let found = scan(Ipv4Addr::LOCALHOST, 32, &AtomicBool::new(false));
        assert_eq!(found.len(), 1);
    }
}
