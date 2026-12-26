//! SPAKE2 sobre Ed25519 tal como lo hace BoringSSL, que es lo que habla `adbd`.
//!
//! No es compatible con el crate `spake2`: cambian los puntos M y N, la
//! transcripción y el tratamiento del cofactor.

use curve25519_dalek::{
    constants::ED25519_BASEPOINT_TABLE,
    edwards::{CompressedEdwardsY, EdwardsPoint},
    scalar::Scalar,
};
use rand::RngCore;
use sha2::{Digest, Sha512};

const M: [u8; 32] = [
    0x5a, 0xda, 0x7e, 0x4b, 0xf6, 0xdd, 0xd9, 0xad, 0xb6, 0x62, 0x6d, 0x32, 0x13, 0x1c, 0x6b, 0x5c,
    0x51, 0xa1, 0xe3, 0x47, 0xa3, 0x47, 0x8f, 0x53, 0xcf, 0xcf, 0x44, 0x1b, 0x88, 0xee, 0xd1, 0x2e,
];
const N: [u8; 32] = [
    0x10, 0xe3, 0xdf, 0x0a, 0xe3, 0x7d, 0x8e, 0x7a, 0x99, 0xb5, 0xfe, 0x74, 0xb4, 0x46, 0x72, 0x10,
    0x3d, 0xbd, 0xdc, 0xbd, 0x06, 0xaf, 0x68, 0x0d, 0x71, 0x32, 0x9a, 0x11, 0x69, 0x3b, 0xc7, 0x78,
];

const CLIENT_NAME: &[u8] = b"adb pair client\0";
const SERVER_NAME: &[u8] = b"adb pair server\0";

#[derive(Clone, Copy, PartialEq)]
pub enum Role {
    Client,
    Server,
}

pub struct Spake2 {
    role: Role,
    /// La clave privada real es `8 * secret`.
    secret: Scalar,
    password_scalar: Scalar,
    password_hash: [u8; 64],
    pub message: [u8; 32],
}

/// `password * punto`, limitado al subgrupo de orden primo.
///
/// BoringSSL suma múltiplos del orden al escalar hasta que es múltiplo de 8.
/// El resultado equivale a quitar la torsión del punto y compensar con 1/8.
fn mask(point: &[u8; 32], password: &Scalar) -> EdwardsPoint {
    let p = CompressedEdwardsY(*point).decompress().expect("constante válida");
    p.mul_by_cofactor() * (password * Scalar::from(8u8).invert())
}

impl Spake2 {
    pub fn new(role: Role, password: &[u8]) -> Self {
        let mut seed = [0u8; 64];
        rand::rngs::OsRng.fill_bytes(&mut seed);
        let secret = Scalar::from_bytes_mod_order_wide(&seed);
        let password_hash: [u8; 64] = Sha512::digest(password).into();
        let password_scalar = Scalar::from_bytes_mod_order_wide(&password_hash);

        let public = (&secret * ED25519_BASEPOINT_TABLE).mul_by_cofactor();
        let own = if role == Role::Client { &M } else { &N };
        let message = (public + mask(own, &password_scalar)).compress().0;
        Self { role, secret, password_scalar, password_hash, message }
    }

    /// Clave compartida de 64 bytes, o `None` si el punto recibido no es válido.
    pub fn finish(&self, theirs: &[u8]) -> Option<[u8; 64]> {
        let theirs: [u8; 32] = theirs.try_into().ok()?;
        let point = CompressedEdwardsY(theirs).decompress()?;
        let other = if self.role == Role::Client { &N } else { &M };
        let unmasked = point - mask(other, &self.password_scalar);
        let shared = (unmasked.mul_by_cofactor() * self.secret).compress().0;

        let (client_msg, server_msg) = match self.role {
            Role::Client => (&self.message, &theirs),
            Role::Server => (&theirs, &self.message),
        };
        let mut sha = Sha512::new();
        for part in [CLIENT_NAME, SERVER_NAME, client_msg, server_msg, &shared, &self.password_hash] {
            sha.update((part.len() as u64).to_le_bytes());
            sha.update(part);
        }
        Some(sha.finalize().into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_password_same_key() {
        for i in 0..32u8 {
            let c = Spake2::new(Role::Client, &[i, 1, 2]);
            let s = Spake2::new(Role::Server, &[i, 1, 2]);
            assert_eq!(c.finish(&s.message), s.finish(&c.message));
            assert!(c.finish(&s.message).is_some());
        }
    }

    #[test]
    fn different_password_different_key() {
        let c = Spake2::new(Role::Client, b"123456");
        let s = Spake2::new(Role::Server, b"123457");
        assert_ne!(c.finish(&s.message), s.finish(&c.message));
    }
}
