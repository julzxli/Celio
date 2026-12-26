//! TLS 1.3 con certificados autofirmados, como `adb`.

use std::{io, sync::Arc};

use rustls::{
    client::{
        danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier},
        ResolvesClientCert,
    },
    crypto::{ring, verify_tls13_signature, CryptoProvider},
    pki_types::{CertificateDer, ServerName, UnixTime},
    sign::CertifiedKey,
    version::TLS13,
    ClientConfig, ClientConnection, DigitallySignedStruct, Error, SignatureScheme,
};

use crate::key::AdbKey;

/// ADB no usa autoridades: al emparejar, la confianza viene del código (SPAKE2
/// ligado a la sesión TLS); al conectar, es el dispositivo quien autentica al
/// cliente. El certificado del otro lado no lleva identidad que comprobar.
#[derive(Debug)]
struct SelfSignedPeer(Arc<CryptoProvider>);

impl ServerCertVerifier for SelfSignedPeer {
    fn verify_server_cert(
        &self,
        _: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        _: UnixTime,
    ) -> Result<ServerCertVerified, Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        _: &[u8],
        _: &CertificateDer<'_>,
        _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        Err(Error::General("ADB exige TLS 1.3".into()))
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, Error> {
        verify_tls13_signature(message, cert, dss, &self.0.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

/// `adbd` anuncia como autoridades los resúmenes de las claves que conoce; se
/// ignoran y se envía siempre nuestro certificado.
#[derive(Debug)]
struct AlwaysOurs(Arc<CertifiedKey>);

impl ResolvesClientCert for AlwaysOurs {
    fn resolve(&self, _: &[&[u8]], _: &[SignatureScheme]) -> Option<Arc<CertifiedKey>> {
        Some(self.0.clone())
    }
    fn has_certs(&self) -> bool {
        true
    }
}

pub fn error(e: Error) -> io::Error {
    io::Error::new(io::ErrorKind::PermissionDenied, format!("TLS: {e}"))
}

pub fn client(key: &AdbKey) -> io::Result<ClientConnection> {
    // Obsoleto por no llevar intercambio poscuántico; `adbd` tampoco lo ofrece.
    #[allow(deprecated)]
    let provider = Arc::new(ring::default_provider());
    let (cert, private) = key.certificate()?;
    let signing = provider.key_provider.load_private_key(private).map_err(error)?;
    let ours = Arc::new(CertifiedKey::new(vec![cert], signing));
    let mut config = ClientConfig::builder_with_provider(provider.clone())
        .with_protocol_versions(&[&TLS13])
        .map_err(error)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(SelfSignedPeer(provider)))
        .with_client_cert_resolver(Arc::new(AlwaysOurs(ours)));
    config.enable_sni = false;
    config.resumption = rustls::client::Resumption::disabled();
    let name = ServerName::try_from("adb").expect("nombre válido");
    ClientConnection::new(Arc::new(config), name).map_err(error)
}
