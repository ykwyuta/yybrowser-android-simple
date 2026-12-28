//! Kotlin の `dev.yybrowser.core.Native` から呼ばれる関数。

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::Path;

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jstring};

use crate::{ads, backup};

/// パニックを Java に漏らさず、失敗は例外にする。
fn guard<T>(env: &mut JNIEnv, default: T, f: impl FnOnce(&mut JNIEnv) -> Result<T, String>) -> T {
    let r = catch_unwind(AssertUnwindSafe(|| f(env)))
        .unwrap_or_else(|_| Err("内部エラーが起きました".into()));
    r.unwrap_or_else(|e| {
        if !env.exception_check().unwrap_or(false) {
            let _ = env.throw_new("dev/yybrowser/core/NativeException", e);
        }
        default
    })
}

fn text(env: &mut JNIEnv, s: &JString) -> Result<String, String> {
    env.get_string(s).map(Into::into).map_err(|e| e.to_string())
}

fn bytes(env: &mut JNIEnv, b: &JByteArray) -> Result<Vec<u8>, String> {
    env.convert_byte_array(b).map_err(|e| e.to_string())
}

fn new_string(env: &mut JNIEnv, s: String) -> Result<jstring, String> {
    env.new_string(s)
        .map(|s| s.into_raw())
        .map_err(|e| e.to_string())
}

macro_rules! export {
    ($name:ident ( $env:ident $(, $arg:ident : $ty:ty)* ) -> $ret:ty, $default:expr, $body:block) => {
        #[unsafe(no_mangle)]
        #[allow(non_snake_case)]
        pub extern "system" fn $name<'l>(mut env: JNIEnv<'l>, _: JClass<'l> $(, $arg: $ty)*) -> $ret {
            guard(&mut env, $default, |$env| $body)
        }
    };
}

const NULL: jstring = std::ptr::null_mut();

export!(Java_dev_yybrowser_core_Native_adsBuild(env, dir: JString<'l>, urls: JString<'l>) -> jint, 0, {
    let (dir, urls) = (text(env, &dir)?, text(env, &urls)?);
    let urls: Vec<String> = urls.lines().map(str::to_owned).collect();
    Ok(ads::build(Path::new(&dir), &urls) as jint)
});

export!(Java_dev_yybrowser_core_Native_adsDue(env, dir: JString<'l>, url: JString<'l>) -> jboolean, 0, {
    let (dir, url) = (text(env, &dir)?, text(env, &url)?);
    Ok(ads::is_due(Path::new(&dir), &url).into())
});

export!(Java_dev_yybrowser_core_Native_adsStore(env, dir: JString<'l>, url: JString<'l>, body: JByteArray<'l>) -> jboolean, 0, {
    let (dir, url, body) = (text(env, &dir)?, text(env, &url)?, bytes(env, &body)?);
    ads::store(Path::new(&dir), &url, &body).map(|()| 1)
});

export!(Java_dev_yybrowser_core_Native_adsFail(env, dir: JString<'l>, url: JString<'l>, error: JString<'l>) -> jboolean, 0, {
    let (dir, url, error) = (text(env, &dir)?, text(env, &url)?, text(env, &error)?);
    ads::fail(Path::new(&dir), &url, &error);
    Ok(1)
});

export!(Java_dev_yybrowser_core_Native_adsState(env, dir: JString<'l>, url: JString<'l>) -> jstring, NULL, {
    let (dir, url) = (text(env, &dir)?, text(env, &url)?);
    let s = ads::state(Path::new(&dir), &url).to_string();
    new_string(env, s)
});

export!(Java_dev_yybrowser_core_Native_shouldBlock(env, url: JString<'l>, page: JString<'l>, kinds: JString<'l>) -> jboolean, 0, {
    let (url, page, kinds) = (text(env, &url)?, text(env, &page)?, text(env, &kinds)?);
    Ok(ads::should_block(&url, &page, &kinds).into())
});

export!(Java_dev_yybrowser_core_Native_hostCss(env, page: JString<'l>) -> jstring, NULL, {
    let page = text(env, &page)?;
    new_string(env, ads::host_css(&page))
});

export!(Java_dev_yybrowser_core_Native_genericCss(env, page: JString<'l>, tokens: JString<'l>) -> jstring, NULL, {
    let (page, tokens) = (text(env, &page)?, text(env, &tokens)?);
    new_string(env, ads::generic_css(&page, &tokens))
});

export!(Java_dev_yybrowser_core_Native_sealBackup(env, password: JString<'l>, data: JByteArray<'l>) -> jbyteArray, NULL, {
    let (password, data) = (text(env, &password)?, bytes(env, &data)?);
    let file = backup::seal(&password, &data)?;
    env.byte_array_from_slice(&file).map(|a| a.into_raw()).map_err(|e| e.to_string())
});

export!(Java_dev_yybrowser_core_Native_openBackup(env, password: JString<'l>, file: JByteArray<'l>) -> jbyteArray, NULL, {
    let (password, file) = (text(env, &password)?, bytes(env, &file)?);
    let data = backup::open(&password, &file)?;
    env.byte_array_from_slice(&data).map(|a| a.into_raw()).map_err(|e| e.to_string())
});
