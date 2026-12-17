'use strict';
const N = window.Native;
const $ = s => document.querySelector(s);
const esc = v => String(v ?? '').replace(/[&<>"'`]/g, c => '&#' + c.charCodeAt(0) + ';');
const P = {
  home:'M3 11l9-8 9 8M5 10v10h14V10', send:'M12 20V5M6 11l6-6 6 6', receive:'M12 4v15M6 13l6 6 6-6',
  folder:'M3 7a2 2 0 012-2h4l2 2h8a2 2 0 012 2v8a2 2 0 01-2 2H5a2 2 0 01-2-2z',
  settings:'M4 7h10M18 7h2M16 5v4M4 17h2M10 17h10M8 15v4', history:'M12 7v5l3 2M4 12a8 8 0 108-8 8 8 0 00-6 3M5 3v5h5',
  qr:'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2h-2zM18 18h2v2h-2zM18 14h2M14 20h1',
  wifi:'M3 9a14 14 0 0118 0M6 13a9 9 0 0112 0M9.5 16.5a4 4 0 015 0M12 20h.01',
  phone:'M8 2h8a1 1 0 011 1v18a1 1 0 01-1 1H8a1 1 0 01-1-1V3a1 1 0 011-1zM11 19h2',
  file:'M6 2h8l5 5v15H6zM14 2v6h5', image:'M4 4h16v16H4zM4 17l5-5 4 4 2-2 5 5M9 8h.01',
  video:'M3 6h13v12H3zM16 10l5-3v10l-5-3', audio:'M9 18V5l11-2v13M9 18a3 3 0 11-3-3 3 3 0 013 3zM20 16a3 3 0 11-3-3 3 3 0 013 3z',
  zip:'M5 3h14v18H5zM12 3v2M12 7v2M12 11v2M10 15h4v3h-4z', apk:'M5 18V11a7 7 0 0114 0v7zM8 4l1.5 2.5M16 4l-1.5 2.5M9 12h.01M15 12h.01',
  link:'M14 4h6v6M20 4l-9 9M19 14v6H4V5h6',
  x:'M6 6l12 12M18 6L6 18', back:'M15 5l-7 7 7 7', more:'M12 5h.01M12 12h.01M12 19h.01', plus:'M12 5v14M5 12h14'
};
const icon = n => `<svg class="i" viewBox="0 0 24 24"><path d="${P[n]}"/></svg>`;
const CATS = {
  Photos:['jpg','jpeg','png','gif','webp','heic','bmp'], Videos:['mp4','mkv','mov','avi','webm','3gp'],
  Audio:['mp3','m4a','wav','ogg','flac','aac','opus'], Documents:['pdf','doc','docx','xls','xlsx','ppt','pptx','txt','csv','odt'],
  Archives:['zip','rar','7z','tar','gz'], APKs:['apk']
};
const catOf = n => { const e = n.split('.').pop().toLowerCase(); return Object.keys(CATS).find(k => CATS[k].includes(e)) || 'Other'; };
const catIcon = n => ({Photos:'image',Videos:'video',Audio:'audio',Archives:'zip',APKs:'apk'})[catOf(n)] || 'file';
const size = b => { if (b < 1024) return b + ' B'; const u = ['KB','MB','GB','TB']; let i = -1; do { b /= 1024; i++; } while (b >= 1024 && i < 3); return b.toFixed(b < 10 ? 1 : 0) + ' ' + u[i]; };
const eta = s => !isFinite(s) ? '--' : s < 60 ? Math.ceil(s) + ' s' : s < 3600 ? Math.floor(s/60) + ' m ' + Math.round(s%60) + ' s' : Math.floor(s/3600) + ' h ' + Math.floor(s%3600/60) + ' m';
const when = t => new Date(t).toLocaleString([], {day:'numeric',month:'short',hour:'numeric',minute:'2-digit'});

let S = {}, page = 'home', lastHtml = '', lastTransfer = null, animated = null, msgId = null;
let fm = {path:null, data:null, q:'', sort:'name', cat:'All'}, thumbs = new Map();

function head(title, sub, back) {
  return `<header>${back ? `<button class="icon-btn" data-go="${back}" aria-label="Back">${icon('back')}</button>` : ''}
    <div><h1>${title}</h1>${sub ? `<p class="sub">${sub}</p>` : ''}</div></header>`;
}
function permCard() {
  return S.storage ? '' : `<div class="glass card" style="margin-bottom:12px"><b>File access needed</b>
    <p class="note" style="margin-top:4px">FILEDROP saves received files to the FILEDROP folder and needs access to manage them.</p>
    <button class="btn primary" data-act="grant">Allow file access</button></div>`;
}
function sponsorCard() {
  return `<h2 class="sponsor-label">Sponsored</h2><button class="glass row" data-act="sponsor">
    <span class="ic">${icon('link')}</span><span class="t"><b>View sponsored offer</b><small>Ad · Opens in your browser</small></span></button>`;
}
const views = {
  home() {
    const t = S.transfer;
    return head('FILEDROP', 'Send Files. No Hassle.') + permCard() +
    (t ? `<button class="glass row tilt" data-go="progress" style="margin-bottom:12px"><span class="ic">${icon(t.sending?'send':'receive')}</span>
      <span class="t"><b>${t.sending ? 'Outgoing transfer' : 'Incoming transfer'}</b><small>${esc(t.state.toLowerCase())}</small></span></button>` : '') +
    `<div class="grid">
      <button class="glass tile tilt" data-go="send"><span class="ic">${icon('send')}</span><span><b>Send</b><small>Share files nearby</small></span></button>
      <button class="glass tile tilt" data-go="receive"><span class="ic">${icon('receive')}</span><span><b>Receive</b><small>${S.receive ? 'Visible now' : 'Get files'}</small></span></button>
    </div><h2>Shortcuts</h2><div class="glass list">
      ${[['scan','qr','Scan QR code','Pair with a receiving phone'],['connect','wifi','Device connection','Wi-Fi, hotspot, manual IP'],
         ['received','receive','Received files','Everything saved by FILEDROP'],['history','history','Transfer history','Sent and received']]
        .map(x => `<button class="row" data-go="${x[0]}"><span class="ic">${icon(x[1])}</span><span class="t"><b>${x[2]}</b><small>${x[3]}</small></span></button>`).join('')}
    </div>` + sponsorCard();
  },
  send() {
    const sel = S.selection || [], total = sel.reduce((a, f) => a + f.size, 0);
    return head('Send files', sel.length ? `${sel.length} selected, ${size(total)}` : 'Choose what you want to send') +
    `<div class="chips">${[['Photos','image/*'],['Videos','video/*'],['Audio','audio/*'],['Any file','*/*']]
      .map(x => `<button class="chip" data-act="pick" data-arg="${x[1]}">${x[0]}</button>`).join('')}</div>` +
    (sel.length ? `<div class="glass list">${sel.map((f, i) => `<div class="row"><span class="ic" ${catOf(f.name)=='Photos' ? `data-thumb="${i}"` : ''}>${icon(catIcon(f.name))}</span>
      <span class="t"><b>${esc(f.name)}</b><small>${size(f.size)}</small></span>
      <button class="icon-btn" data-act="remove" data-arg="${i}" aria-label="Remove">${icon('x')}</button></div>`).join('')}</div>
      <button class="btn primary" data-go="scan">${icon('qr')}Scan receiver's QR code</button>
      <button class="btn" data-go="connect">${icon('wifi')}Find nearby devices</button>
      <button class="btn danger" data-act="clearSel">Clear selection</button>`
    : `<div class="glass empty">No files selected</div><button class="btn primary" data-act="pick" data-arg="*/*">${icon('plus')}Choose files</button>`);
  },
  receive() {
    const r = S.receive;
    return head('Receive files', 'Every request needs your approval') + permCard() + (r ?
    `<div class="glass card center">${r.qr ? `<img class="qr" src="${esc(r.qr)}" alt="Pairing QR code">` : ''}
      <b>${esc(S.name)}</b><p class="sub">${S.ips.length ? S.ips.map(ip => esc(ip) + ':' + r.port).join('<br>') : 'No Wi-Fi or hotspot detected'}</p>
      <p class="note">Scan this code from the sending phone, or pick this device under Device connection.</p></div>
    <button class="btn danger" data-act="stopReceive">Stop receiving</button>`
    : `<div class="glass empty">This phone is not visible to others</div>
    <button class="btn primary" data-act="startReceive" ${S.storage ? '' : 'disabled'}>${icon('receive')}Start receiving</button>`);
  },
  scan() {
    const n = (S.selection || []).length;
    return head('QR scanner', 'Pair with the receiving phone', 'send') +
    `<div class="glass card center"><span class="ic" style="margin:14px auto;width:72px;height:72px;border-radius:22px">${icon('qr')}</span>
    <b>${n ? n + (n > 1 ? ' files ready' : ' file ready') : 'Choose files first'}</b>
    <p class="note">On the other phone open FILEDROP, tap Receive, then Start receiving.</p></div>` +
    (n ? `<button class="btn primary" data-act="scanQr">Open camera</button>` : `<button class="btn primary" data-go="send">Choose files</button>`);
  },
  connect() {
    const peers = S.peers || [];
    return head('Device connection', S.ips && S.ips.length ? 'This phone: ' + esc(S.ips.join(', ')) : 'Not on Wi-Fi or a hotspot', 'home') +
    `<div class="glass list">${peers.length ? peers.map((p, i) => `<button class="row" data-act="peer" data-arg="${i}"><span class="ic">${icon('phone')}</span>
      <span class="t"><b>${esc(p.name)}</b><small>${esc(p.host)}:${p.port}</small></span></button>`).join('')
      : `<div class="empty">${S.scanning ? 'Searching the local network...' : 'No devices found yet'}</div>`}</div>
    <button class="btn primary" data-act="find" ${S.scanning ? 'disabled' : ''}>${S.scanning ? 'Searching...' : 'Search for devices'}</button>
    <h2>No router? Stay offline</h2>
    <button class="btn" data-act="hotspot">${icon('wifi')}Turn on hotspot (one phone)</button>
    <button class="btn" data-act="wifi">${icon('wifi')}Join a Wi-Fi or hotspot (other phone)</button>
    <p class="note">Mobile data is not used. Both phones only need to be on the same local network.</p>
    <h2>Connect by address</h2>
    <input id="addr" placeholder="192.168.1.5:48556" inputmode="url" autocomplete="off">
    <button class="btn" data-act="manual">Connect</button>`;
  },
  progress() {
    const t = S.transfer;
    if (!t) return head('Transfer', null, 'home') + `<div class="glass empty">No active transfer</div>`;
    const s = t.state, pct = t.total ? Math.min(100, Math.floor(t.done * 100 / t.total)) : (s == 'COMPLETED' ? 100 : 0);
    const R = {COMPLETED:['ok','M36 61l17 17 32-35', t.sending ? 'Files sent successfully' : 'Files received successfully'],
      FAILED:['bad','M42 42l36 36M78 42L42 78','Transfer failed'], REJECTED:['bad','M42 42l36 36M78 42L42 78','Transfer declined'],
      CANCELLED:['warn','M38 60h44','Transfer cancelled']}[s];
    if (R) {
      const cls = animated === t.id ? 'still' : 'anim';
      return `<div class="page-result center"><svg class="result ${R[0]} ${cls}" viewBox="0 0 120 120"><circle class="ring" cx="60" cy="60" r="54"/><path class="mark" d="${R[1]}"/></svg>
      <h1>${R[2]}</h1><p class="sub">${s == 'COMPLETED' ? `${t.count} ${t.count > 1 ? 'files' : 'file'}, ${size(t.total)}${t.sending ? '' : '. Saved in the FILEDROP folder.'}` : esc(t.error || 'No further data was transferred.')}</p></div>
      ${s == 'FAILED' && t.sending ? '<button class="btn primary" data-act="retry">Retry (resumes where possible)</button>' : ''}
      ${s == 'COMPLETED' && !t.sending ? '<button class="btn primary" data-act="viewReceived">View received files</button>' : ''}
      <button class="btn" data-act="done">Done</button>${s == 'COMPLETED' ? sponsorCard() : ''}`;
    }
    if (s == 'CONNECTING' || s == 'WAITING') return head('Connecting', null) +
      `<div class="glass card center"><p class="sub">${s == 'WAITING' ? 'Waiting for the receiver to accept. Check that this code matches theirs:' : 'Reaching the other phone...'}</p>
      ${t.code ? `<div class="code">${esc(t.code)}</div>` : ''}</div><button class="btn danger" data-act="cancel">Cancel</button>`;
    return head(t.sending ? 'Sending' : 'Receiving', esc(t.file)) +
    `<div class="glass card center"><div class="pct">${pct}%</div><div class="bar"><i style="width:${pct}%"></i></div>
      <div class="stats"><div><b>${s == 'PAUSED' ? 'Paused' : size(t.speed) + '/s'}</b><small>Speed</small></div>
      <div><b>${size(Math.max(0, t.total - t.done))}</b><small>Remaining</small></div>
      <div><b>${s == 'PAUSED' || t.speed < 1 ? '--' : eta((t.total - t.done) / t.speed)}</b><small>Time left</small></div></div>
      <p class="note">${t.filesDone} of ${t.count} files complete</p></div>
    ${t.sending ? `<button class="btn" data-act="${s == 'PAUSED' ? 'resume' : 'pause'}">${s == 'PAUSED' ? 'Resume' : 'Pause'}</button>` : ''}
    <button class="btn danger" data-act="cancel">Cancel transfer</button>`;
  },
  history() {
    let h = []; try { h = JSON.parse(N.history()); } catch (e) {}
    return head('Transfer history', null, 'home') + (h.length ? `<div class="glass list">${h.map(x => `<div class="row"><span class="ic">${icon(x.sending ? 'send' : 'receive')}</span>
      <span class="t"><b>${esc((x.names || []).join(', ') || 'Files')}</b><small>${x.sending ? 'Sent' : 'Received'} · ${esc(x.state.toLowerCase())} · ${size(x.total)} · ${when(x.time)}${x.error ? '<br>' + esc(x.error) : ''}</small></span></div>`).join('')}</div>
      <button class="btn danger" data-act="clearHistory">Clear history</button>` : `<div class="glass empty">No transfers yet</div>`);
  },
  received() { return browser(S.receiveDir, 'Received files', true); },
  files() { return browser(fm.path || S.root, 'File manager', false); },
  settings() {
    return head('Settings') + `<h2 style="margin-top:0">Device name</h2>
    <input id="name" maxlength="40" value="${esc(S.name)}"><button class="btn" data-act="saveName">Save name</button>
    <p class="note">Shown to other phones. A new name applies the next time you start receiving.</p>
    <h2>Appearance</h2><div class="chips">${['dark','light'].map(x => `<button class="chip ${S.theme == x ? 'on' : ''}" data-act="theme" data-arg="${x}">${x == 'dark' ? 'Dark' : 'Light'}</button>`).join('')}</div>
    <h2>Storage</h2><div class="glass card">${S.storage ? 'File access allowed' : 'File access not allowed'}<p class="note" style="overflow-wrap:anywhere">Received files: ${esc(S.receiveDir)}</p></div>
    ${S.storage ? '' : '<button class="btn primary" data-act="grant">Allow file access</button>'}
    <h2>About</h2><div class="glass card">FILEDROP 1.2.0<p class="note">Transfers stay on your local network and are encrypted with AES-256-GCM.</p></div>`;
  }
};

function browser(path, title, flat) {
  if (!S.storage) return head(title, null, flat ? 'home' : null) + permCard();
  if (!fm.data || fm.asked !== path) { fm.asked = path; fm.data = JSON.parse(N.list(path)); }
  const sub = flat ? 'Saved in the FILEDROP folder' : esc(path.replace(S.root, 'Internal storage'));
  let top = `<header>${!flat && path !== S.root ? `<button class="icon-btn" data-act="up" aria-label="Up">${icon('back')}</button>` : ''}<div><h1>${title}</h1><p class="sub">${sub}</p></div></header>
    <input id="q" placeholder="Search this folder" value="${esc(fm.q)}" autocomplete="off">
    <div class="chips">${['All', ...Object.keys(CATS), 'Other'].map(c => `<button class="chip ${fm.cat == c ? 'on' : ''}" data-act="cat" data-arg="${c}">${c}</button>`).join('')}</div>
    <select id="sort">${[['name','Name'],['time','Newest first'],['size','Largest first']].map(o => `<option value="${o[0]}" ${fm.sort == o[0] ? 'selected' : ''}>${o[1]}</option>`).join('')}</select>
    <div id="rows" style="margin-top:12px">${rows()}</div>`;
  return top;
}
function visibleItems() {
  return (fm.data.items || []).filter(f => (!fm.q || f.name.toLowerCase().includes(fm.q.toLowerCase())) && (fm.cat == 'All' || (!f.dir && catOf(f.name) == fm.cat)))
    .sort((a, b) => (b.dir - a.dir) || (fm.sort == 'name' ? a.name.localeCompare(b.name) : b[fm.sort] - a[fm.sort]));
}
function rows() {
  if (fm.data.error) return `<div class="glass empty">${page == 'received' ? 'Nothing received yet' : esc(fm.data.error)}</div>`;
  const v = visibleItems();
  if (!v.length) return `<div class="glass empty">No files here</div>`;
  return `<div class="glass list">${v.slice(0, 500).map((f, i) => `<div class="row" data-act="openItem" data-arg="${i}"><span class="ic" ${!f.dir && catOf(f.name) == 'Photos' ? `data-file="${esc(f.path)}"` : ''}>${icon(f.dir ? 'folder' : catIcon(f.name))}</span>
    <span class="t"><b>${esc(f.name)}</b><small>${f.dir ? 'Folder' : size(f.size)} · ${when(f.time)}</small></span>
    <button class="icon-btn" data-act="menu" data-arg="${i}" aria-label="More">${icon('more')}</button></div>`).join('')}</div>`;
}

function loadThumbs() {
  document.querySelectorAll('[data-thumb],[data-file]').forEach(el => {
    if (el.querySelector('img')) return;
    const key = el.dataset.file || 'sel:' + el.dataset.thumb + ':' + S.selection[el.dataset.thumb].name;
    if (!thumbs.has(key)) {
      if (thumbs.size > 300) thumbs.clear();
      thumbs.set(key, el.dataset.file ? N.fileThumb(el.dataset.file) : N.thumb(+el.dataset.thumb));
    }
    const src = thumbs.get(key);
    if (src) { const im = new Image(); im.src = src; im.alt = ''; el.replaceChildren(im); }
  });
}

function render(force) {
  const html = views[page]();
  if (force || html !== lastHtml) {
    const a = document.activeElement;
    if (!force && a && (a.tagName == 'INPUT' || a.tagName == 'SELECT')) return;
    lastHtml = html;
    $('#view').innerHTML = force ? `<div class="page">${html}</div>` : `<div>${html}</div>`;
    loadThumbs();
    const t = S.transfer;
    if (page == 'progress' && t && ['COMPLETED','FAILED','REJECTED','CANCELLED'].includes(t.state) && animated !== t.id) {
      const id = t.id; setTimeout(() => { animated = id; }, 2600);
    }
  }
}
function go(p) {
  page = p;
  if (p == 'received' || p == 'files') fm = {path: p == 'files' ? fm.path : null, data:null, q:'', sort: p == 'received' ? 'time' : 'name', cat:'All'};
  const tabs = ['home','send','receive','files','settings'], parent = {scan:'send',connect:'send',progress:'home',history:'home',received:'files'}[p] || p;
  document.querySelectorAll('#dock button').forEach(b => b.classList.toggle('on', b.dataset.go == parent));
  $('#tube').style.transform = `translateX(${tabs.indexOf(parent) * 100}%)`;
  scrollTo(0, 0);
  render(true);
}

function toast(m) {
  const t = $('#toast'); t.textContent = m; t.hidden = false;
  clearTimeout(t._h); t._h = setTimeout(() => t.hidden = true, 3200);
}
let sheetKind = null, menuItem = null;
function sheet(kind, html) { sheetKind = kind; $('#sheet').innerHTML = html; $('#modal').hidden = false; }
function closeSheet() { sheetKind = null; $('#modal').hidden = true; }
function reload() { fm.data = null; render(true); }

const acts = {
  grant: () => N.grantStorage(),
  pick: m => N.pick(m),
  remove: i => { N.remove(+i); thumbs.clear(); },
  clearSel: () => { N.clearSelection(); thumbs.clear(); },
  scanQr: () => N.scanQr(),
  find: () => N.findDevices(),
  peer: i => { const p = S.peers[i]; if (!(S.selection || []).length) { toast('Choose files to send first'); go('send'); } else N.sendTo(p.host, p.port); },
  manual: () => {
    const m = $('#addr').value.trim().match(/^(\d+\.\d+\.\d+\.\d+)(?::(\d+))?$/);
    if (!m) return toast('Enter an address like 192.168.1.5:48556');
    document.activeElement.blur(); N.sendTo(m[1], +(m[2] || 48556));
  },
  sponsor: () => N.openSponsor(),
  hotspot: () => N.hotspotSettings(), wifi: () => N.wifiSettings(),
  startReceive: () => N.startReceive(), stopReceive: () => N.stopReceive(),
  accept: () => { N.decide(true); closeSheet(); }, decline: () => { N.decide(false); closeSheet(); },
  pause: () => N.pause(), resume: () => N.resume(), cancel: () => N.cancel(), retry: () => N.retry(),
  done: () => { N.dismiss(); go('home'); },
  viewReceived: () => { N.dismiss(); go('received'); },
  clearHistory: () => sheet('confirm', `<h3>Clear history?</h3><p>Your files are not affected.</p><button class="btn danger" data-act="clearHistoryYes">Clear history</button><button class="btn" data-act="close">Keep it</button>`),
  clearHistoryYes: () => { N.clearHistory(); closeSheet(); render(true); },
  saveName: () => { N.setName($('#name').value); document.activeElement.blur(); toast('Name saved'); },
  theme: t => { N.setTheme(t); },
  close: closeSheet,
  cat: c => { fm.cat = c; render(true); },
  up: () => { fm.path = fm.data.path.slice(0, fm.data.path.lastIndexOf('/')); fm.data = null; fm.q = ''; render(true); },
  openItem: i => {
    const f = visibleItems()[i];
    if (f.dir) { fm.path = f.path; fm.asked = null; fm.data = null; fm.q = ''; if (page == 'received') page = 'files'; render(true); }
    else { const e = N.open(f.path); if (e) toast(e); }
  },
  menu: i => {
    menuItem = visibleItems()[i];
    sheet('menu', `<h3>${esc(menuItem.name)}</h3>${menuItem.dir ? '' : '<button class="btn primary" data-act="openMenu">Open</button>'}
    <button class="btn" data-act="rename">Rename</button><button class="btn danger" data-act="del">Delete</button><button class="btn" data-act="close">Close</button>`);
  },
  openMenu: () => { closeSheet(); const e = N.open(menuItem.path); if (e) toast(e); },
  rename: () => sheet('rename', `<h3>Rename</h3><input id="newName" value="${esc(menuItem.name)}"><button class="btn primary" data-act="renameYes">Save</button><button class="btn" data-act="close">Cancel</button>`),
  renameYes: () => { const e = N.rename(menuItem.path, $('#newName').value); if (e) return toast(e); closeSheet(); reload(); },
  del: () => sheet('delete', `<h3>Delete ${esc(menuItem.name)}?</h3><p>${menuItem.dir ? 'The folder and everything inside it will be' : 'This file will be'} permanently deleted.</p><button class="btn danger" data-act="delYes">Delete</button><button class="btn" data-act="close">Cancel</button>`),
  delYes: () => { const e = N.del(menuItem.path); if (e) toast(e); closeSheet(); reload(); }
};

document.addEventListener('click', e => {
  const el = e.target.closest('[data-act],[data-go]');
  if (!el || el.disabled) return;
  if (el.dataset.go) { if (el.dataset.go == 'files') fm.path = null; go(el.dataset.go); }
  else { acts[el.dataset.act](el.dataset.arg); setTimeout(tick, 60); }
});
document.addEventListener('input', e => {
  if (e.target.id == 'q') { fm.q = e.target.value; $('#rows').innerHTML = rows(); loadThumbs(); }
});
document.addEventListener('change', e => {
  if (e.target.id == 'sort') { fm.sort = e.target.value; $('#rows').innerHTML = rows(); loadThumbs(); }
});
document.addEventListener('pointerdown', e => {
  const c = e.target.closest('.tilt'); if (!c) return;
  const r = c.getBoundingClientRect(), x = (e.clientX - r.left) / r.width - .5, y = (e.clientY - r.top) / r.height - .5;
  c.style.transform = `perspective(700px) rotateX(${-y * 7}deg) rotateY(${x * 7}deg) scale(.985)`;
  const up = () => { c.style.transform = ''; removeEventListener('pointerup', up); removeEventListener('pointercancel', up); };
  addEventListener('pointerup', up); addEventListener('pointercancel', up);
});

window.handleBack = () => {
  if (sheetKind == 'approve') { acts.decline(); return true; }
  if (sheetKind) { closeSheet(); return true; }
  if (page == 'files' && fm.data && fm.data.path && fm.data.path !== S.root) { acts.up(); return true; }
  if (page != 'home') { go('home'); return true; }
  return false;
};

function tick() {
  let next; try { next = JSON.parse(N.state()); } catch (e) { return; }
  if (!next.theme) return;
  const first = !S.theme, hadStorage = S.storage;
  if (S.theme !== next.theme) { document.documentElement.dataset.theme = next.theme; N.setTheme(next.theme); }
  S = next;
  if (msgId !== null && S.messageId !== msgId) toast(S.message);
  msgId = S.messageId;
  if (hadStorage !== S.storage) fm.data = null;
  if (first) { clearTimeout(shimmerTimer); $('#shimmer').hidden = true; $('#dock').hidden = false; go('home'); return; }
  const t = S.transfer;
  if (t && t.id !== lastTransfer) { lastTransfer = t.id; animated = null; go('progress'); }
  const p = S.pending;
  if (p && sheetKind != 'approve') {
    sheet('approve', `<h3>${esc(p.peer)} wants to send you ${p.count} ${p.count > 1 ? 'files' : 'file'}</h3>
      <p>${size(p.total)} · ${p.qr ? 'Paired with your QR code' : 'Unknown device'}<br>${p.names.map(esc).join('<br>')}${p.count > p.names.length ? '<br>and ' + (p.count - p.names.length) + ' more' : ''}</p>
      <div class="center" style="margin-top:14px"><p>Accept only if the sender shows this code</p><div class="code">${esc(p.code)}</div></div>
      <button class="btn primary" data-act="accept">Accept</button><button class="btn danger" data-act="decline">Decline</button>`);
  } else if (!p && sheetKind == 'approve') closeSheet();
  render(false);
}
const shimmerTimer = setTimeout(() => { $('#shimmer').hidden = false; }, 150);
document.querySelectorAll('[data-icon]').forEach(b => b.insertAdjacentHTML('afterbegin', icon(b.dataset.icon)));
tick();
setInterval(tick, 400);
