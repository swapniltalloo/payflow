import { post, sandboxEnabled, setSession } from '../api.js';
import { h, form, field, busy } from '../ui.js';
import { rosette } from '../guilloche.js';
import { rail } from './rail.js';

const FACTS = [
  ['The customer clicks twice', 'Both requests carry the same key. A unique index lets one payment exist, and both clicks receive it.'],
  ['The refund reply gets lost', 'A timeout is not a failure. The refund waits, then is repeated with the same ID, so money moves once.'],
  ['A webhook is forged', 'Every callback is checked against an HMAC-SHA256 signature of its exact bytes before anything is stored.'],
  ['Two refunds race', 'A short row lock makes them queue. Together they can never exceed what was paid.'],
  ['History is edited', 'Database triggers reject changes to the ledger. Balances are calculated from entries, never stored.'],
  ['The gateway goes down', 'A circuit breaker answers at once instead of letting every request wait and pile up.'],
];

export function landing({ enter, toggleTheme }) {
  const signedIn = (session) => { setSession(session); enter(); };

  const demo = h('button.btn.primary.big', {
    hidden: true,
    onclick: () => busy(demo, async () => {
      const id = crypto.getRandomValues(new Uint32Array(3)).join('');
      const session = await post('/auth/register', { name: 'Demo Shop', email: `demo-${id}@example.com`, password: `Demo-${id}` });
      setSession(session);
      await post('/sandbox/seed');
      enter();
    }),
  }, 'Open the live demo');
  sandboxEnabled().then((on) => { demo.hidden = !on; });

  const email = () => field('Email', h('input', { name: 'email', type: 'email', required: true, autocomplete: 'email' }));
  const password = (auto) => field('Password', h('input', { name: 'password', type: 'password', required: true, minLength: 8, maxLength: 72, autocomplete: auto }));
  const forms = {
    'Sign in': () => form([email(), password('current-password')], 'Sign in', async (data) => signedIn(await post('/auth/login', data))),
    'Create account': () => form([field('Business name', h('input', { name: 'name', required: true, maxLength: 255 })), email(), password('new-password')],
      'Create account', async (data) => signedIn(await post('/auth/register', data))),
  };
  const slot = h('div');
  const tabs = Object.keys(forms).map((name) => h('button', { type: 'button', onclick: () => pick(name) }, name));
  const pick = (name) => {
    tabs.forEach((tab) => tab.setAttribute('aria-pressed', tab.textContent === name));
    const next = forms[name]();
    next.className = 'stack';
    slot.replaceChildren(next);
  };
  pick('Sign in');

  return h('div.landing', {},
    h('header.bar', {}, h('span.brand', {}, h('img', { src: 'app/icon.svg', alt: '' }), 'PayFlow'),
      h('div.row', {}, h('a.btn.quiet', { href: '/swagger-ui.html' }, 'API reference'), h('button.btn.quiet', { onclick: toggleTheme }, 'Theme'))),
    h('div.hero', {}, rosette('PayFlow', true),
      h('div', {}, h('h1', {}, 'Payments that ', h('em', {}, 'survive'), ' failure.'),
        h('p.lead', {}, 'PayFlow is a payment backend built for lost replies, duplicate requests and broken connections. Open the demo and try to break it.'),
        h('div.row', {}, demo)),
      h('section.auth', { 'aria-label': 'Account' }, h('div.tabs', {}, tabs), slot)),
    h('section.band', {}, h('h2', {}, 'Cut the cable. Nothing gets lost.'),
      h('p.sub', {}, 'Each payment and its event are saved together. When Kafka is unreachable, events wait in the database and leave in order once it returns.'),
      rail()),
    h('section.band', {}, h('h2', {}, 'What goes wrong, and what happens then'),
      h('ul.facts', {}, FACTS.map(([title, text]) => h('li', {}, h('strong', {}, title), h('span.dim', {}, text))))));
}
