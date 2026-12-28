//! 認証情報のバックアップ。端末の外に置くファイルなので、総当たりに時間のかかる
//! Argon2id でパスワードから鍵を作り、ChaCha20-Poly1305 で暗号化する。
//!
//! `YYBKUP1\0 | メモリー(KiB) | 回数 | 並列（各 u32 LE） | ソルト 16 | nonce 12 | 暗号文`
//! 暗号文より前の部分も、書き換えられていないかを確かめる。

use argon2::{Algorithm, Argon2, Params, Version};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use rand::RngCore;

const MAGIC: &[u8; 8] = b"YYBKUP1\0";
const SALT_AT: usize = 20;
const NONCE_AT: usize = 36;
const HEAD: usize = 48;
const COST: [u32; 3] = [64 * 1024, 3, 1];
/// 細工したファイルにメモリーや時間を使い切らされないための上限
const MAX_COST: [u32; 3] = [256 * 1024, 10, 4];

pub fn seal(password: &str, data: &[u8]) -> Result<Vec<u8>, String> {
    seal_with(COST, password, data)
}

fn seal_with(cost: [u32; 3], password: &str, data: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = MAGIC.to_vec();
    for c in cost {
        out.extend_from_slice(&c.to_le_bytes());
    }
    let mut random = [0; HEAD - SALT_AT];
    rand::rng().fill_bytes(&mut random);
    out.extend_from_slice(&random);
    let ct = cipher(cost, password, &out[SALT_AT..NONCE_AT])?
        .encrypt(
            Nonce::from_slice(&out[NONCE_AT..]),
            Payload {
                msg: data,
                aad: &out,
            },
        )
        .map_err(|_| "暗号化できません")?;
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn open(password: &str, file: &[u8]) -> Result<Vec<u8>, String> {
    if !file.starts_with(MAGIC) || file.len() < HEAD {
        return Err("このアプリのバックアップではありません".into());
    }
    let (head, ct) = file.split_at(HEAD);
    let cost =
        [8, 12, 16].map(|i| u32::from_le_bytes([head[i], head[i + 1], head[i + 2], head[i + 3]]));
    if cost.iter().zip(MAX_COST).any(|(&c, max)| c > max) {
        return Err("バックアップが壊れています".into());
    }
    cipher(cost, password, &head[SALT_AT..NONCE_AT])?
        .decrypt(
            Nonce::from_slice(&head[NONCE_AT..]),
            Payload { msg: ct, aad: head },
        )
        .map_err(|_| "開けません（パスワードが違うか、ファイルが壊れています）".into())
}

fn cipher(cost: [u32; 3], password: &str, salt: &[u8]) -> Result<ChaCha20Poly1305, String> {
    let params = Params::new(cost[0], cost[1], cost[2], Some(32))
        .map_err(|_| "バックアップが壊れています")?;
    let mut key = [0; 32];
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(password.as_bytes(), salt, &mut key)
        .map_err(|e| e.to_string())?;
    let c = ChaCha20Poly1305::new(Key::from_slice(&key));
    key.fill(0);
    Ok(c)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn restores_backups() {
        let data = "パスワード".as_bytes();
        let file = seal("correct horse", data).unwrap();
        assert_eq!(open("correct horse", &file).unwrap(), data);
        assert!(open("correct horsf", &file).is_err());
        assert!(!file.windows(6).any(|w| w == &data[..6]));
        assert_ne!(seal("correct horse", data).unwrap(), file);
    }

    #[test]
    fn detects_tampering() {
        let file = seal_with([64, 1, 1], "p", b"data").unwrap();
        assert_eq!(open("p", &file).unwrap(), b"data");
        for i in 0..file.len() {
            let mut bad = file.clone();
            bad[i] ^= 1;
            assert!(open("p", &bad).is_err(), "{i}");
        }
        for n in 0..file.len() {
            assert!(open("p", &file[..n]).is_err(), "{n}");
        }
        assert!(open("p", &[&file[..], b"x"].concat()).is_err());
        let mut huge = file.clone();
        huge[8..12].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(open("p", &huge).is_err());
    }
}
