import { h, s } from '../ui.js';

const Y = 86;
const STOPS = [['API', 'accepts payment', 70], ['PostgreSQL', 'payment + event saved', 290], ['Kafka', 'delivers in order', 640], ['Consumer', 'reacts', 860]];

/** Illustration of the transactional outbox. The visitor can disconnect Kafka and watch the queue grow. */
export function rail() {
  const packets = s('g');
  const cable = s('line', { x1: 370, y1: Y, x2: 582, y2: Y, stroke: 'var(--accent)', 'stroke-width': 2 });
  const svg = s('svg', { viewBox: '0 0 930 190', role: 'img', 'aria-label': 'Payments flow from the API to PostgreSQL, then through the outbox to Kafka and a consumer' });
  const text = (x, y, value, cls = '') => { const t = s('text', { x, y, 'text-anchor': 'middle', class: cls }); t.textContent = value; return t; };
  svg.append(s('line', { x1: 124, y1: Y, x2: 212, y2: Y, stroke: 'var(--line)', 'stroke-width': 2 }), cable,
    s('line', { x1: 698, y1: Y, x2: 806, y2: Y, stroke: 'var(--line)', 'stroke-width': 2 }));
  for (const [name, note, x] of STOPS) {
    const w = name === 'PostgreSQL' ? 156 : 110;
    svg.append(s('rect', { x: x - w / 2, y: Y - 34, width: w, height: 68, rx: 10, fill: 'var(--raised)', stroke: 'var(--line)' }), text(x, Y + 5, name), text(x, Y + 56, note, 'small'));
  }
  svg.append(packets);

  let connected = true, number = 0, saved = 0, delivered = 0, sinceSend = 0, sinceNew = 0, last = 0;
  const waiting = [];
  const moving = [];
  const label = h('p.dim.num');
  const button = h('button.btn', {
    onclick: () => {
      connected = !connected;
      button.textContent = connected ? 'Disconnect Kafka' : 'Reconnect Kafka';
      cable.setAttribute('stroke', connected ? 'var(--accent)' : 'var(--bad)');
      cable.setAttribute('stroke-dasharray', connected ? '0' : '3 9');
    },
  }, 'Disconnect Kafka');

  const packet = () => {
    const g = s('g');
    const t = text(0, 4, String(++number % 100 || 100));
    t.setAttribute('style', 'fill: var(--on-accent); font: 700 11px Archivo');
    g.append(s('circle', { r: 12, fill: 'var(--accent)' }), t);
    packets.append(g);
    return { g, x: 124, y: Y, stage: 'save' };
  };
  const place = (p) => p.g.setAttribute('transform', `translate(${p.x} ${p.y})`);

  function frame(now) {
    if (!svg.isConnected) return;
    const dt = Math.min((now - (last || now)) / 1000, .05);
    last = now;
    sinceNew += dt; sinceSend += dt;
    if (sinceNew > 1.15 && waiting.length < 12) { sinceNew = 0; moving.push(packet()); }
    if (connected && waiting.length && sinceSend > .28) { sinceSend = 0; const p = waiting.shift(); p.stage = 'send'; p.y = Y; p.x = 372; moving.push(p); }
    for (const p of [...moving]) {
      p.x += dt * 190;
      if (p.stage === 'save' && p.x > 212) { saved++; p.stage = 'wait'; moving.splice(moving.indexOf(p), 1); waiting.push(p); }
      if (p.stage === 'send' && p.x > 582) { p.stage = 'consume'; p.x = 698; }
      if (p.stage === 'consume' && p.x > 806) { delivered++; p.g.remove(); moving.splice(moving.indexOf(p), 1); continue; }
      place(p);
    }
    waiting.forEach((p, i) => { p.x += (226 + (i % 6) * 26 - p.x) * .2; p.y += (24 + Math.floor(i / 6) * 146 - p.y) * .2; place(p); });
    label.textContent = `Saved ${saved}. Waiting ${waiting.length}. Delivered ${delivered}. Lost 0.`;
    requestAnimationFrame(frame);
  }
  requestAnimationFrame(frame);
  return h('div.rail-box', {}, h('div.rail-scroll', {}, svg), h('div.row.spread', {}, label, h('div.row', {}, h('span.dim', {}, 'Illustration'), button)));
}
