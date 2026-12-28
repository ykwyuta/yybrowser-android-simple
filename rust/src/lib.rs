//! yybrowser（Android）の中核。
//!
//! * [`ads`] … 広告ブロック（yyeditor の yy-adblock の包み）
//! * [`backup`] … 認証情報のバックアップの暗号化
//! * [`bridge`] … JNI

pub mod ads;
pub mod backup;
mod bridge;
