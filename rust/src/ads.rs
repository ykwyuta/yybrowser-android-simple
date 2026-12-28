//! 広告ブロックのエンジンを 1 つ持ち、要求の照合と、広告の枠を隠す CSS を返す。

use std::path::Path;
use std::sync::{Arc, RwLock};

use yy_adblock::AdBlocker;
use yy_adblock::lists::{self, Cache, CacheMeta};

static ENGINE: RwLock<Option<Arc<AdBlocker>>> = RwLock::new(None);

fn engine() -> Option<Arc<AdBlocker>> {
    ENGINE.read().unwrap_or_else(|e| e.into_inner()).clone()
}

/// キャッシュにあるリストからエンジンを作り直す。使った規則の数を返す（1 つもなければ 0）。
pub fn build(dir: &Path, urls: &[String]) -> usize {
    let cache = Cache::new(dir);
    let sources: Vec<_> = urls
        .iter()
        .filter_map(|u| Some((u.clone(), cache.text(u)?)))
        .collect();
    let blocker = AdBlocker::build(sources);
    let rules = blocker.rules;
    *ENGINE.write().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new(blocker));
    rules
}

/// ダウンロードし直す時期か。
pub fn is_due(dir: &Path, url: &str) -> bool {
    let cache = Cache::new(dir);
    CacheMeta::is_due(cache.meta(url).as_ref(), lists::now())
}

/// ダウンロードしたものを確かめてキャッシュに置く。だめなら前の本文を残して失敗を記録する。
pub fn store(dir: &Path, url: &str, bytes: &[u8]) -> Result<(), String> {
    let r = lists::validate_download(bytes).and_then(|text| {
        Cache::new(dir)
            .store(url, &text, lists::now())
            .map_err(|e| format!("保存できません: {e}"))
    });
    match r {
        Ok(_) => Ok(()),
        Err(e) => {
            fail(dir, url, &e);
            Err(e)
        }
    }
}

pub fn fail(dir: &Path, url: &str, error: &str) {
    let _ = Cache::new(dir).fail(url, error, lists::now());
}

/// リストの状態（`fetched`・`rules`・`error`）。
pub fn state(dir: &Path, url: &str) -> serde_json::Value {
    let m = Cache::new(dir).meta(url).unwrap_or_default();
    serde_json::json!({ "fetched": m.fetched, "rules": m.rules, "error": m.error })
}

/// 要求を止めるか。種類は `|` で区切って複数渡せる（Android の WebView は種類を教えないため）。
pub fn should_block(url: &str, page: &str, kinds: &str) -> bool {
    engine().is_some_and(|e| kinds.split('|').any(|k| e.should_block(url, page, k)))
}

/// ページのホスト向けの、広告の枠を隠す CSS。
pub fn host_css(page: &str) -> String {
    engine()
        .map(|e| e.page_cosmetic(page).css)
        .unwrap_or_default()
}

/// ページにある class・id に当てはまる汎用の規則の CSS。`tokens` は `<class …>\n<id …>`。
pub fn generic_css(page: &str, tokens: &str) -> String {
    let message = format!("{}{tokens}", yy_adblock::engine::MESSAGE_PREFIX);
    let (Some(e), Some((classes, ids))) = (engine(), yy_adblock::engine::parse_message(&message))
    else {
        return String::new();
    };
    e.generic_css(&classes, &ids, &e.page_cosmetic(page))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn caches_builds_and_blocks() {
        let d = tempfile::tempdir().unwrap();
        let url = "https://lists.example/a.txt";
        assert!(is_due(d.path(), url));
        assert!(store(d.path(), url, b"<html>login</html>").is_err());
        assert!(
            state(d.path(), url)["error"]
                .as_str()
                .unwrap()
                .contains("HTML")
        );
        store(
            d.path(),
            url,
            b"||ads.example^$script\nnews.example##.side\n##.ad-box\n",
        )
        .unwrap();
        assert!(!is_due(d.path(), url));
        assert_eq!(build(d.path(), &[url.into(), "https://none/".into()]), 3);
        let page = "https://news.example/";
        assert!(should_block(
            "https://ads.example/x",
            page,
            "xmlhttprequest|script"
        ));
        assert!(!should_block("https://ads.example/x", page, "image"));
        assert_eq!(host_css(page), ".side{display:none!important}\n");
        assert_eq!(
            generic_css(page, "ad-box body\n"),
            ".ad-box{display:none!important}\n"
        );
    }
}
