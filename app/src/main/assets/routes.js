// リバースプロキシで開いたページで、スクリプトが作る URL を、開いた名前とパスに直す（Rewriter.kt の続き）。
// R は転送の一覧 [{host, path, base, to}]。
(R) => {
  const under = (at, p) => at.startsWith(p) && (at.length === p.length || '/?'.includes(at[p.length]));
  const trim = (p) => p.replace(/\/+$/, '');
  const name = location.hostname, longest = (a, b) => b.path.length - a.path.length;
  const exact = R.filter((r) => r.host === name);
  const wild = R.filter((r) => r.host.startsWith('*.') && name.endsWith(r.host.slice(1))).sort((a, b) => b.host.length - a.host.length);
  const mine = (exact.length ? exact : wild.filter((r) => r.host === wild[0].host))
    .map((r) => ({ ...r, to: r.to.replace('*', name.slice(0, name.length - r.host.length + 1)) })).sort(longest);
  const here = mine.find((r) => under(location.pathname, trim(r.path)));
  if (!here) return;
  const inward = (r, at) => {
    const b = trim(r.base), p = trim(r.path);
    if (!r.base || !under(at, b) || (!b && p && under(at, p))) return at;
    return p + at.slice(b.length) || '/';
  };
  const origins = new Map();
  for (const r of [here, ...R.filter((r) => !r.host.startsWith('*.'))]) if (!origins.has(r.to)) origins.set(r.to, r);

  const fix = (v) => {
    const s = String(v), t = s.trim();
    if (!/^(\/|https?:|wss?:)/i.test(t)) return v;
    let u;
    try { u = new URL(t, location.href); } catch { return v; }
    const ws = /^ws/.test(u.protocol), origin = u.origin.replace(/^ws/, 'http'), tail = u.search + u.hash;
    let r = here, host = location.host;
    if (origin === location.origin) {
      const other = mine.find((m) => under(u.pathname, trim(m.path)));
      if (other && other !== here && other.path !== '/') return v;
    } else {
      r = origins.get(origin);
      if (!r) return v;
      if (r !== here) host = r.host;
    }
    const path = inward(r, u.pathname);
    if (origin === location.origin && path === u.pathname) return v;
    return (ws ? location.protocol.replace('http', 'ws') : location.protocol) + '//' + host + path + tail;
  };

  const wrap = (o, k, at) => {
    const f = o && o[k];
    if (typeof f !== 'function') return;
    o[k] = { [k](...a) { if (a.length > at && a[at] != null) a[at] = fix(a[at]); return f.apply(this, a); } }[k];
  };
  const { fetch } = window;
  // Request は作るときに直してある。中身のあるものは、後から作り直せない
  window.fetch = function (input, init) { return fetch.call(this, input instanceof Request ? input : fix(input), init); };
  wrap(XMLHttpRequest.prototype, 'open', 1);
  wrap(history, 'pushState', 2);
  wrap(history, 'replaceState', 2);
  wrap(window, 'open', 0);
  wrap(navigator, 'sendBeacon', 0);
  for (const k of ['Request', 'WebSocket', 'EventSource', 'Worker', 'SharedWorker']) {
    if (window[k]) window[k] = new Proxy(window[k], { construct: (T, [u, ...a], N) => Reflect.construct(T, [u instanceof Request ? u : fix(u), ...a], N) });
  }
  const KEYS = ['src', 'href', 'action', 'formAction', 'poster', 'data'];
  for (const T of ['Image', 'Script', 'Link', 'Anchor', 'IFrame', 'Media', 'Video', 'Source', 'Embed', 'Object', 'Form', 'Input', 'Button', 'Track', 'Area']) {
    const proto = window[`HTML${T}Element`]?.prototype;
    for (const k of KEYS) {
      const d = proto && Object.getOwnPropertyDescriptor(proto, k);
      if (d?.set) Object.defineProperty(proto, k, { ...d, set(v) { d.set.call(this, v == null ? v : fix(v)); } });
    }
  }
  const set = Element.prototype.setAttribute;
  Element.prototype.setAttribute = function setAttribute(k, v) {
    return set.call(this, k, KEYS.includes(String(k)) || String(k).toLowerCase() === 'formaction' ? fix(v) : v);
  };
  // innerHTML などで入ったリンクとフォーム
  const late = (e, k) => { const v = e && e.getAttribute(k); if (v != null && fix(v) !== v) set.call(e, k, fix(v)); };
  addEventListener('click', (e) => late(e.target instanceof Element && e.target.closest('a[href],area[href]'), 'href'), true);
  addEventListener('submit', (e) => { late(e.target, 'action'); if (e.submitter?.hasAttribute('formaction')) late(e.submitter, 'formaction'); }, true);
}
