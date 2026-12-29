// Guilloché: the fine interlaced line patterns engraved on banknotes.
// Each payment's pattern is calculated from its ID, so no two payments look the same.

function randomFrom(text) {
  let state = 2166136261;
  for (const char of text) state = Math.imul(state ^ char.charCodeAt(0), 16777619);
  return () => {
    state = Math.imul(state ^ (state >>> 15), 2246822507) + 0x9e3779b9;
    return ((state ^ (state >>> 13)) >>> 0) / 4294967296;
  };
}

const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

export function drawRosette(canvas, seed, phase = 0) {
  const size = canvas.clientWidth;
  if (!size) return;
  const scale = Math.min(devicePixelRatio, 2);
  if (canvas.width !== Math.round(size * scale)) canvas.width = canvas.height = Math.round(size * scale);
  const ctx = canvas.getContext('2d');
  ctx.setTransform(scale, 0, 0, scale, 0, 0);
  ctx.clearRect(0, 0, size, size);
  ctx.translate(size / 2, size / 2);
  ctx.lineWidth = .7;

  const random = randomFrom(seed);
  const colors = [css('--accent'), css('--warm'), css('--accent')];
  colors.forEach((color, ring) => {
    const petals = 5 + Math.floor(random() * 9);
    const detail = petals * (2 + Math.floor(random() * 3));
    const depth = .12 + random() * .2;
    const radius = size * (.44 - ring * .13);
    const lines = 16;
    ctx.strokeStyle = color;
    for (let line = 0; line < lines; line++) {
      const shift = (line / lines) * Math.PI * 2;
      ctx.globalAlpha = .28 + .4 * (line / lines);
      ctx.beginPath();
      for (let i = 0; i <= 420; i++) {
        const angle = (i / 420) * Math.PI * 2;
        const wave = depth * Math.sin(petals * angle + shift + phase)
          + depth * .4 * Math.cos(detail * angle - shift + phase * 1.7);
        const r = radius * (.74 + wave);
        ctx.lineTo(Math.cos(angle) * r, Math.sin(angle) * r);
      }
      ctx.stroke();
    }
  });
}

/** Draws once, or slowly turns the pattern while it is on screen. */
export function rosette(seed, animate = false) {
  const canvas = document.createElement('canvas');
  canvas.setAttribute('aria-hidden', 'true');
  const still = !animate || matchMedia('(prefers-reduced-motion: reduce)').matches;
  let last = 0;
  const frame = (now) => {
    if (last && !canvas.isConnected) return;
    if (now - last > 40 || !last) { drawRosette(canvas, seed, still ? 0 : now / 5200); last = now || 1; }
    if (!still) requestAnimationFrame(frame);
  };
  requestAnimationFrame(frame);
  addEventListener('theme', () => canvas.isConnected && drawRosette(canvas, seed));
  return canvas;
}
