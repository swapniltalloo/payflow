import { get, post } from '../api.js';
import { h, money, toMinor, status, statusName, time, short, page, table, dialog, form, field } from '../ui.js';

export const HEADERS = ['Payment', 'Status', 'Created', '>Refunded', '>Amount'];
const STATUSES = ['CREATED', 'PROCESSING', 'SUCCEEDED', 'FAILED', 'PARTIALLY_REFUNDED', 'REFUNDED'];

export const paymentRow = (p) => h('tr.link', { onclick: () => { location.hash = `#/payments/${p.id}`; } },
  h('td', {}, h('a.mono', { href: `#/payments/${p.id}` }, short(p.id))), h('td', {}, status(p.status)), h('td.num.dim', {}, time(p.createdAt)),
  h('td.num.right.dim', {}, p.refundedAmount ? money(p.refundedAmount, p.currency) : ''), h('td.num.right', {}, h('b', {}, money(p.amount, p.currency))));

export async function payments() {
  const state = { status: '', page: 0 };
  const list = h('div');
  const note = h('span.dim.num');
  const previous = h('button.btn', { onclick: () => { state.page--; load(); } }, 'Previous');
  const next = h('button.btn', { onclick: () => { state.page++; load(); } }, 'Next');
  const chips = ['', ...STATUSES].map((value) => h('button.chip', { onclick: () => { state.status = value; state.page = 0; load(); } }, value ? statusName(value) : 'All'));

  async function load() {
    chips.forEach((chip, i) => chip.setAttribute('aria-pressed', ['', ...STATUSES][i] === state.status));
    const result = await get(`/payments?size=12&page=${state.page}${state.status ? `&status=${state.status}` : ''}`);
    list.replaceChildren(result.content.length ? table(HEADERS, result.content.map(paymentRow)) : h('p.empty', {}, state.status ? 'No payments have this status.' : 'No payments yet. Create the first one.'));
    note.textContent = `${result.totalElements} payment${result.totalElements === 1 ? '' : 's'}`;
    previous.disabled = result.first; next.disabled = result.last;
    previous.parentElement?.toggleAttribute('hidden', result.first && result.last);
  }
  const pager = h('div.row', {}, previous, next);
  await load();
  return [page('Payments', null, h('button.btn.primary', { onclick: () => newPayment() }, 'Create payment')),
    h('div.row.spread', {}, h('div.filters', {}, chips), note), h('section.panel', { style: 'padding-top:8px' }, list), pager];
}

export function newPayment() {
  // One key per dialog: pressing the button again after a network error cannot create a second payment.
  const key = crypto.randomUUID?.() ?? crypto.getRandomValues(new Uint32Array(4)).join('-');
  const content = form([
    h('h2', {}, 'Create payment'),
    field('Amount', h('input', { name: 'amount', inputMode: 'decimal', placeholder: '499.00', required: true, autocomplete: 'off' })),
    field('Currency', h('select', { name: 'currency' }, ['INR', 'USD', 'EUR', 'GBP', 'JPY'].map((c) => h('option', {}, c)))),
  ], 'Create payment', async ({ amount, currency }) => {
    const minor = toMinor(amount, currency);
    if (!minor) throw new Error(currency === 'JPY' ? 'Enter a whole number, for example 500' : 'Enter an amount such as 499 or 499.50');
    const created = await post('/payments', { amount: minor, currency }, { 'Idempotency-Key': key });
    box.close();
    location.hash = `#/payments/${created.id}`;
  });
  const box = dialog(content);
}
