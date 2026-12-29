import { get, post, getSession } from '../api.js';
import { h, page, table, time, form, field, busy, toast, icon, short } from '../ui.js';

export async function platform(reload) {
  const [report, logs] = await Promise.all([get('/reconciliation/report'), get('/audit-logs?size=20')]);
  const admin = getSession().role === 'ADMIN';

  const account = form([
    field('Name', h('input', { name: 'name', required: true, maxLength: 255 })), field('Email', h('input', { name: 'email', type: 'email', required: true })),
    field('Password', h('input', { name: 'password', type: 'password', required: true, minLength: 8, maxLength: 72, autocomplete: 'new-password' })),
    field('Role', h('select', { name: 'role' }, ['AUDITOR', 'MERCHANT', 'ADMIN'].map((r) => h('option', { value: r }, r[0] + r.slice(1).toLowerCase())))),
  ], 'Create account', async ({ role, ...data }) => { await post('/admin/accounts', { role, account: data }); toast('Account created'); await reload(); });
  account.className = 'stack';

  return [page('Platform', 'Checks across all merchants.', admin && h('button.btn', { onclick: (e) => busy(e.target, async () => {
    const { requeued } = await post('/admin/outbox/requeue-failed');
    toast(requeued ? `${requeued} events queued again` : 'No failed events to requeue');
  }) }, 'Requeue failed events'), h('button.btn.primary', { onclick: reload }, 'Check again')),
  h('section.panel', {}, h('header', {}, h('h2', {}, 'Reconciliation'), h('span.dim.num', {}, time(report.checkedAt))),
    h(`p.status.${report.healthy ? 'good' : 'bad'}`, { style: 'font-size:20px' }, icon(report.healthy ? 'check' : 'cross'), report.healthy ? 'Every record agrees' : `${report.mismatches.length} records disagree`),
    h('p.dim.num', { style: 'margin:8px 0 16px' }, `${report.totalPaymentsChecked} payments and ${report.totalLedgerTransactionsChecked} ledger transactions compared`),
    report.mismatches.length > 0 && table(['Check', 'Record', 'Details'], report.mismatches.map((m) => h('tr', {}, h('td', {}, m.checkType), h('td.mono', {}, short(m.entityId)), h('td', {}, m.details))))),
  h(admin ? 'div.split' : 'div.stack', {},
    h('section.panel', {}, h('header', {}, h('h2', {}, 'Audit log')), table(['Time', 'Action', 'By', 'Record'], logs.content.map((l) => h('tr', {}, h('td.num.dim', {}, time(l.createdAt)),
      h('td', {}, l.action), h('td.dim', {}, l.actorRole), h('td.mono.dim', {}, short(l.entityId)))))),
    admin && h('section.panel', {}, h('header', {}, h('h2', {}, 'New account')), account))];
}
