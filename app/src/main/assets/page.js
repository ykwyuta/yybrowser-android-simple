// すべてのページ（iframe も）の最初に差し込む。アプリとは yyb（WebMessageListener）でやり取りする。
(() => {
  const port = window.yyb;
  if (!port) return;
  try { delete window.yyb; } catch (e) {}
  const send = (s) => port.postMessage(s);

  // 広告の枠を隠す CSS。adoptedStyleSheets ならページの CSP に止められない
  const sheet = new CSSStyleSheet();
  port.onmessage = (e) => {
    if (e.data[0] === '\u0001') return onBlob(JSON.parse(e.data.slice(1)));
    for (const rule of e.data.split('\n')) {
      if (rule) try { sheet.insertRule(rule, sheet.cssRules.length); } catch (x) {}
    }
    if (!document.adoptedStyleSheets.includes(sheet)) {
      document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet];
    }
  };
  send('hello');

  // blob: の中身。URL から読み直すと、ページの CSP に止められることがあるので、作られたときに控える
  const blobs = new Map(), kept = new Set(), create = URL.createObjectURL, revoke = URL.revokeObjectURL, Reader = FileReader;
  URL.createObjectURL = function createObjectURL(o) {
    const url = create.call(URL, o);
    if (o instanceof Blob) blobs.set(url, o);
    return url;
  };
  // 保存のボタンの多くは、押した直後に blob: を無効にする。アプリが読めるよう、少し遅らせる
  URL.revokeObjectURL = function revokeObjectURL(url) {
    setTimeout(() => { revoke.call(URL, url); if (!kept.has(String(url))) blobs.delete(String(url)); }, 60000);
  };
  // アプリからの求め。url だけなら、読むまで残しておく。id があれば at から len バイトを送る（なければ -1）
  const onBlob = async ({ url, id, at, len }) => {
    kept.add(url);
    if (!id) return;
    try {
      if (!blobs.has(url)) blobs.set(url, await (await fetch(url)).blob());
      const b = blobs.get(url), r = new Reader();
      r.onload = () => send('blob\n' + id + '\n' + b.size + '\n' + r.result.slice(r.result.indexOf(',') + 1));
      r.onerror = () => send('blob\n' + id + '\n-1\n');
      r.readAsDataURL(b.slice(at, at + len));
    } catch (e) { send('blob\n' + id + '\n-1\n'); }
  };

  // ページにある class・id を集めて送り、当てはまる汎用の規則だけを受け取る
  const seenC = new Set(), seenI = new Set();
  let cs = [], is = [], pending = [], timer = 0, hasLogin = false, asksNew = false;
  const isNew = (e) => /\bnew-password\b/i.test(e.getAttribute('autocomplete') || '');
  const visit = (e) => {
    if (e.id && typeof e.id === 'string' && !seenI.has(e.id)) { seenI.add(e.id); is.push(e.id); }
    if (e.classList) for (const c of e.classList) if (!seenC.has(c)) { seenC.add(c); cs.push(c); }
    if (!hasLogin && e.localName === 'input' && e.type === 'password') { hasLogin = true; send('form'); }
    if (!asksNew && e.localName === 'input' && e.type === 'password' &&
      (isNew(e) || document.querySelectorAll('input[type=password]').length > 1)) { asksNew = true; send('newpass'); }
  };
  const scan = (root) => {
    visit(root);
    for (const e of root.querySelectorAll('[class],[id],input')) visit(e);
  };
  const flush = () => {
    while (cs.length || is.length) {
      send('tokens\n' + cs.splice(0, 4000).join(' ') + '\n' + is.splice(0, 4000).join(' '));
    }
  };
  const start = () => {
    scan(document.documentElement);
    flush();
    new MutationObserver((ms) => {
      for (const m of ms) for (const n of m.addedNodes) if (n.nodeType === 1) pending.push(n);
      if (pending.length > 2000) pending = [document.documentElement];
      if (!timer) timer = setTimeout(() => {
        timer = 0;
        const p = pending;
        pending = [];
        for (const n of p) scan(n);
        flush();
      }, 500);
    }).observe(document.documentElement, { childList: true, subtree: true });
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true });
  else start();

  // ログインの送信。保存するかどうかはアプリが利用者に聞く
  let last = '';
  const capture = (scope) => {
    const root = (scope && scope.closest && scope.closest('form')) || document;
    const inputs = [...root.querySelectorAll('input')];
    // パスワードを変えるページでは、今のものではなく新しいものを覚える
    const filled = inputs.filter((i) => i.type === 'password' && i.value);
    if (!filled.length) return;
    const at = inputs.indexOf(filled.find(isNew) || filled[filled.length > 2 ? 1 : 0]);
    const user = inputs.slice(0, at).reverse().find((i) => ['text', 'email', 'tel'].includes(i.type) && i.value);
    const text = JSON.stringify({ user: user ? user.value : '', password: inputs[at].value });
    if (text !== last) { last = text; send('login\n' + text); }
  };
  document.addEventListener('submit', (e) => { if (e.isTrusted) capture(e.target); }, true);
  document.addEventListener('click', (e) => {
    const b = e.isTrusted && e.target.closest && e.target.closest('button,input[type=submit],[role=button]');
    // パスワードの表示の切り替えなどを拾わないよう、送信のボタンだけ
    if (b && (b.type === 'submit' || b.getAttribute('role') === 'button')) capture(b);
  }, true);
})();
