//! Identidad ADB: clave RSA-2048, su formato propio de Android y el certificado TLS.

use std::io;

use base64::{engine::general_purpose::STANDARD, Engine};
use rsa::{
    pkcs8::{DecodePrivateKey, EncodePrivateKey},
    traits::PublicKeyParts,
    BigUint, Pkcs1v15Sign, RsaPrivateKey,
};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};

const KEY_BYTES: usize = 256;

pub struct AdbKey {
    private: RsaPrivateKey,
    pkcs8: Vec<u8>,
    name: String,
}

fn invalid<E: std::fmt::Display>(e: E) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, format!("Clave ADB no válida: {e}"))
}

impl AdbKey {
    pub fn generate() -> io::Result<Vec<u8>> {
        let key = RsaPrivateKey::new(&mut rand::rngs::OsRng, KEY_BYTES * 8).map_err(invalid)?;
        Ok(key.to_pkcs8_der().map_err(invalid)?.as_bytes().to_vec())
    }

    pub fn load(pkcs8: &[u8], name: &str) -> io::Result<Self> {
        let private = RsaPrivateKey::from_pkcs8_der(pkcs8).map_err(invalid)?;
        if private.size() != KEY_BYTES {
            return Err(invalid("se esperaba RSA de 2048 bits"));
        }
        Ok(Self { private, pkcs8: pkcs8.to_vec(), name: name.to_owned() })
    }

    /// `RSAPublicKey` de libcrypto_utils en base64, seguido del nombre.
    pub fn public_line(&self) -> Vec<u8> {
        let n = self.private.n();
        let word = BigUint::from(1u64 << 32);
        let n0 = (n % &word).to_bytes_le();
        let mut low = [0u8; 4];
        low[..n0.len()].copy_from_slice(&n0);
        let n0 = u32::from_le_bytes(low);
        // Inverso módulo 2^32 por Newton; cada vuelta dobla los bits correctos.
        let mut inv = 1u32;
        for _ in 0..5 {
            inv = inv.wrapping_mul(2u32.wrapping_sub(n0.wrapping_mul(inv)));
        }
        let rr = (BigUint::from(1u8) << (KEY_BYTES * 16)) % n;
        let e = self.private.e().to_bytes_le();

        let mut out = Vec::with_capacity(12 + KEY_BYTES * 2);
        out.extend_from_slice(&((KEY_BYTES / 4) as u32).to_le_bytes());
        out.extend_from_slice(&inv.wrapping_neg().to_le_bytes());
        out.extend(padded(n.to_bytes_le(), KEY_BYTES));
        out.extend(padded(rr.to_bytes_le(), KEY_BYTES));
        out.extend(padded(e, 4));
        format!("{} {}\0", STANDARD.encode(out), self.name).into_bytes()
    }

    /// Firma el token de 20 bytes de `AUTH`, que hace de resumen SHA-1.
    pub fn sign_token(&self, token: &[u8]) -> io::Result<Vec<u8>> {
        self.private.sign(Pkcs1v15Sign::new::<sha1::Sha1>(), token).map_err(invalid)
    }

    pub fn certificate(&self) -> io::Result<(CertificateDer<'static>, PrivateKeyDer<'static>)> {
        let der = PrivatePkcs8KeyDer::from(self.pkcs8.clone());
        let pair = rcgen::KeyPair::from_pkcs8_der_and_sign_algo(&der, &rcgen::PKCS_RSA_SHA256).map_err(invalid)?;
        let mut params = rcgen::CertificateParams::default();
        params.distinguished_name.push(rcgen::DnType::CommonName, "Adb");
        params.is_ca = rcgen::IsCa::Ca(rcgen::BasicConstraints::Unconstrained);
        let cert = params.self_signed(&pair).map_err(invalid)?;
        Ok((cert.der().clone(), PrivateKeyDer::Pkcs8(der)))
    }
}

fn padded(mut bytes: Vec<u8>, len: usize) -> Vec<u8> {
    bytes.resize(len, 0);
    bytes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn android_format() {
        let key = AdbKey::load(&AdbKey::generate().unwrap(), "celio").unwrap();
        let line = String::from_utf8(key.public_line()).unwrap();
        let raw = STANDARD.decode(line.split(' ').next().unwrap()).unwrap();
        assert_eq!(raw.len(), 524);
        assert!(line.ends_with(" celio\0"));
        let n0 = u32::from_le_bytes(raw[8..12].try_into().unwrap());
        let n0inv = u32::from_le_bytes(raw[4..8].try_into().unwrap());
        assert_eq!(n0.wrapping_mul(n0inv), u32::MAX);
        assert_eq!(&raw[520..], &65537u32.to_le_bytes());
    }
}
