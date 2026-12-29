import { h, s, money, time } from './ui.js';

/** Step chart of the account balance. points: [{ at, balance, change }], oldest first. */
export function balanceChart(points, currency) {
  const holder = h('div');
  // Redrawn at the real width, so text and lines are never stretched.
  new ResizeObserver(([entry]) => {
    const width = Math.round(entry.contentRect.width);
    if (width > 0 && width !== holder.width) { holder.width = width; holder.replaceChildren(draw(points, currency, width)); }
  }).observe(holder);
  return holder;
}

function draw(points, currency, W) {
  const H = W > 520 ? 370 : 230, L = 64, R = 12, T = 14, B = 28;
  const max = Math.max(...points.map((p) => p.balance), 1);
  const step = [1, 2, 2.5, 5, 10].map((m) => m * 10 ** Math.floor(Math.log10(max / 2))).find((v) => max / v <= 4) ?? max;
  const top = Math.ceil(max / step) * step;
  const x = (i) => L + (i / Math.max(points.length - 1, 1)) * (W - L - R);
  const y = (v) => T + (1 - v / top) * (H - T - B);

  let line = `M${x(0)},${y(points[0].balance)}`;
  points.slice(1).forEach((p, i) => { line += `H${x(i + 1)}V${y(p.balance)}`; });
  const area = `${line}V${y(0)}H${x(0)}Z`;

  const cursor = s('line', { y1: T, y2: H - B, stroke: 'var(--dim)', 'stroke-width': 1, visibility: 'hidden' });
  const dot = s('circle', { r: 5, fill: 'var(--accent)', stroke: 'var(--panel)', 'stroke-width': 2, visibility: 'hidden' });
  const svg = s('svg', { viewBox: `0 0 ${W} ${H}`, role: 'img', 'aria-label':
    `Balance over the last ${points.length} ledger entries, now ${money(points.at(-1).balance, currency)}` });
  for (let v = 0; v <= top; v += step) {
    svg.append(s('line', { x1: L, x2: W - R, y1: y(v), y2: y(v), stroke: 'var(--line)', 'stroke-width': 1 }));
    const label = s('text', { x: L - 10, y: y(v) + 4, 'text-anchor': 'end' });
    label.textContent = money(v, currency, { notation: 'compact', maximumFractionDigits: 1, minimumFractionDigits: 0 });
    svg.append(label);
  }
  [[0, 'start'], [points.length - 1, 'end']].forEach(([i, anchor]) => {
    const label = s('text', { x: x(i), y: H - 6, 'text-anchor': anchor });
    label.textContent = time(points[i].at);
    svg.append(label);
  });
  svg.append(s('path', { d: area, fill: 'var(--accent)', opacity: .12 }),
    s('path', { d: line, fill: 'none', stroke: 'var(--accent)', 'stroke-width': 2, 'stroke-linejoin': 'round' }), cursor, dot);

  const tip = h('div.tip', { hidden: true });
  const box = h('div.chart', { tabIndex: 0 }, svg, tip);
  let current = points.length - 1;
  const show = (i) => {
    current = Math.max(0, Math.min(points.length - 1, i));
    const p = points[current];
    for (const el of [cursor, dot]) el.setAttribute('visibility', 'visible');
    cursor.setAttribute('x1', x(current)); cursor.setAttribute('x2', x(current));
    dot.setAttribute('cx', x(current)); dot.setAttribute('cy', y(p.balance));
    tip.hidden = false;
    tip.replaceChildren(h('b', {}, money(p.balance, currency)), h('br'),
      `${p.change < 0 ? 'Refund' : 'Payment'} ${money(p.change, currency, { signDisplay: 'exceptZero' })}`, h('br'), h('span.dim', {}, time(p.at)));
    const at = svg.createSVGPoint(); at.x = x(current); at.y = y(p.balance);
    const screen = at.matrixTransform(svg.getScreenCTM()), frame = box.getBoundingClientRect();
    tip.style.left = `${Math.max(0, Math.min(screen.x - frame.left + 14, frame.width - tip.offsetWidth))}px`;
    tip.style.top = `${Math.max(0, screen.y - frame.top - tip.offsetHeight - 12)}px`;
  };
  const hide = () => { tip.hidden = true; for (const el of [cursor, dot]) el.setAttribute('visibility', 'hidden'); };
  svg.addEventListener('pointermove', (event) => {
    const at = svg.createSVGPoint(); at.x = event.clientX; at.y = event.clientY;
    const local = at.matrixTransform(svg.getScreenCTM().inverse());
    show(Math.round(((local.x - L) / (W - L - R)) * (points.length - 1)));
  });
  svg.addEventListener('pointerleave', hide);
  box.addEventListener('blur', hide);
  box.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowLeft') show(current - 1);
    if (event.key === 'ArrowRight') show(current + 1);
  });
  return box;
}
