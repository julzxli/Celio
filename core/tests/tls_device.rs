//! Un `adbd` mínimo con TLS para probar el transporte completo.

use std::{
    io::{Read, Write},
    net::{TcpListener, TcpStream},
    sync::Arc,
    thread,
    time::Duration,
};

use celio::{
    connection::Connection,
    key::AdbKey,
    sync::{Shell, ShellEvent},
};
use rustls::{
    crypto::ring,
    pki_types::{CertificateDer, UnixTime},
    server::danger::{ClientCertVerified, ClientCertVerifier},
    DigitallySignedStruct, DistinguishedName, ServerConfig, ServerConnection, SignatureScheme, StreamOwned,
};

#[derive(Debug)]
struct AnyClient;

impl ClientCertVerifier for AnyClient {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }
    fn verify_client_cert(
        &self,
        _: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: UnixTime,
    ) -> Result<ClientCertVerified, rustls::Error> {
        Ok(ClientCertVerified::assertion())
    }
    fn verify_tls12_signature(
        &self,
        _: &[u8],
        _: &CertificateDer<'_>,
        _: &DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        unreachable!()
    }
    #[allow(deprecated)]
    fn verify_tls13_signature(
        &self,
        m: &[u8],
        c: &CertificateDer<'_>,
        d: &DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(m, c, d, &ring::default_provider().signature_verification_algorithms)
    }
    #[allow(deprecated)]
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        ring::default_provider().signature_verification_algorithms.supported_schemes()
    }
}

fn packet(cmd: &[u8; 4], a: u32, b: u32, data: &[u8]) -> Vec<u8> {
    let c = u32::from_le_bytes(*cmd);
    let mut out = Vec::new();
    for v in [c, a, b, data.len() as u32, 0, !c] {
        out.extend(v.to_le_bytes());
    }
    out.extend(data);
    out
}

fn read(s: &mut impl Read) -> std::io::Result<([u8; 4], u32, u32, Vec<u8>)> {
    let mut h = [0u8; 24];
    s.read_exact(&mut h)?;
    let w = |i: usize| u32::from_le_bytes(h[i..i + 4].try_into().unwrap());
    let mut d = vec![0; w(12) as usize];
    s.read_exact(&mut d)?;
    Ok((h[..4].try_into().unwrap(), w(4), w(8), d))
}

const BIG: usize = 5 * 1024 * 1024;

#[allow(deprecated)]
fn device(mut tcp: TcpStream) -> std::io::Result<()> {
    assert_eq!(&read(&mut tcp)?.0, b"CNXN");
    tcp.write_all(&packet(b"STLS", 0x0100_0000, 0, &[]))?;
    assert_eq!(&read(&mut tcp)?.0, b"STLS");

    let (cert, key) = AdbKey::load(&AdbKey::generate()?, "device")?.certificate()?;
    let config = ServerConfig::builder_with_provider(Arc::new(ring::default_provider()))
        .with_protocol_versions(&[&rustls::version::TLS13])
        .unwrap()
        .with_client_cert_verifier(Arc::new(AnyClient))
        .with_single_cert(vec![cert], key)
        .unwrap();
    let mut s = StreamOwned::new(ServerConnection::new(Arc::new(config)).unwrap(), tcp);
    s.write_all(&packet(b"CNXN", 0x0100_0001, 1 << 20, b"device::ro.product.model=Prueba;features=shell_v2,cmd"))?;

    while let Ok((cmd, theirs, _, data)) = read(&mut s) {
        if &cmd != b"OPEN" {
            continue;
        }
        let name = String::from_utf8_lossy(&data).trim_end_matches('\0').to_owned();
        if !name.starts_with("shell,v2,raw:") {
            s.write_all(&packet(b"CLSE", 0, theirs, &[]))?;
            continue;
        }
        let mine = theirs + 100;
        s.write_all(&packet(b"OKAY", mine, theirs, &[]))?;
        let mut body = Vec::new();
        for (id, d) in [(1u8, vec![b'x'; if name.ends_with("grande") { BIG } else { 4 }]), (2, b"aviso".to_vec()), (3, vec![7])] {
            for part in d.chunks(200_000) {
                body.push(id);
                body.extend((part.len() as u32).to_le_bytes());
                body.extend(part);
            }
        }
        for part in body.chunks(1 << 20) {
            s.write_all(&packet(b"WRTE", mine, theirs, part))?;
            while &read(&mut s)?.0 != b"OKAY" {}
        }
        s.write_all(&packet(b"CLSE", mine, theirs, &[]))?;
    }
    Ok(())
}

fn run(c: &Arc<Connection>, cmd: &str) -> (usize, Vec<u8>, Option<u8>) {
    let mut shell = Shell::open(c, cmd).unwrap();
    let (mut out, mut err, mut code) = (0, Vec::new(), None);
    while let Some(e) = shell.next().unwrap() {
        match e {
            ShellEvent::Stdout(d) => out += d.len(),
            ShellEvent::Stderr(d) => err.extend(d),
            ShellEvent::Exit(c) => code = Some(c),
        }
    }
    (out, err, code)
}

#[test]
fn shell_over_tls() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    thread::spawn(move || device(listener.accept().unwrap().0));

    let key = AdbKey::load(&AdbKey::generate().unwrap(), "celio").unwrap();
    let c = Connection::open("127.0.0.1", port, &key, Duration::from_secs(5)).unwrap();
    assert!(c.banner.contains("Prueba") && c.has_feature("shell_v2") && !c.has_feature("ls_v2"));
    assert_eq!(run(&c, "corta"), (4, b"aviso".to_vec(), Some(7)));
    assert_eq!(run(&c, "grande"), (BIG, b"aviso".to_vec(), Some(7)));
    assert!(c.stream("sync:").is_err());
    c.close();
    assert!(!c.is_alive());
    assert!(Shell::open(&c, "x").is_err());
}
