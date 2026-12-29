import { get } from '../api.js';
import { h, money, time, page, table, short } from '../ui.js';

export async function ledger() {
  const balances = await get('/ledger/balances');
  const intro = page('Ledger', 'Every movement has two equal sides and can never be edited. Your balance is the sum of these lines.');
  if (!balances.length) return [intro, h('div.panel.empty', {}, 'The first settled payment creates your ledger account.')];

  let index = 0;
  const list = h('div');
  const pager = h('div.row');
  async function load() {
    const result = await get(`/ledger/entries?size=15&page=${index}`);
    list.replaceChildren(table(['Entry', 'For', 'Posted', '>Debit', '>Credit'], result.content.map((e) => h('tr', {},
      h('td.mono.dim', {}, short(e.transactionId)), h('td', {}, e.referenceType === 'PAYMENT' ? h('a', { href: `#/payments/${e.referenceId}` }, 'Payment received') : 'Refund paid out'),
      h('td.num.dim', {}, time(e.createdAt)), h('td.num.right', {}, e.entryType === 'DEBIT' ? money(e.amount, e.currency) : ''),
      h('td.num.right', {}, e.entryType === 'CREDIT' ? money(e.amount, e.currency) : '')))));
    pager.replaceChildren(...(result.totalPages > 1 ? [h('button.btn', { disabled: result.first, onclick: () => { index--; load(); } }, 'Previous'),
      h('button.btn', { disabled: result.last, onclick: () => { index++; load(); } }, 'Next')] : []));
  }
  await load();
  return [intro, h('section.panel', {}, h('header', {}, h('h2', {}, 'Accounts')), table(['Currency', '>Debits', '>Credits', '>Balance'],
    balances.map((b) => h('tr', {}, h('td', {}, h('b', {}, b.currency)), h('td.num.right', {}, money(b.totalDebits, b.currency)), h('td.num.right', {}, money(b.totalCredits, b.currency)),
      h('td.num.right', {}, h('b', {}, money(b.availableBalance, b.currency))))))),
  h('section.panel', {}, h('header', {}, h('h2', {}, 'Entries')), list), pager];
}
