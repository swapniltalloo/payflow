import { getSession, setSession } from './api.js';
import { h, icon, dialog, toast } from './ui.js';
import { landing } from './views/landing.js';
import { overview } from './views/overview.js';
import { payments, newPayment } from './views/payments.js';
import { payment } from './views/payment.js';
import { ledger } from './views/ledger.js';
import { lab } from './views/lab.js';
import { developers } from './views/developers.js';
import { platform } from './views/platform.js';

const root = document.getElementById('root');
const MERCHANT = ['MERCHANT', 'ADMIN'];
const STAFF = ['ADMIN', 'AUDITOR'];
const ROUTES = {
  overview: { title: 'Overview', view: overview, roles: MERCHANT },
  payments: { title: 'Payments', view: payments, roles: MERCHANT },
  ledger: { title: 'Ledger', view: ledger, roles: MERCHANT },
  lab: { title: 'Failure lab', view: lab, roles: MERCHANT },
  developers: { title: 'Developers', view: developers, roles: MERCHANT },
  platform: { title: 'Platform', view: platform, roles: STAFF },
};
const allowed = () => Object.entries(ROUTES).filter(([, r]) => r.roles.includes(getSession().role));

function setTheme(theme) {
  document.documentElement.dataset.theme = theme;
  localStorage.setItem('payflow.theme', theme);
  dispatchEvent(new Event('theme'));
}
export const toggleTheme = () => setTheme(document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark');
setTheme(localStorage.getItem('payflow.theme') ?? 'dark');

function signOut() {
  setSession(null);
  location.hash = '';
  render();
}

let outlet;
let visit = 0;

async function render() {
  const session = getSession();
  if (!session) {
    outlet = null;
    document.title = 'PayFlow';
    root.replaceChildren(landing({ toggleTheme, enter: () => { location.hash = `#/${allowed()[0][0]}`; render(); } }));
    return;
  }
  const [name, id] = location.hash.replace(/^#\//, '').split('/');
  const key = allowed().some(([k]) => k === name) ? name : allowed()[0][0];
  if (!outlet) root.replaceChildren(shell(session));
  document.querySelectorAll('.side nav a').forEach((a) =>
    a.dataset.key === key ? a.setAttribute('aria-current', 'page') : a.removeAttribute('aria-current'));
  document.querySelector('.side nav [aria-current]')?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  document.title = `${ROUTES[key].title} | PayFlow`;

  // If the user clicks elsewhere while this page loads, its late result is thrown away.
  const mine = ++visit;
  const slow = setTimeout(() => mine === visit && outlet?.replaceChildren(h('p.loading', {}, 'Loading')), 250);
  try {
    const view = key === 'payments' && id ? await payment(id, render) : await ROUTES[key].view(render);
    if (mine === visit) outlet?.replaceChildren(h('div.view', {}, view));
  } catch (error) {
    if (mine === visit) outlet?.replaceChildren(h('div.panel.empty', {}, h('h2', {}, 'This page could not be loaded'),
      h('p', {}, error.message), h('button.btn', { onclick: render }, 'Try again')));
  } finally {
    clearTimeout(slow);
  }
}

function shell(session) {
  outlet = h('main');
  return h('div.shell', {},
    h('aside.side', {},
      h('a.brand', { href: '#/overview' }, h('img', { src: 'app/icon.svg', alt: '' }), 'PayFlow'),
      h('nav', { 'aria-label': 'Main' }, allowed().map(([key, r]) => h('a', { href: `#/${key}`, 'data-key': key }, icon(key), r.title))),
      h('div.who', {}, h('b', {}, session.name), h('span.dim', {}, session.email))),
    h('div.main', {},
      h('div.topbar', {},
        h('button.btn.quiet.find', { onclick: palette }, 'Go to page or payment', h('kbd', {}, 'Ctrl K')),
        h('button.btn.quiet', { onclick: toggleTheme }, 'Theme'),
        h('button.btn.quiet', { onclick: signOut }, 'Sign out')),
      outlet));
}

/** Ctrl+K: jump to a page, or paste a payment ID. */
function palette() {
  if (document.querySelector('dialog')) return;
  let index = 0;
  let matches = [];
  const list = h('div');
  const input = h('input', { placeholder: 'Type a page name or paste a payment ID', 'aria-label': 'Go to' });
  const go = (item) => { box.close(); item.run(); };
  const update = () => {
    const text = input.value.trim().toLowerCase();
    matches = allowed().map(([key, r]) => ({ label: r.title, hint: 'Page', run: () => { location.hash = `#/${key}`; } }));
    if (MERCHANT.includes(getSession().role)) matches.push({ label: 'Create payment', hint: 'Action', run: () => newPayment() });
    matches.push({ label: 'Switch theme', hint: 'Action', run: toggleTheme });
    matches = matches.filter((m) => m.label.toLowerCase().includes(text));
    if (/^[0-9a-f]{8}-[0-9a-f-]{27}$/.test(text)) matches = [{ label: `Open payment ${text.slice(0, 8)}`, hint: 'Payment', run: () => { location.hash = `#/payments/${text}`; } }];
    index = Math.min(index, Math.max(matches.length - 1, 0));
    list.replaceChildren(...(matches.length ? matches.map((m, i) => h(`button${i === index ? '.on' : ''}`, { onclick: () => go(m) }, m.label, h('span.dim', {}, m.hint)))
      : [h('p.empty', {}, 'Nothing matches. Payment IDs must be complete.')]));
  };
  input.addEventListener('input', () => { index = 0; update(); });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      index = (index + (event.key === 'ArrowDown' ? 1 : -1) + matches.length) % Math.max(matches.length, 1);
      update();
    } else if (event.key === 'Enter' && matches[index]) { event.preventDefault(); go(matches[index]); }
  });
  const box = dialog(h('div', {}, input, list), 'palette');
  update();
  input.focus();
}

addEventListener('keydown', (event) => {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k' && getSession()) { event.preventDefault(); palette(); }
});
addEventListener('hashchange', () => getSession() && render());
addEventListener('session-ended', () => { toast('Your session ended. Please sign in again.', true); render(); });
render();
