import { get } from '../api.js';
import { h, money, status, page, table } from '../ui.js';
import { balanceChart } from '../chart.js';
import { newPayment, paymentRow, HEADERS } from './payments.js';

const SETTLED = ['SUCCEEDED', 'PARTIALLY_REFUNDED', 'REFUNDED'];

export async function overview() {
  const [summary, balances, recent] = await Promise.all([get('/payments/summary'), get('/ledger/balances'), get('/payments?size=6')]);
  const create = h('button.btn.primary', { onclick: () => newPayment() }, 'Create payment');
  if (!summary.length) {
    return [page('Overview'), h('div.panel.empty', {}, h('h2', {}, 'No payments yet'), h('p', {}, 'Your balance and activity appear here after the first one.'), create)];
  }

  const body = h('div.stack');
  // Different currencies are never added together, so the page shows one at a time.
  const currencies = [...new Set(summary.map((row) => row.currency))];
  const chips = currencies.map((c) => h('button.chip', { onclick: () => show(c) }, c));
  async function show(currency) {
    chips.forEach((chip) => chip.setAttribute('aria-pressed', chip.textContent === currency));
    const { content } = await get(`/ledger/entries?currency=${currency}&size=100`);
    body.replaceChildren(...section(currency, summary.filter((r) => r.currency === currency), balances.find((b) => b.currency === currency), content));
  }
  await show(currencies.includes('INR') ? 'INR' : currencies[0]);
  return [page('Overview', null, currencies.length > 1 && h('div.filters', {}, chips), create), body,
    h('section.panel', {}, h('header', {}, h('h2', {}, 'Latest payments'), h('a', { href: '#/payments' }, 'See all')), table(HEADERS, recent.content.map(paymentRow)))];
}

function section(currency, rows, account, entries) {
  const balance = account?.availableBalance ?? 0;
  const total = (statuses, key) => rows.filter((r) => statuses.includes(r.status)).reduce((sum, r) => sum + r[key], 0);
  const settled = total(SETTLED, 'count'), failed = total(['FAILED'], 'count');
  const most = Math.max(...rows.map((r) => r.count));

  // Entries arrive newest first. Walking back from today's balance gives the balance after each one.
  let running = balance;
  const points = entries.map((entry) => {
    const change = entry.entryType === 'CREDIT' ? entry.amount : -entry.amount;
    const point = { at: entry.createdAt, balance: running, change };
    running -= change;
    return point;
  }).reverse();

  return [h('div.split.even', {},
    h('section.panel.balance', {}, h('h2.dim', {}, 'Available balance'), h('p.figure.num', {}, money(balance, currency)),
      points.length > 1 ? balanceChart(points, currency) : h('p.empty', {}, 'The balance chart appears after two ledger entries.')),
    h('div.stack', {},
      h('dl.panel.stats', {},
        [['Settled', money(total(SETTLED, 'totalAmount'), currency)], ['Refunded', money(total(SETTLED, 'totalRefunded'), currency)],
          ['Success rate', settled + failed ? `${Math.round((settled / (settled + failed)) * 100)}%` : 'No results yet']]
          .map(([name, value]) => h('div', {}, h('dt.dim', {}, name), h('dd.num', {}, value)))),
      h('section.panel', {}, h('header', {}, h('h2', {}, 'Payments by status')),
        h('ul.bars', {}, [...rows].sort((a, b) => b.count - a.count).map((r) => h('li', {}, status(r.status), h('b.num', {}, r.count),
          h('div.track', {}, h('i', { style: `width:${(r.count / most) * 100}%` }))))))))];
}
