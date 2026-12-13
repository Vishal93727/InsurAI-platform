'use strict';

/* ClaimFlow slice UI. No framework, no innerHTML: every value from the server goes in as text, so a document that
   contains markup or instructions can never run as script. */

const $ = (sel, root) => (root || document).querySelector(sel);
const mem = {};
const store = {
  get(k) { try { return sessionStorage.getItem(k); } catch (e) { return mem[k] || null; } },
  set(k, v) { try { sessionStorage.setItem(k, v); } catch (e) { mem[k] = v; } },
  del(k) { try { sessionStorage.removeItem(k); } catch (e) { delete mem[k]; } },
};
const S = { token: store.get('token'), user: null, unread: 0 };

function h(tag, attrs, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (['checked', 'selected', 'disabled', 'value', 'hidden', 'open'].includes(k)) e[k] = v;
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const c of kids.flat(Infinity)) {
    if (c === null || c === undefined || c === false) continue;
    e.append(c.nodeType ? c : document.createTextNode(String(c)));
  }
  return e;
}

function inr(minor) {
  if (minor === null || minor === undefined) return '-';
  const neg = minor < 0;
  const rupees = Math.floor(Math.abs(minor) / 100);
  const paise = Math.abs(minor) % 100;
  let s = String(rupees);
  if (s.length > 3) {
    const last3 = s.slice(-3);
    const rest = s.slice(0, -3).replace(/\B(?=(\d{2})+(?!\d))/g, ',');
    s = rest + ',' + last3;
  }
  return (neg ? '-' : '') + '₹' + s + (paise ? '.' + String(paise).padStart(2, '0') : '');
}
function when(iso) {
  if (!iso) return '-';
  const d = new Date(iso);
  return d.toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
}
function day(iso) { return iso ? String(iso).slice(0, 10) : '-'; }
function rupeesText(minor) { return minor === null || minor === undefined ? '' : (minor % 100 === 0 ? String(minor / 100) : (minor / 100).toFixed(2)); }
const STATUS = {
  FNOL: 'Received', TRIAGE: 'Triage', ASSESSMENT: 'In assessment', INVESTIGATION: 'Investigation',
  NEEDS_INFORMATION: 'Waiting for claimant', APPROVED: 'Approved', STP_APPROVED: 'Auto-approved', REJECTED: 'Rejected', SETTLED: 'Settled',
};
const ROLE = { POLICYHOLDER: 'Policyholder', HOSPITAL: 'Hospital desk', CLAIMS_OFFICER: 'Claims officer', FRAUD_INVESTIGATOR: 'Fraud investigator', ADMIN: 'Administrator' };

function toast(msg, bad) {
  const t = h('div', { class: 'toast' + (bad ? ' bad' : ''), role: bad ? 'alert' : 'status' }, msg);
  $('#toasts').append(t);
  setTimeout(() => t.remove(), bad ? 7000 : 3500);
}

async function api(method, path, body, raw) {
  const headers = {};
  if (S.token) headers.Authorization = 'Bearer ' + S.token;
  let payload;
  if (raw) { payload = raw.bytes; headers['Content-Type'] = raw.type; headers['X-File-Name'] = raw.name; }
  else if (body !== undefined) { payload = JSON.stringify(body); headers['Content-Type'] = 'application/json'; }
  let res;
  try { res = await fetch('/api' + path, { method, headers, body: payload }); }
  catch (e) { throw new Error('We could not reach the server. Check your connection and try again.'); }
  if (res.headers.get('content-type') && res.headers.get('content-type').includes('application/json')) {
    const data = await res.json();
    if (!res.ok) {
      if (res.status === 401 && S.token) { signOutLocal(); }
      const err = new Error((data.error && data.error.message) || 'request failed');
      err.code = data.error && data.error.code; err.status = res.status;
      throw err;
    }
    return data;
  }
  if (!res.ok) throw new Error('request failed');
  return res;
}

function signOutLocal() { S.token = null; S.user = null; store.del('token'); chat.log = []; chat.opened = false; chat.buttons = []; location.hash = '#/login'; }

async function act(fn, okMsg) {
  try { const r = await fn(); if (okMsg) toast(okMsg); return r; }
  catch (e) { toast(e.message, true); return null; }
}

/* ------------------------------------------------------------------------------------------------ chrome */

function paintBar() {
  const bar = $('#bar');
  bar.replaceChildren();
  if (!S.user) { bar.hidden = true; return; }
  bar.hidden = false;
  const r = S.user.role;
  const links = S.user.hospital ? [['#/cashless', 'Cashless requests']] : r === 'POLICYHOLDER'
    ? [['#/assistant', 'Assistant'], ['#/claims', 'My claims'], ['#/claims/new', 'Claim by form']].concat(S.user.hr ? [['#/hr', 'Members (HR)']] : []).concat([['#/settings', 'Contact settings']])
    : [['#/queue', 'Claims queue'], ['#/cashless', 'Cashless']].concat(r === 'ADMIN' ? [['#/dashboard', 'Dashboard'], ['#/rules', 'Rules'], ['#/users', 'Users'], ['#/audit', 'Audit log']] : [['#/dashboard', 'Dashboard']]);
  const cur = location.hash;
  bar.append(
    h('a', { class: 'brand', href: '#/' }, 'Claim', h('span', null, 'Flow')),
    h('nav', { class: 'nav', 'aria-label': 'Main' }, links.map(([href, label]) =>
      h('a', { href, 'aria-current': cur === href ? 'page' : null }, label))),
    h('div', { class: 'who' },
      h('a', { href: '#/notifications', id: 'bell' }, 'Notifications', S.unread ? h('span', { class: 'badge-n' }, S.unread) : null),
      h('span', null, S.user.name, ' · ', h('span', { class: 'muted' }, S.user.hospital ? ROLE.HOSPITAL : ROLE[r])),
      h('button', { id: 'signout', onclick: async () => { await act(() => api('POST', '/auth/logout')); signOutLocal(); } }, 'Sign out')));
}
async function refreshUnread() {
  try { const n = await api('GET', '/notifications'); S.unread = n.items.filter(x => !x.read).length; } catch (e) { /* ignore */ }
}

function view(...nodes) { const m = $('#main'); m.replaceChildren(...nodes.flat(Infinity).filter(n => n !== null && n !== undefined && n !== false)); window.scrollTo(0, 0); }
function pill(text, cls) { return h('span', { class: 'pill ' + (cls || '') }, text); }
function band(b) { return pill(b, b); }
function kv(label, value) { return h('div', { class: 'kv' }, h('b', null, label), value === null || value === undefined || value === '' ? '-' : value); }

/* ------------------------------------------------------------------------------------------------ router */

/* Routes run one at a time and the last hash wins, so a slow page can never paint over the page you moved to. */
let routing = false;
let routeAgain = false;
async function route() {
  if (routing) { routeAgain = true; return; }
  routing = true;
  try {
    do { routeAgain = false; await doRoute(); } while (routeAgain);
  } finally { routing = false; }
}

let pollTimer = null;
async function doRoute() {
  const hash = location.hash || '#/';
  clearInterval(pollTimer);
  if (!S.token) { return loginView(); }
  if (!S.user) {
    try { S.user = await api('GET', '/me'); } catch (e) { return loginView(); }
  }
  await refreshUnread();
  paintBar();
  const parts = hash.replace(/^#\/?/, '').split('/').filter(Boolean);
  const r = S.user.role;
  const staff = r !== 'POLICYHOLDER';
  try {
    if (parts.length === 0) { location.hash = S.user.hospital ? '#/cashless' : staff ? '#/queue' : '#/assistant'; return; }
    if (S.user.hospital) { return parts[0] === 'cashless' ? await deskView() : parts[0] === 'notifications' ? await notificationsView() : view(h('div', { class: 'card' }, h('h1', null, 'Page not found'), h('p', null, 'That page does not exist for your role.'))); }
    if (!staff && parts[0] === 'assistant') return await assistantView();
    if (!staff && S.user.hr && parts[0] === 'hr') return await hrView();
    if (parts[0] === 'notifications') return await notificationsView();
    if (!staff && parts[0] === 'claims' && parts.length === 1) return await myClaimsView();
    if (!staff && parts[0] === 'claims' && parts[1] === 'new') return newClaimView();
    if (!staff && parts[0] === 'claims') return await claimantClaimView(parts[1]);
    if (staff && parts[0] === 'queue') return await queueView();
    if (staff && r !== 'FRAUD_INVESTIGATOR' && parts[0] === 'cashless') return await cashlessQueueView();
    if (!staff && parts[0] === 'settings') return await settingsView();
    if (staff && parts[0] === 'review') return await reviewView(parts[1]);
    if (staff && parts[0] === 'dashboard') return await dashboardView();
    if (r === 'ADMIN' && parts[0] === 'rules') return await rulesView();
    if (r === 'ADMIN' && parts[0] === 'users') return await usersView();
    if (r === 'ADMIN' && parts[0] === 'audit') return await auditView();
    view(h('div', { class: 'card' }, h('h1', null, 'Page not found'), h('p', null, 'That page does not exist for your role.')));
  } catch (e) {
    view(h('div', { class: 'card' }, h('h1', null, 'Something went wrong'), h('p', { class: 'banner bad' }, e.message)));
  }
}
window.addEventListener('hashchange', route);

/* ------------------------------------------------------------------------------------------------ sign in */

function loginView() {
  paintBar();
  let mode = 'login';
  const box = h('div', { class: 'card auth' });
  const demo = [['rahul@acme-corp.test', 'Policyholder'], ['officer@claimflow.test', 'Claims officer'], ['investigator@claimflow.test', 'Investigator'], ['admin@claimflow.test', 'Administrator']];
  function draw() {
    const email = h('input', { id: 'email', type: 'email', autocomplete: 'username', required: true });
    const password = h('input', { id: 'password', type: 'password', autocomplete: mode === 'login' ? 'current-password' : 'new-password', required: true });
    const name = h('input', { id: 'name', type: 'text', autocomplete: 'name' });
    const code = h('input', { id: 'code', type: 'text', autocomplete: 'one-time-code', placeholder: 'e.g. K7QM4-TXD9H', spellcheck: false });
    const msg = h('div', { id: 'auth-msg', role: 'alert' });
    const submit = async (ev) => {
      ev.preventDefault();
      msg.replaceChildren();
      try {
        const body = mode === 'login' ? { email: email.value, password: password.value }
          : mode === 'activate' ? { email: email.value, code: code.value, password: password.value }
          : { email: email.value, password: password.value, name: name.value };
        const r = await api('POST', mode === 'login' ? '/auth/login' : mode === 'activate' ? '/auth/activate' : '/auth/register', body);
        S.token = r.token; store.set('token', r.token); S.user = r.user;
        location.hash = '#/'; route();
      } catch (e) { msg.replaceChildren(h('div', { class: 'banner bad' }, e.message)); }
    };
    box.replaceChildren(
      h('h1', null, 'Claim', h('span', { class: 'muted' }, 'Flow')),
      h('p', { class: 'muted' }, 'Health insurance claims, prepared by AI and decided by people.'),
      h('div', { class: 'tabs', role: 'tablist' },
        h('button', { role: 'tab', id: 'tab-login', 'aria-selected': String(mode === 'login'), onclick: () => { mode = 'login'; draw(); } }, 'Sign in'),
        h('button', { role: 'tab', id: 'tab-register', 'aria-selected': String(mode === 'register'), onclick: () => { mode = 'register'; draw(); } }, 'Create account'),
        h('button', { role: 'tab', id: 'tab-activate', 'aria-selected': String(mode === 'activate'), onclick: () => { mode = 'activate'; draw(); } }, 'I have an invitation')),
      h('form', { onsubmit: submit },
        mode === 'register' ? h('div', { class: 'field' }, h('label', { for: 'name' }, 'Your name'), name) : null,
        h('div', { class: 'field' }, h('label', { for: 'email' }, 'E-mail'), email),
        mode === 'activate' ? h('div', { class: 'field' }, h('label', { for: 'code' }, 'Invitation code from your HR team'), code) : null,
        h('div', { class: 'field' }, h('label', { for: 'password' }, mode === 'activate' ? 'Choose a password' : 'Password'), password,
          mode !== 'login' ? h('div', { class: 'hint' }, 'At least 12 characters, with no common words and not your e-mail.') : null),
        msg,
        h('button', { class: 'primary', id: 'go', type: 'submit' }, mode === 'login' ? 'Sign in' : mode === 'activate' ? 'Activate my account' : 'Create my account')),
      mode === 'login' ? h('div', { class: 'stack' },
        h('p', { class: 'small muted' }, 'Demo accounts (password Demo-pass-2026!):'),
        h('div', { class: 'demo' }, demo.map(([em, label]) => h('button', { type: 'button', onclick: () => { email.value = em; password.value = 'Demo-pass-2026!'; } }, label)))) : null);
    email.focus();
  }
  draw();
  view(box);
}

/* ------------------------------------------------------------------------------------------------ assistant */

const chat = { log: [], opened: false, buttons: [], upload: false };

function addBot(msgs) {
  for (const m of msgs) {
    if (m.text) chat.log.push({ who: 'bot', text: m.text });
  }
  const last = msgs.length ? msgs[msgs.length - 1] : null;
  const anyUpload = msgs.some(m => m.upload);
  chat.buttons = msgs.length ? msgs.flatMap(m => m.buttons).slice(-5) : chat.buttons;
  if (msgs.length) chat.upload = anyUpload;
  return last;
}

async function assistantView() {
  const logEl = h('div', { class: 'chat-log', id: 'chat-log', role: 'log', 'aria-live': 'polite', 'aria-label': 'Conversation with the assistant' });
  const quick = h('div', { class: 'chat-quick', id: 'chat-quick' });
  const input = h('input', { id: 'chat-input', type: 'text', autocomplete: 'off', maxlength: '1000', placeholder: 'Type a message', 'aria-label': 'Your message' });
  const file = h('input', { id: 'chat-file', type: 'file', hidden: true, accept: '.pdf,.png,.jpg,.jpeg,.txt,application/pdf,image/png,image/jpeg,text/plain' });
  const attach = h('button', { type: 'button', id: 'chat-attach', 'aria-label': 'Attach a document', onclick: () => file.click() }, '📎 Attach');

  function paint() {
    logEl.replaceChildren(...chat.log.map(m => h('div', { class: 'bubble ' + m.who }, m.text)));
    quick.replaceChildren(...chat.buttons.map(b => h('button', { type: 'button', class: 'chip', onclick: () => send(b.send, b.label) }, b.label)));
    attach.classList.toggle('hint', !!chat.upload);
    logEl.scrollTop = logEl.scrollHeight;
  }
  async function turn(call) {
    chat.buttons = [];
    const thinking = h('div', { class: 'bubble bot muted', id: 'thinking' }, '…');
    logEl.append(thinking); logEl.scrollTop = logEl.scrollHeight;
    try {
      const r = await call();
      addBot(r.messages);
    } catch (e) {
      chat.log.push({ who: 'bot', text: 'Sorry, that did not go through. ' + e.message });
    }
    paint();
  }
  async function send(text, label) {
    if (!text.trim()) return;
    chat.log.push({ who: 'me', text: label || text });
    input.value = '';
    await turn(() => api('POST', '/chat', { message: text }));
  }
  file.addEventListener('change', async () => {
    const f = file.files[0];
    if (!f) return;
    chat.log.push({ who: 'me', text: '📎 ' + f.name });
    file.value = '';
    const bytes = await f.arrayBuffer();
    await turn(() => api('POST', '/chat/upload', undefined, { bytes, type: guessType(f), name: f.name }));
  });

  view(h('div', { class: 'chat-wrap' },
    h('div', { class: 'row between' }, h('h1', null, 'Claim assistant'), h('a', { href: '#/claims' }, 'See all my claims')),
    h('p', { class: 'muted small' }, 'I help you make a claim and keep you informed. I am software: a claims officer reads and decides every claim.'),
    h('div', { class: 'card chat' }, logEl, quick,
      h('form', { class: 'chat-form', onsubmit: (e) => { e.preventDefault(); send(input.value); } }, attach, file, input,
        h('button', { class: 'primary', type: 'submit', id: 'chat-send' }, 'Send')))));
  if (!chat.opened) {
    chat.opened = true;
    await turn(() => api('POST', '/chat', { event: 'open' }));
  } else { paint(); }
  input.focus();
  pollTimer = setInterval(async () => {
    try {
      const r = await api('POST', '/chat', { event: 'poll' });
      if (r.messages.length) { chat.log.push(...r.messages.filter(m => m.text).map(m => ({ who: 'bot', text: m.text }))); paint(); }
    } catch (e) { /* the next tick will try again */ }
  }, 10000);
}

/* ------------------------------------------------------------------------------------------------ claimant */

async function myClaimsView() {
  const r = await api('GET', '/claims');
  const pa = await api('GET', '/mypreauth');
  const p = S.user.policy;
  view(
    h('div', { class: 'row between' }, h('h1', null, 'My claims'), h('a', { class: 'btn primary', href: '#/claims/new' }, 'Start a new claim')),
    h('div', { class: 'card' }, h('h2', null, 'Your cover'),
      h('div', { class: 'fields' }, kv('Policy', p.number), kv('Plan', p.employer), kv('Cover starts', p.start),
        kv('Sum insured', inr(p.sumInsuredMinor)), kv('Deductible per claim', inr(p.deductibleMinor)))),
    pa.items.length ? h('div', { class: 'card', id: 'my-cashless' }, h('h2', null, 'Cashless treatment'),
      pa.items.map(x => h('p', null, h('b', null, x.number), ' · ' + x.hospital + ' · ' + x.procedure + ': ' + x.status + (x.approvedMinor != null ? ' (up to ' + inr(x.approvedMinor) + ')' : '') + (x.reason ? '. Reason: ' + x.reason : '')))) : null,
    h('div', { class: 'card' },
      r.items.length === 0 ? h('div', { class: 'empty' }, 'You have not made a claim yet.') :
        h('div', { class: 'table-wrap' }, h('table', null,
          h('thead', null, h('tr', null, ['Claim', 'Hospital', 'Amount claimed', 'Status', 'Started'].map(x => h('th', null, x)))),
          h('tbody', null, r.items.map(c => h('tr', { class: 'click', onclick: () => { location.hash = '#/claims/' + c.id; } },
            h('td', null, h('a', { href: '#/claims/' + c.id }, c.number)), h('td', null, c.hospital),
            h('td', { class: 'num' }, inr(c.claimedMinor)), h('td', null, pill(c.status, 'info')), h('td', null, when(c.createdAt))))))))
  );
}

function newClaimView() {
  const f = {
    hospital: h('input', { id: 'hospital', required: true }),
    date: h('input', { id: 'date', type: 'date', required: true }),
    amount: h('input', { id: 'amount', inputmode: 'decimal', required: true, placeholder: 'e.g. 45,000' }),
    desc: h('textarea', { id: 'desc' }),
  };
  const msg = h('div', { role: 'alert' });
  view(h('div', { class: 'card', style: null },
    h('h1', null, 'Start a new claim'),
    h('p', { class: 'muted' }, 'Tell us about the hospital stay. Next you will add your documents, and we will check them before you submit.'),
    h('form', {
      onsubmit: async (ev) => {
        ev.preventDefault(); msg.replaceChildren();
        const go = ev.target.querySelector('#create');
        if (go.disabled) return;
        go.disabled = true;
        try {
          const c = await api('POST', '/claims', { hospital: f.hospital.value, treatmentDate: f.date.value, claimedRupees: f.amount.value, description: f.desc.value });
          location.hash = '#/claims/' + c.id;
        } catch (e) { go.disabled = false; msg.replaceChildren(h('div', { class: 'banner bad' }, e.message)); }
      },
    },
    h('div', { class: 'field' }, h('label', { for: 'hospital' }, 'Hospital name'), f.hospital),
    h('div', { class: 'field' }, h('label', { for: 'date' }, 'Admission date'), f.date),
    h('div', { class: 'field' }, h('label', { for: 'amount' }, 'Amount you are claiming (₹)'), f.amount),
    h('div', { class: 'field' }, h('label', { for: 'desc' }, 'What was the treatment for? (optional)'), f.desc),
    msg, h('button', { class: 'primary', id: 'create', type: 'submit' }, 'Continue to documents'))));
}

function guessType(file) {
  if (file.type) return file.type;
  const n = file.name.toLowerCase();
  if (n.endsWith('.pdf')) return 'application/pdf';
  if (n.endsWith('.png')) return 'image/png';
  if (n.endsWith('.jpg') || n.endsWith('.jpeg')) return 'image/jpeg';
  if (n.endsWith('.txt')) return 'text/plain';
  return 'application/octet-stream';
}

function docFieldsView(d) {
  if (!d.fields) return h('p', { class: 'muted small' }, 'We could not read this file automatically. A person will look at it.');
  const f = d.fields;
  return h('div', { class: 'fields' }, kv('Hospital', f.hospitalName), kv('Invoice no.', f.invoiceNumber), kv('Date', f.billDate),
    kv('Total', f.totalAmountMinor === null ? null : inr(f.totalAmountMinor)), kv('Patient', f.patientName));
}

async function openDocument(claimId, docId) {
  try {
    const res = await api('GET', '/claims/' + claimId + '/documents/' + docId);
    const blob = await res.blob();
    window.open(URL.createObjectURL(blob), '_blank', 'noopener');
  } catch (e) { toast(e.message, true); }
}

async function claimantClaimView(id) {
  const c = await api('GET', '/claims/' + id);
  const msg = h('div', { id: 'claim-msg', role: 'alert' });
  const fileInput = h('input', { id: 'file', type: 'file', accept: '.pdf,.png,.jpg,.jpeg,.txt,application/pdf,image/png,image/jpeg,text/plain' });
  const canAdd = !c.submitted || c.waiting;
  const open = c.infoRequests.filter(x => x.open);
  const reload = () => route();
  view(
    h('div', { class: 'row between' },
      h('div', null, h('h1', null, c.number), h('div', { class: 'muted' }, c.hospital, ' · admitted ', c.treatmentDate, ' · claimed ', inr(c.claimedMinor))),
      pill(c.status, 'info')),
    c.submitted ? h('div', { class: 'card' },
      h('ol', { class: 'tracker', 'aria-label': 'Claim progress' }, c.stages.map((s, i) =>
        h('li', { class: i < c.stageIndex ? 'done' : (i === c.stageIndex ? 'current' : null), 'aria-current': i === c.stageIndex ? 'step' : null }, s))),
      h('p', { id: 'next-step' }, c.nextStep),
      c.approvedMinor ? h('p', null, h('b', null, 'Approved amount: ', inr(c.approvedMinor))) : null) : null,
    open.map(q => h('div', { class: 'card', id: 'info-card' },
      h('h2', null, 'We need something from you'), h('p', { class: 'banner info' }, q.message),
      (() => {
        const ans = h('textarea', { id: 'answer' });
        return h('div', null, h('div', { class: 'field' }, h('label', { for: 'answer' }, 'Your answer'), ans),
          h('button', { class: 'primary', id: 'send-answer', onclick: async () => { if (await act(() => api('POST', '/claims/' + id + '/info', { answer: ans.value }), 'Sent. Thank you.')) reload(); } }, 'Send answer'));
      })())),
    c.letter ? h('div', { class: 'card' }, h('h2', null, 'Our letter to you'), h('div', { class: 'letter', id: 'letter' }, c.letter.text)) : null,
    h('div', { class: 'card' },
      h('h2', null, 'Documents'),
      h('p', { class: 'muted small' }, 'We need your hospital bill and your discharge summary. PDF, PNG or JPEG, up to 5 MB each.'),
      h('ul', { class: 'checklist', id: 'checklist' }, c.checklist.map(x =>
        h('li', null, h('span', { class: 'tick' + (x.present ? ' on' : ''), 'aria-hidden': 'true' }, x.present ? '✓' : ''),
          h('span', null, x.label, ' ', x.present ? h('span', { class: 'muted small' }, '(' + x.fileName + ')') : h('span', { class: 'muted small' }, '(missing)'))))),
      c.documents.map(d => h('div', { class: 'doc' },
        h('div', { class: 'row between' }, h('b', null, d.fileName), h('span', null, pill(d.typeLabel, d.readable ? 'info' : 'bad'), ' ',
          h('button', { class: 'ghost', onclick: () => openDocument(id, d.id) }, 'Open'))),
        docFieldsView(d),
        null)),
      canAdd ? h('div', { class: 'stack' },
        h('div', { class: 'field' }, h('label', { for: 'file' }, 'Add a document'), fileInput),
        h('button', { id: 'upload', onclick: async () => {
          const f = fileInput.files[0];
          if (!f) { toast('Choose a file first', true); return; }
          const bytes = await f.arrayBuffer();
          const r = await act(() => api('POST', '/claims/' + id + '/documents', undefined, { bytes, type: guessType(f), name: f.name }), 'Document added');
          if (r) reload();
        } }, 'Upload'),
        !c.submitted ? h('div', null, msg, h('button', { class: 'primary', id: 'submit', onclick: async () => {
          msg.replaceChildren();
          try { await api('POST', '/claims/' + id + '/submit'); toast('Claim submitted'); reload(); }
          catch (e) { msg.replaceChildren(h('div', { class: 'banner warn', id: 'submit-refused' }, e.message)); }
        } }, 'Submit my claim')) : null) : null),
    h('div', { class: 'card' }, h('h2', null, 'What has happened so far'),
      c.timeline.length === 0 ? h('p', { class: 'muted' }, 'Nothing yet. Submit your claim to start.') :
        h('ul', { class: 'timeline' }, c.timeline.map(t => h('li', null, h('time', null, when(t.at)), t.text))))
  );
}

async function notificationsView() {
  const r = await api('GET', '/notifications');
  await api('POST', '/notifications/read');
  S.unread = 0; paintBar();
  const staff = S.user.role !== 'POLICYHOLDER';
  view(h('h1', null, 'Notifications'), h('div', { class: 'card' },
    r.items.length === 0 ? h('div', { class: 'empty' }, 'No notifications yet.') :
      h('ul', { class: 'timeline' }, r.items.map(n => h('li', null, h('time', null, when(n.at)), n.text, ' ',
        n.claim ? h('a', { href: '#/' + (staff ? 'queue' : 'claims') }, 'Open ' + (staff ? 'queue' : 'my claims')) : null)))));
}

/* ------------------------------------------------------------------------------------------------ staff: queue */

async function queueView() {
  const scope = store.get('scope') || 'open';
  const r = await api('GET', '/queue?scope=' + scope);
  const staffRole = S.user.role;
  view(
    h('div', { class: 'row between' }, h('h1', null, staffRole === 'FRAUD_INVESTIGATOR' ? 'Investigations' : 'Claims queue'),
      h('div', { class: 'row' }, h('label', { for: 'scope', class: 'small' }, 'Show'),
        h('select', { id: 'scope', onchange: (e) => { store.set('scope', e.target.value); route(); } },
          h('option', { value: 'open', selected: scope === 'open' }, 'Needs work'), h('option', { value: 'all', selected: scope === 'all' }, 'Everything')))),
    h('div', { class: 'card' }, r.items.length === 0 ? h('div', { class: 'empty', id: 'queue-empty' }, 'Nothing waiting. Submitted claims appear here, sorted by risk and age.') :
      h('div', { class: 'table-wrap' }, h('table', { id: 'queue' },
        h('thead', null, h('tr', null, ['Claim', 'Claimant', 'Hospital', 'Claimed', 'Status', 'Risk', 'Due', 'With'].map(x => h('th', null, x)))),
        h('tbody', null, r.items.map(c => h('tr', { class: 'click', onclick: () => { location.hash = '#/review/' + c.id; } },
          h('td', null, h('a', { href: '#/review/' + c.id }, c.number)), h('td', null, c.claimant), h('td', null, c.hospital),
          h('td', { class: 'num' }, inr(c.claimedMinor)),
          h('td', null, pill(STATUS[c.status] || c.status, 'info'), c.pendingManager ? [' ', pill('needs manager', 'MEDIUM')] : null, c.actionRequired ? [' ', pill('action required', 'bad')] : null),
          h('td', null, band(c.band), ' ', h('span', { class: 'muted small' }, c.score)),
          h('td', null, day(c.dueAt), c.breached ? [' ', pill('late', 'bad')] : null),
          h('td', { class: 'small' }, (c.status === 'INVESTIGATION' ? c.assignedInvestigator : c.assignedOfficer) || '-'))))))));
}

/* ------------------------------------------------------------------------------------------------ staff: review */

function highlight(text, needles) {
  const lower = text.toLowerCase();
  const ranges = [];
  for (const n of needles) {
    if (!n || String(n).length < 2) continue;
    const i = lower.indexOf(String(n).toLowerCase());
    if (i >= 0) ranges.push([i, i + String(n).length]);
  }
  ranges.sort((a, b) => a[0] - b[0]);
  const merged = [];
  for (const r of ranges) {
    if (merged.length && r[0] <= merged[merged.length - 1][1]) merged[merged.length - 1][1] = Math.max(merged[merged.length - 1][1], r[1]);
    else merged.push(r.slice());
  }
  const out = [];
  let pos = 0;
  for (const [a, b] of merged) { out.push(text.slice(pos, a), h('mark', null, text.slice(a, b))); pos = b; }
  out.push(text.slice(pos));
  return out;
}
function amountNeedles(minor) {
  if (minor === null || minor === undefined) return [];
  const rupees = Math.floor(minor / 100);
  const west = String(rupees).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  const indian = inr(rupees * 100).replace('₹', '');
  return [west + '.00', indian + '.00', west, indian, String(rupees)];
}
function dateNeedles(iso) {
  if (!iso) return [];
  const [y, m, d] = iso.split('-');
  return [iso, d + '/' + m + '/' + y, d + '-' + m + '-' + y];
}

const DOC_TYPES = ['MEDICAL_BILL', 'DISCHARGE_SUMMARY', 'PRESCRIPTION', 'DIAGNOSTIC_REPORT', 'CLAIM_FORM', 'OTHER'];

function docReview(c, d, canVerify) {
  const f = d.fields || {};
  const needles = [f.hospitalName, f.invoiceNumber, f.patientName].concat(amountNeedles(f.totalAmountMinor), dateNeedles(f.billDate));
  const inputs = {
    type: h('select', { id: 'f-type-' + d.id }, DOC_TYPES.map(t => h('option', { value: t, selected: t === d.type }, t.replace('_', ' ').toLowerCase()))),
    hospitalName: h('input', { id: 'f-hospital-' + d.id, value: f.hospitalName || '' }),
    invoiceNumber: h('input', { id: 'f-invoice-' + d.id, value: f.invoiceNumber || '' }),
    billDate: h('input', { id: 'f-date-' + d.id, value: f.billDate || '', placeholder: 'YYYY-MM-DD' }),
    totalAmount: h('input', { id: 'f-amount-' + d.id, value: rupeesText(f.totalAmountMinor), placeholder: 'rupees' }),
    patientName: h('input', { id: 'f-patient-' + d.id, value: f.patientName || '' }),
  };
  const guard = d.guardFindings || [];
  return h('div', { class: 'doc', 'data-doc': d.fileName },
    h('div', { class: 'row between' },
      h('div', null, h('b', null, d.fileName), ' ', pill(d.typeLabel, d.readable ? 'info' : 'bad'), ' ', d.verified ? pill('verified by ' + d.verifiedBy, 'ok') : pill('machine-read, not yet verified', 'MEDIUM')),
      h('button', { class: 'ghost', onclick: () => openDocument(c.id, d.id) }, 'Open original')),
    h('div', { class: 'small muted mono' }, 'sha256 ' + d.sha256.slice(0, 16) + '… · uploaded ' + when(d.at) + (d.source ? ' · read by ' + d.source : '')),
    guard.length ? h('div', { class: 'banner bad', role: 'alert' }, h('b', null, 'Instruction-like text found in this document. '), 'It was treated as data and ignored: ', guard.join(' · ')) : null,
    (d.warnings || []).length ? h('div', { class: 'banner warn' }, d.warnings.join(' · ')) : null,
    d.readable ? (canVerify
      ? h('div', null, h('div', { class: 'fields' },
        h('div', null, h('label', { for: inputs.type.id }, 'Type'), inputs.type),
        h('div', null, h('label', { for: inputs.hospitalName.id }, 'Hospital'), inputs.hospitalName),
        h('div', null, h('label', { for: inputs.invoiceNumber.id }, 'Invoice no.'), inputs.invoiceNumber),
        h('div', null, h('label', { for: inputs.billDate.id }, 'Bill date'), inputs.billDate),
        h('div', null, h('label', { for: inputs.totalAmount.id }, 'Total (₹)'), inputs.totalAmount),
        h('div', null, h('label', { for: inputs.patientName.id }, 'Patient'), inputs.patientName)),
      h('button', { class: 'primary', 'data-verify': d.fileName, onclick: async () => {
        const fields = { type: inputs.type.value, hospitalName: inputs.hospitalName.value, invoiceNumber: inputs.invoiceNumber.value,
          billDate: inputs.billDate.value, totalAmount: inputs.totalAmount.value, patientName: inputs.patientName.value };
        if (await act(() => api('POST', '/claims/' + c.id + '/verify', { docId: d.id, fields }), 'Saved as verified')) route();
      } }, 'Confirm these values'))
      : docFieldsView(d)) : h('p', { class: 'banner warn' }, 'No readable text in this file. Read it by eye, or ask the claimant for a clearer copy.'),
    d.machineFields ? h('p', { class: 'small muted' }, 'Machine read before verification: ', JSON.stringify(d.machineFields)) : null,
    d.readable ? h('details', { open: true }, h('summary', null, 'Text of the document, with the values we read highlighted'), h('pre', { class: 'evidence' }, highlight(d.text || '', needles))) : null);
}

async function reviewView(id) {
  const c = await api('GET', '/claims/' + id);
  const A = new Set(c.actions);
  const reload = () => route();
  const post = (path, body, ok) => async () => { if (await act(() => api('POST', '/claims/' + id + '/' + path, body()), ok)) reload(); };

  const note = h('textarea', { id: 'note' });
  const info = h('textarea', { id: 'info-msg' });
  const amount = h('input', { id: 'assess-amount', inputmode: 'decimal', value: rupeesText(c.assessedMinor) });
  const remarks = h('textarea', { id: 'remarks' });
  const clause = h('select', { id: 'clause' }, h('option', { value: '' }, 'Choose the policy clause'), c.clauses.map(x => h('option', { value: x.code }, x.code + ' · ' + x.title)));
  const clauseText = h('div', { class: 'hint', id: 'clause-text' });
  clause.addEventListener('change', () => { const x = c.clauses.find(k => k.code === clause.value); clauseText.textContent = x ? x.text : ''; });
  const invNote = h('textarea', { id: 'inv-note' });

  const actions = [];
  if (c.status === 'APPROVED' || c.status === 'STP_APPROVED') {
    actions.push(h('div', { class: 'card' }, h('h2', null, 'Payment'), h('p', null, 'Approved for ', h('b', null, inr(c.approvedMinor)), '.'),
      A.has('settle') ? h('button', { class: 'primary', id: 'settle', onclick: post('settle', () => ({}), 'Payment arranged') }, 'Arrange payment') : null));
  }
  if (A.has('assess')) {
    actions.push(h('div', { class: 'card' }, h('h2', null, 'Decision'),
      c.pendingAuthority ? h('div', { class: 'banner warn', id: 'pending' }, 'Signed by ', c.signoffs.map(s => s.approver + ' (' + s.authority + ')').join(', '), '. This amount needs sign-off from a ', c.pendingAuthority.toLowerCase(), '.') : null,
      h('div', { class: 'field' }, h('label', { for: 'assess-amount' }, 'Payable amount (₹)'), amount,
        h('div', { class: 'hint' }, 'Reserve ', inr(c.reserveMinor), ' · deductible ', inr(c.deductibleMinor), ' · sum insured ', inr(c.sumInsuredMinor))),
      h('button', { id: 'assess', onclick: post('assess', () => ({ amount: amount.value }), 'Assessment saved') }, 'Save assessment'),
      h('div', { class: 'field' }, h('label', { for: 'remarks' }, 'Remarks (in your own words)'), remarks),
      h('div', { class: 'row' },
        h('button', { class: 'primary', id: 'approve', onclick: post('approve', () => ({ remarks: remarks.value }), 'Decision recorded') }, 'Approve'),
        h('span', { class: 'muted small' }, 'or reject, citing a clause:')),
      h('div', { class: 'field' }, h('label', { for: 'clause' }, 'Policy clause'), clause, clauseText),
      h('button', { class: 'danger', id: 'reject', onclick: post('reject', () => ({ clause: clause.value, remarks: remarks.value }), 'Rejection recorded') }, 'Reject')));
  }
  if (A.has('clear')) {
    actions.push(h('div', { class: 'card' }, h('h2', null, 'Investigation'),
      h('p', { class: 'muted small' }, 'You can clear the claim back to the officer or mark action required. You cannot approve or pay.'),
      h('div', { class: 'field' }, h('label', { for: 'inv-note' }, 'Finding'), invNote),
      h('div', { class: 'row' },
        h('button', { class: 'primary', id: 'clear', onclick: post('clear', () => ({ note: invNote.value }), 'Cleared') }, 'Clear: no further concern'),
        h('button', { id: 'require', onclick: post('require-action', () => ({ note: invNote.value }), 'Marked') }, 'Action required'))));
  }
  if (A.has('request_info')) {
    actions.push(h('div', { class: 'card' }, h('h2', null, 'Ask the claimant'),
      h('div', { class: 'field' }, h('label', { for: 'info-msg' }, 'What do you need?'), info),
      h('button', { id: 'request-info', onclick: post('request-info', () => ({ message: info.value }), 'Request sent') }, 'Send request')));
  }
  actions.push(h('div', { class: 'card' }, h('h2', null, 'Internal notes'),
    c.notes.map(n => h('p', { class: 'small' }, h('b', null, n.author), ' · ', when(n.at), h('br'), n.text)),
    h('div', { class: 'field' }, h('label', { for: 'note' }, 'Add a note'), note),
    h('button', { id: 'add-note', onclick: post('notes', () => ({ text: note.value }), 'Note added') }, 'Add note')));

  const canVerify = A.has('verify');
  view(
    h('p', null, h('a', { href: '#/queue' }, '← Back to queue')),
    h('div', { class: 'row between' },
      h('div', null, h('h1', null, c.number), h('div', { class: 'muted' }, c.claimant.name, ' (', c.claimant.policy, ') · ', c.hospital, ' · admitted ', c.treatmentDate, ' · claimed ', h('b', null, inr(c.claimedMinor)))),
      h('div', { class: 'row' }, band(c.band), pill(STATUS[c.status] || c.status, 'info'))),
    c.actionRequired ? h('div', { class: 'banner bad' }, h('b', null, 'Investigator: action required. '), c.actionNote) : null,
    h('div', { class: 'grid cols-review' },
      h('div', null,
        h('div', { class: 'card' }, h('h2', null, 'AI-prepared summary'), h('p', { id: 'summary' }, c.summary),
          h('p', { class: 'small muted' }, 'Prepared by a program from the documents. It does not decide anything. Check it against the evidence below.')),
        c.discrepancies.length ? h('div', { class: 'card' }, h('h2', null, 'Things to check'),
          c.discrepancies.map(d => h('div', { class: 'banner ' + (d.severity === 'WARNING' ? 'warn' : '') }, h('b', null, d.kind.replaceAll('_', ' ').toLowerCase(), ': '), d.message))) : null,
        c.documentChecks && c.documentChecks.length ? h('div', { class: 'card', id: 'doc-checks' }, h('h2', null, 'Document checks'),
          h('p', { class: 'small muted' }, 'Found by program rules on the files themselves. Each one says where to look; none is proof, and the claimant is not shown them.'),
          c.documentChecks.map(d => h('div', { class: 'banner ' + (d.severity === 'WARNING' ? 'warn' : '') }, h('b', null, d.code.replaceAll('_', ' ').toLowerCase(), ': '), d.message))) : null,
        h('div', { class: 'card' }, h('h2', null, 'Documents and evidence'), c.documents.map(d => docReview(c, d, canVerify)),
          canVerify ? h('p', { class: 'small muted' }, 'Confirming values re-runs the checks, so a correction can raise or lower the risk.') : null),
        h('div', { class: 'card' }, h('h2', null, 'Timeline'), h('ul', { class: 'timeline' }, c.timeline.map(t => h('li', null, h('time', null, when(t.at), ' · ', t.actor), t.text))))),
      h('div', null,
        h('div', { class: 'card' }, h('h2', null, 'Risk ', band(c.band), ' ', h('span', { class: 'muted' }, c.score + '/100')),
          h('p', { class: 'small muted' }, 'Rule set v', c.ruleSetVersion, '. A score only routes the claim; it never decides it.'),
          h('ul', { id: 'routing' }, c.routing.map(r => h('li', null, r))),
          c.signals.length === 0 ? h('p', { class: 'muted small' }, 'No fraud rules fired.') : c.signals.map(s => h('div', { class: 'sig' },
            h('b', null, s.rule, ' '), h('span', { class: 'muted' }, '+' + s.weight), h('div', { class: 'small' }, s.explanation),
            Object.keys(s.evidence).length ? h('div', { class: 'small muted mono' }, Object.entries(s.evidence).map(([k, v]) => k + ': ' + v).join(' · ')) : null)),
          (c.skippedRules || []).length ? h('p', { class: 'small muted' }, 'Skipped for lack of data: ', c.skippedRules.join(', ')) : null),
        actions,
        c.priorClaims.length ? h('div', { class: 'card' }, h('h3', null, 'Earlier claims on this policy'), c.priorClaims.map(p => h('p', { class: 'small' }, p.number, ' · ', inr(p.claimedMinor), ' · ', p.status))) : null,
        c.decisionClause ? h('div', { class: 'card' }, h('h3', null, 'Decision on record'), h('p', { class: 'small' }, 'Clause ', c.decisionClause, ' · ', c.decidedBy, h('br'), c.decisionRemarks)) : null,
        c.settlementRef ? h('div', { class: 'banner ok' }, 'Paid. Reference ', c.settlementRef) : null,
        h('div', { class: 'card' }, h('h3', null, 'What the claimant sees'), c.letter ? h('div', { class: 'letter small' }, c.letter.text) : h('p', { class: 'small muted' }, 'No letter yet. The claimant sees only plain status updates, never risk scores.'))))
  );
}

/* ------------------------------------------------------------------------------------------------ dashboard */

function pct(x) { return x === null || x === undefined ? '-' : Math.round(x * 100) + '%'; }
function hrs(x) { return x === null || x === undefined ? '-' : (x < 1 ? Math.round(x * 60) + ' min' : x.toFixed(1) + ' h'); }
function tile(label, value, desc) { return h('div', { class: 'tile' }, h('div', { class: 'v' }, value), h('div', { class: 'l' }, label), h('div', { class: 'd' }, desc)); }
function barRows(obj, total, cls) {
  return Object.entries(obj).map(([k, v]) => h('div', { class: 'brow' }, h('span', null, STATUS[k] || k),
    h('div', { class: 'track' }, (() => { const f = h('div', { class: 'fill ' + (cls ? k : '') }); f.style.width = (total ? (v / total) * 100 : 0) + '%'; return f; })()), h('span', { class: 'num' }, v)));
}

async function dashboardView() {
  const d = await api('GET', '/dashboard');
  const NS = 'http://www.w3.org/2000/svg';
  const max = Math.max(1, ...d.perDay.map(x => x.count));
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('viewBox', '0 0 280 90'); svg.setAttribute('class', 'spark'); svg.setAttribute('role', 'img');
  svg.setAttribute('aria-label', 'Claims submitted per day, last 14 days');
  d.perDay.forEach((x, i) => {
    const r = document.createElementNS(NS, 'rect');
    const hh = (x.count / max) * 60;
    r.setAttribute('x', String(i * 20 + 3)); r.setAttribute('y', String(70 - hh)); r.setAttribute('width', '14'); r.setAttribute('height', String(Math.max(hh, 1)));
    r.setAttribute('rx', '2'); svg.append(r);
    if (i % 3 === 0) { const t = document.createElementNS(NS, 'text'); t.setAttribute('x', String(i * 20 + 3)); t.setAttribute('y', '84'); t.textContent = x.day.slice(5); svg.append(t); }
  });
  const decidedStatuses = Object.fromEntries(Object.entries(d.byStatus).filter(([, v]) => v > 0));
  view(h('h1', null, 'Dashboard'),
    h('p', { class: 'muted' }, 'The numbers that show whether the co-pilot helps people or only adds friction.'),
    h('div', { class: 'tiles', id: 'tiles' },
      tile('Claims submitted', d.submitted, 'all time, this demo'),
      tile('Decided', d.decided, 'approved, paid or rejected'),
      tile('Complete on first submission', pct(d.completeOnFirstSubmission), 'the front door works when this is high'),
      tile('Time to first response', hrs(d.avgHoursToFirstResponse), 'submission to first officer action'),
      tile('Time to decision', hrs(d.avgHoursToDecision), 'submission to approve or reject'),
      tile('Past the SLA', d.slaBreaches, 'claims over the service clock'),
      tile('Field correction rate', pct(d.fieldCorrectionRate), 'how often a person fixes the reader'),
      tile('Flagged, then paid', d.flaggedThenPaid, 'friction check: risky claims later found fine'),
      tile('Approved value', inr(d.approvedMinor), 'of ' + inr(d.claimedMinorDecided) + ' claimed')),
    h('div', { class: 'grid cols-2' },
      h('div', { class: 'card' }, h('h2', null, 'Where claims are'), h('div', { class: 'bars' }, barRows(decidedStatuses, d.submitted) ,
        Object.keys(decidedStatuses).length ? null : h('p', { class: 'muted' }, 'No claims yet.'))),
      h('div', { class: 'card' }, h('h2', null, 'Risk bands'), h('div', { class: 'bars' }, barRows(d.risk, d.submitted, true)))),
    h('div', { class: 'card' }, h('h2', null, 'Submitted per day'), svg));
}

/* ------------------------------------------------------------------------------------------------ admin */

async function rulesView() {
  const r = await api('GET', '/admin/rules');
  const stp = h('input', { id: 'stp', type: 'checkbox', checked: r.straightThrough, onchange: async (e) => {
    if (e.target.checked && !confirm('Straight-through approval lets low-risk small claims be paid with no person deciding. Turn it on?')) { e.target.checked = false; return; }
    if (await act(() => api('POST', '/admin/straight-through', { enabled: e.target.checked }), e.target.checked ? 'Straight-through is ON' : 'Straight-through is OFF')) route();
  } });
  view(h('h1', null, 'Fraud rules and limits'),
    h('div', { class: 'card' }, h('h2', null, 'Automatic approval'),
      h('label', { class: 'row', for: 'stp' }, stp, h('span', null, 'Allow straight-through approval of low-risk small claims')),
      h('p', { class: 'muted small' }, 'Off by default. While it is off, a person decides every claim. Approval limits: claims officer up to ', inr(r.assessorLimitMinor), ', manager up to ', inr(r.managerLimitMinor), '. Service clock ', r.slaHours, ' hours.')),
    h('div', { class: 'card' }, h('h2', null, 'Rule set version ', r.version), h('p', { class: 'muted small' }, 'Every change creates a new version and is written to the audit log. Each claim records the version it was scored with.'),
      h('div', { class: 'table-wrap' }, h('table', { id: 'rules' }, h('thead', null, h('tr', null, ['Rule', 'What it looks for', 'Weight', 'On', 'Thresholds', ''].map(x => h('th', null, x)))),
        h('tbody', null, r.rules.map(rule => {
          const w = h('input', { type: 'number', min: 0, max: 100, value: String(rule.weight), 'aria-label': rule.code + ' weight', id: 'w-' + rule.code });
          const on = h('input', { type: 'checkbox', checked: rule.enabled, 'aria-label': rule.code + ' enabled', id: 'on-' + rule.code });
          const ps = Object.entries(rule.params).map(([k, v]) => [k, h('input', { value: v, 'aria-label': rule.code + ' ' + k })]);
          return h('tr', null, h('td', null, h('b', null, rule.title), h('div', { class: 'mono muted' }, rule.code)), h('td', { class: 'small' }, rule.description),
            h('td', null, w), h('td', null, on),
            h('td', null, ps.map(([k, i]) => h('div', { class: 'small' }, k, i))),
            h('td', null, h('button', { onclick: async () => {
              const params = {}; ps.forEach(([k, i]) => { params[k] = i.value; });
              if (await act(() => api('PUT', '/admin/rules/' + rule.code, { weight: Number(w.value), enabled: on.checked, params }), 'Saved as a new version')) route();
            } }, 'Save')));
        }))))));
}

function field(id, label, type, extra) {
  return h('div', { class: 'field' }, h('label', { for: id }, label), h('input', Object.assign({ id, type: type || 'text' }, extra || {})));
}

const CLOCK = { OK: ['on time', 'ok'], DUE_SOON: ['due soon', 'warn'], BREACHED: ['overdue', 'bad'], ON_TIME: ['done on time', 'ok'], LATE: ['done late', 'bad'] };
function clockPill(state) { const c = CLOCK[state]; return c ? pill(c[0], c[1]) : null; }

async function deskView() {
  const r = await api('GET', '/hospital/preauth');
  const msg = h('div', { role: 'alert', id: 'pa-msg' });
  const form = h('form', { id: 'pa-form', onsubmit: async (ev) => {
    ev.preventDefault(); msg.replaceChildren();
    const go = ev.target.querySelector('button'); if (go.disabled) return; go.disabled = true;
    try {
      await api('POST', '/hospital/preauth', { policyNumber: $('#pa-policy').value, patientName: $('#pa-patient').value, procedure: $('#pa-proc').value,
        estimateRupees: $('#pa-est').value, admissionDate: $('#pa-date').value });
      toast('Request sent. A decision is due within 1 hour.'); route();
    } catch (e) { go.disabled = false; msg.replaceChildren(h('div', { class: 'banner bad' }, e.message)); }
  } },
    field('pa-policy', 'Policy number (from the member card)', 'text', { required: true, placeholder: 'ACME-GH-0001' }),
    field('pa-patient', 'Patient name', 'text', { required: true }),
    field('pa-proc', 'Planned treatment', 'text', { required: true }),
    field('pa-est', 'Estimate (rupees)', 'text', { required: true, inputmode: 'decimal' }),
    field('pa-date', 'Admission date', 'date', { required: true }),
    msg, h('button', { class: 'primary', id: 'pa-send', type: 'submit' }, 'Ask for cashless approval'));
  view(h('h1', null, 'Cashless requests, ' + S.user.hospital),
    h('div', { class: 'card' }, h('h2', null, 'New request'), form),
    h('div', { class: 'card' }, h('h2', null, 'Your requests'),
      r.items.length === 0 ? h('div', { class: 'empty' }, 'No requests yet.') : r.items.map(deskCard)));
}

function deskCard(x) {
  const out = h('div', { class: 'card inner', 'data-pa': x.number },
    h('div', { class: 'row between' }, h('b', null, x.number + ' · ' + x.patient), h('span', null, pill(x.status, x.status === 'APPROVED' ? 'ok' : x.status === 'DENIED' ? 'bad' : 'info'), ' ', clockPill(x.decisionClock))),
    h('p', { class: 'small muted' }, x.procedure + ' · estimate ' + inr(x.estimateMinor) + ' · admission ' + x.admissionDate + ' · decision due ' + when(x.decisionDueAt)),
    x.approvedMinor != null ? h('p', null, 'Approved up to ' + inr(x.approvedMinor) + '.') : null,
    x.question ? h('div', { class: 'banner warn' }, 'Question from the insurer: ' + x.question) : null,
    x.note ? h('div', { class: 'banner' }, x.note) : null,
    x.remarks && x.status === 'DENIED' ? h('p', { class: 'small' }, 'Reason (clause ' + x.clause + '): ' + x.remarks) : null);
  if (x.status === 'QUERY') {
    const a = h('input', { type: 'text', 'aria-label': 'Your answer', placeholder: 'Your answer' });
    out.append(h('div', { class: 'row' }, a, h('button', { class: 'primary', onclick: () => act(async () => { await api('POST', '/hospital/preauth/' + x.id + '/reply', { answer: a.value }); route(); }, 'Answer sent') }, 'Send answer')));
  }
  if (x.status === 'APPROVED' && x.finalStatus === 'NONE') {
    const f = h('input', { type: 'text', inputmode: 'decimal', 'aria-label': 'Final bill in rupees', placeholder: 'Final bill (rupees)' });
    out.append(h('div', { class: 'row' }, f, h('button', { class: 'primary', onclick: () => act(async () => { await api('POST', '/hospital/preauth/' + x.id + '/discharge', { finalBillRupees: f.value }); route(); }, 'Discharge sent. Final authorisation is due within 3 hours.') }, 'Patient discharged: send final bill')));
  }
  if (x.finalStatus !== 'NONE') {
    out.append(h('p', { class: 'small' }, 'Final bill ' + inr(x.finalBillMinor) + (x.payableMinor != null ? ' · payable ' + inr(x.payableMinor) : ' · final authorisation due ' + when(x.finalDueAt)), ' ', clockPill(x.finalClock)));
  }
  return out;
}

async function cashlessQueueView() {
  const r = await api('GET', '/preauth');
  view(h('h1', null, 'Cashless requests'),
    h('p', { class: 'muted' }, 'A decision is due 1 hour after the hospital asks, and the final authorisation 3 hours after discharge is requested. The clock keeps running while a question is open.'),
    r.items.length === 0 ? h('div', { class: 'card empty', id: 'pa-empty' }, 'Nothing waiting.') : r.items.map(staffCard));
}

function staffCard(x) {
  const amt = h('input', { type: 'text', inputmode: 'decimal', 'aria-label': 'Amount in rupees', placeholder: 'Amount (rupees)', value: rupeesText(x.finalStatus === 'REQUESTED' ? Math.min(x.finalBillMinor, x.sumInsuredLeftMinor) : Math.min(x.estimateMinor, x.sumInsuredLeftMinor)) });
  const note = h('input', { type: 'text', 'aria-label': 'Remarks', placeholder: 'Remarks (at least 10 characters)' });
  const clause = h('input', { type: 'text', 'aria-label': 'Policy clause', placeholder: 'Clause (to deny)' });
  const q = h('input', { type: 'text', 'aria-label': 'Question for the hospital', placeholder: 'Question for the hospital' });
  const doIt = (path, body, okMsg) => act(async () => { await api('POST', '/preauth/' + x.id + '/' + path, body); route(); }, okMsg);
  const finalStage = x.finalStatus === 'REQUESTED';
  return h('div', { class: 'card', 'data-pa': x.number },
    h('div', { class: 'row between' }, h('h2', null, x.number + ' · ' + x.hospital),
      h('span', null, finalStage ? [pill('discharge', 'info'), ' ', clockPill(x.finalClock)] : [pill(x.status, 'info'), ' ', clockPill(x.decisionClock)])),
    h('p', null, x.patient + ' (member ' + x.member + ', ' + x.policyNumber + ') · ' + x.procedure + ' · estimate ' + inr(x.estimateMinor) + (finalStage ? ' · final bill ' + inr(x.finalBillMinor) : '')),
    x.question ? h('div', { class: 'banner warn' }, 'Waiting for the hospital: ' + x.question) : null,
    h('div', { class: 'checks' }, x.facts.map(f => h('div', { class: 'banner ' + (f.startsWith('WARNING') ? 'warn' : '') }, f))),
    h('div', { class: 'row' }, amt, note),
    finalStage ? h('div', { class: 'row' }, h('button', { class: 'primary', onclick: () => doIt('final', { payableRupees: amt.value, remarks: note.value }, 'Final authorisation recorded') }, 'Give final authorisation'))
      : h('div', { class: 'stack' },
        h('div', { class: 'row' }, h('button', { class: 'primary', onclick: () => doIt('approve', { amountRupees: amt.value, remarks: note.value }, 'Approved') }, 'Approve up to this amount')),
        h('div', { class: 'row' }, clause, h('button', { onclick: () => doIt('deny', { clause: clause.value, remarks: note.value }, 'Recorded: not approved') }, 'Do not approve (cashless only)')),
        h('div', { class: 'row' }, q, h('button', { onclick: () => doIt('query', { message: q.value }, 'Question sent') }, 'Ask the hospital'))),
    h('ul', { class: 'timeline' }, x.timeline.map(t => h('li', null, t))));
}

async function settingsView() {
  const me = await api('GET', '/me');
  const pr = me.preferences;
  const msg = h('div', { role: 'alert', id: 'set-msg' });
  const box = (id, label, on) => h('label', { class: 'check' }, h('input', { type: 'checkbox', id, checked: on }), ' ' + label);
  view(h('h1', null, 'How we contact you'),
    h('div', { class: 'card' },
      h('p', { class: 'muted' }, 'Every message just says there is news on your claim and asks you to sign in. We never put medical details, amounts or reasons in an e-mail, SMS or WhatsApp message.'),
      box('ch-email', 'E-mail', pr.channels.includes('EMAIL')), h('br'),
      box('ch-sms', 'SMS', pr.channels.includes('SMS')), h('br'),
      box('ch-wa', 'WhatsApp', pr.channels.includes('WHATSAPP')),
      field('set-phone', 'Mobile number (needed for SMS or WhatsApp)', 'tel', { placeholder: '+919876543210', value: '' }),
      pr.phone ? h('p', { class: 'small muted' }, 'On file: ' + pr.phone) : null,
      box('set-consent', 'I agree to be contacted on this number', pr.phoneConsent), msg,
      h('button', { class: 'primary', id: 'set-save', onclick: async () => {
        msg.replaceChildren();
        const channels = [['ch-email', 'EMAIL'], ['ch-sms', 'SMS'], ['ch-wa', 'WHATSAPP']].filter(([id]) => $('#' + id).checked).map(([, c]) => c);
        try { await api('PUT', '/me/preferences', { channels, phone: $('#set-phone').value, consent: $('#set-consent').checked }); toast('Saved'); route(); }
        catch (e) { msg.replaceChildren(h('div', { class: 'banner bad' }, e.message)); }
      } }, 'Save')));
}

async function hrView() {
  const [ov, mem] = await Promise.all([api('GET', '/hr/overview'), api('GET', '/hr/members')]);
  const msg = h('div', { role: 'alert', id: 'hr-msg' });
  const results = h('div', { id: 'hr-results' });
  const file = h('input', { type: 'file', id: 'hr-file', accept: '.csv,text/csv,text/plain' });
  const stat = (label, v) => h('div', { class: 'stat' }, h('div', { class: 'big' }, String(v)), h('div', { class: 'small muted' }, label));
  const upload = async () => {
    msg.replaceChildren(); results.replaceChildren();
    if (!file.files.length) { msg.replaceChildren(h('div', { class: 'banner bad' }, 'Choose a member list first.')); return; }
    try {
      const f = file.files[0];
      const r = await api('POST', '/hr/members', undefined, { bytes: await f.arrayBuffer(), type: 'text/csv', name: f.name });
      results.replaceChildren(
        h('div', { class: 'banner ok' }, r.invited + ' invited, ' + r.skipped + ' skipped. ' + r.note),
        h('div', { class: 'table-wrap' }, h('table', { id: 'hr-table' },
          h('thead', null, h('tr', null, ['Row', 'E-mail', 'Result', 'One-time code'].map(x => h('th', null, x)))),
          h('tbody', null, r.rows.map(x => h('tr', null, h('td', { class: 'num' }, x.row), h('td', null, x.email), h('td', null, x.status + (x.message ? ': ' + x.message : '')),
            h('td', null, x.code ? h('code', null, x.code) : '')))))));
    } catch (e) { msg.replaceChildren(h('div', { class: 'banner bad' }, e.message)); }
  };
  view(h('h1', null, 'Members, ' + ov.company),
    h('div', { class: 'card' }, h('h2', null, 'Overview'),
      h('div', { class: 'row', id: 'hr-stats' }, stat('people with an account', ov.members), stat('invitations waiting', ov.invitationsOpen), stat('invitations used', ov.invitationsActivated), stat('invitations expired', ov.invitationsExpired), stat('claims submitted', ov.claimsSubmitted)),
      ov.breakdownHidden ? h('p', { class: 'small muted' }, ov.breakdownNote)
        : h('div', null, h('p', { class: 'small muted' }, 'Claims by stage. Nothing here names a person, shows a document or an amount, or says anything about how a claim is checked.'),
          h('ul', { id: 'hr-stages' }, Object.entries(ov.byStage).map(([k, v]) => h('li', null, k + ': ' + v))),
          ov.averageHoursToDecision == null ? null : h('p', { class: 'small' }, 'Average time to a decision: ' + ov.averageHoursToDecision + ' hours'))),
    h('div', { class: 'card' }, h('h2', null, 'Add people'),
      h('p', { class: 'muted' }, 'Upload a CSV file with two columns: email,name. Each person gets a one-time code to pass on. Codes are shown once and work for 14 days.'),
      h('div', { class: 'field' }, h('label', { for: 'hr-file' }, 'Member list (CSV)'), file),
      msg, h('button', { class: 'primary', id: 'hr-upload', onclick: upload }, 'Send invitations'), results),
    h('div', { class: 'card' }, h('h2', null, 'Invitations'), mem.members.length === 0 ? h('p', { class: 'muted' }, 'No invitations yet.')
      : h('div', { class: 'table-wrap' }, h('table', { id: 'hr-members' }, h('thead', null, h('tr', null, ['Name', 'E-mail', 'Status'].map(x => h('th', null, x)))),
        h('tbody', null, mem.members.map(m => h('tr', null, h('td', null, m.name), h('td', null, m.email), h('td', null, pill(m.status, m.status === 'active' ? 'ok' : m.status === 'invited' ? '' : 'bad')))))))));
}

async function usersView() {
  const r = await api('GET', '/admin/users');
  view(h('h1', null, 'People'), h('div', { class: 'card' }, h('div', { class: 'table-wrap' }, h('table', null,
    h('thead', null, h('tr', null, ['Name', 'E-mail', 'Role', 'Open items', ''].map(x => h('th', null, x)))),
    h('tbody', null, r.items.map(u => h('tr', null, h('td', null, u.name), h('td', null, u.email), h('td', null, ROLE[u.role]), h('td', { class: 'num' }, u.openItems), h('td', null, u.locked ? pill('locked', 'bad') : null))))))));
}

async function auditView() {
  const r = await api('GET', '/admin/audit?limit=200');
  const ok = r.chain.valid;
  view(h('h1', null, 'Audit log'),
    h('div', { class: 'banner ' + (ok ? 'ok' : 'bad'), id: 'chain' }, ok ? 'Chain verified: ' + r.chain.events + ' events, none changed or removed.' : 'CHAIN BROKEN at event ' + r.chain.brokenAtSeq),
    h('div', { class: 'card' }, h('div', { class: 'table-wrap' }, h('table', { id: 'audit' },
      h('thead', null, h('tr', null, ['#', 'When', 'Who', 'Action', 'Claim', 'Detail'].map(x => h('th', null, x)))),
      h('tbody', null, r.events.map(e => h('tr', null, h('td', { class: 'num' }, e.seq), h('td', { class: 'small' }, when(e.at)), h('td', { class: 'small' }, e.actor, h('div', { class: 'muted' }, e.role)),
        h('td', null, h('span', { class: 'mono' }, e.action)), h('td', null, e.claim || ''), h('td', { class: 'small' }, e.detail))))))));
}

route();
