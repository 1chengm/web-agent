<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue';

const props = withDefaults(
  defineProps<{
    /** Compact variant omits the right-side boundary plot (used on centered single-card views) */
    variant?: 'split' | 'centered';
  }>(),
  {
    variant: 'split',
  },
);

const canvasRef = ref<HTMLCanvasElement | null>(null);
let resizeObserver: ResizeObserver | null = null;
let themeObserver: MutationObserver | null = null;
let mediaQuery: MediaQueryList | null = null;

// Deterministic smooth 2D topographic field for Furrow-style contour lines
function fieldHeight(nx: number, ny: number): number {
  const ridge1 = Math.sin(nx * 3.1 + ny * 1.45) * 0.42;
  const ridge2 = Math.cos(nx * 2.2 - ny * 2.8 + 0.7) * 0.34;
  const dome =
    Math.exp(-((nx - 0.64) * (nx - 0.64) * 5.2 + (ny - 0.36) * (ny - 0.36) * 6.5)) * 0.72;
  const valley =
    -Math.exp(-((nx - 0.28) * (nx - 0.28) * 4.5 + (ny - 0.74) * (ny - 0.74) * 5.5)) * 0.44;
  const swell = Math.sin(nx * 5.4 + 0.5) * Math.cos(ny * 4.2 - 0.3) * 0.14;
  return ridge1 + ridge2 + dome + valley + swell;
}

function resolveColor(el: HTMLElement, token: string, fallback: string): string {
  const val = getComputedStyle(el).getPropertyValue(token).trim();
  return val || fallback;
}

function drawSurvey(): void {
  const canvas = canvasRef.value;
  if (!canvas || typeof window === 'undefined') return;
  const parent = canvas.parentElement;
  if (!parent) return;

  let ctx: CanvasRenderingContext2D | null = null;
  try {
    ctx = canvas.getContext('2d');
  } catch {
    return;
  }
  if (!ctx) return;

  const rect = parent.getBoundingClientRect();
  const width = Math.max(320, Math.round(rect.width || window.innerWidth || 1280));
  const height = Math.max(480, Math.round(rect.height || window.innerHeight || 800));
  const dpr = Math.min(window.devicePixelRatio || 1, 2);

  if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
  }
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, width, height);

  const contourColor = resolveColor(parent, '--fr-contour', '#9f7f63');
  const waterColor = resolveColor(parent, '--fr-water', '#6f8ea4');
  const hedgeColor = resolveColor(parent, '--fr-hedge', '#4a7a5c');
  const accentColor = resolveColor(parent, '--fr-accent', '#f06423');
  const inkColor = resolveColor(parent, '--fr-ink', '#1e1c1a');
  const sheetColor = resolveColor(parent, '--fr-sheet', '#fdfcf9');

  // 1. Subtle paper grain flecks (deterministic pseudo-random so resize never flickers)
  ctx.save();
  ctx.fillStyle = inkColor;
  ctx.globalAlpha = 0.028;
  let seed = 1337;
  const grainCount = Math.min(900, Math.floor((width * height) / 1400));
  for (let i = 0; i < grainCount; i += 1) {
    seed = (seed * 16807) % 2147483647;
    const gx = (seed / 2147483647) * width;
    seed = (seed * 16807) % 2147483647;
    const gy = (seed / 2147483647) * height;
    ctx.fillRect(gx, gy, 1.1, 1.1);
  }
  ctx.restore();

  // 2. Marching-squares topographic contour lines
  const cols = Math.min(96, Math.max(48, Math.round(width / 16)));
  const rows = Math.min(64, Math.max(32, Math.round(height / 16)));
  const cellW = width / cols;
  const cellH = height / rows;
  const grid: number[] = new Array((cols + 1) * (rows + 1));

  for (let r = 0; r <= rows; r += 1) {
    const ny = r / rows;
    for (let c = 0; c <= cols; c += 1) {
      grid[r * (cols + 1) + c] = fieldHeight(c / cols, ny);
    }
  }

  const levels = 15;
  const minH = -0.95;
  const maxH = 1.25;
  const stepH = (maxH - minH) / levels;

  ctx.save();
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';

  for (let lv = 0; lv <= levels; lv += 1) {
    const threshold = minH + lv * stepH;
    const isIndexLine = lv % 4 === 0;
    ctx.beginPath();
    ctx.strokeStyle = contourColor;
    ctx.globalAlpha = isIndexLine ? 0.34 : 0.17;
    ctx.lineWidth = isIndexLine ? 1.15 : 0.7;

    let labelX = -1;
    let labelY = -1;

    for (let r = 0; r < rows; r += 1) {
      for (let c = 0; c < cols; c += 1) {
        const v0 = grid[r * (cols + 1) + c];
        const v1 = grid[r * (cols + 1) + c + 1];
        const v2 = grid[(r + 1) * (cols + 1) + c + 1];
        const v3 = grid[(r + 1) * (cols + 1) + c];

        const idx =
          (v0 >= threshold ? 8 : 0) |
          (v1 >= threshold ? 4 : 0) |
          (v2 >= threshold ? 2 : 0) |
          (v3 >= threshold ? 1 : 0);
        if (idx === 0 || idx === 15) continue;

        const x = c * cellW;
        const y = r * cellH;
        const interp = (a: number, b: number) => {
          const d = b - a;
          return Math.abs(d) < 1e-6 ? 0.5 : (threshold - a) / d;
        };

        const top: [number, number] = [x + interp(v0, v1) * cellW, y];
        const right: [number, number] = [x + cellW, y + interp(v1, v2) * cellH];
        const bottom: [number, number] = [x + interp(v3, v2) * cellW, y + cellH];
        const left: [number, number] = [x, y + interp(v0, v3) * cellH];

        const segs: [[number, number], [number, number]][] = [];
        switch (idx) {
          case 1:
          case 14:
            segs.push([left, bottom]);
            break;
          case 2:
          case 13:
            segs.push([bottom, right]);
            break;
          case 3:
          case 12:
            segs.push([left, right]);
            break;
          case 4:
          case 11:
            segs.push([top, right]);
            break;
          case 5:
            segs.push([left, top], [bottom, right]);
            break;
          case 6:
          case 9:
            segs.push([top, bottom]);
            break;
          case 7:
          case 8:
            segs.push([left, top]);
            break;
          case 10:
            segs.push([top, right], [left, bottom]);
            break;
        }

        for (const [p1, p2] of segs) {
          ctx.moveTo(p1[0], p1[1]);
          ctx.lineTo(p2[0], p2[1]);
          if (isIndexLine && labelX < 0 && p1[0] > width * 0.42 && p1[0] < width * 0.9 && p1[1] > 48 && p1[1] < height - 60) {
            labelX = p1[0];
            labelY = p1[1];
          }
        }
      }
    }
    ctx.stroke();

    if (isIndexLine && labelX > 0) {
      ctx.save();
      ctx.fillStyle = contourColor;
      ctx.globalAlpha = 0.55;
      ctx.font = '500 10px "Red Hat Mono", ui-monospace, monospace';
      ctx.fillText(String(200 + lv * 25), labelX + 4, labelY - 3);
      ctx.restore();
    }
  }
  ctx.restore();

  // 3. Soft slate water contour stream along the lower margin
  ctx.save();
  ctx.beginPath();
  ctx.moveTo(-20, height * 0.89);
  ctx.bezierCurveTo(
    width * 0.22,
    height * 0.83,
    width * 0.48,
    height * 0.93,
    width * 0.78,
    height * 0.85,
  );
  ctx.quadraticCurveTo(width * 0.92, height * 0.81, width + 20, height * 0.86);
  ctx.strokeStyle = waterColor;
  ctx.globalAlpha = 0.45;
  ctx.lineWidth = 2;
  ctx.stroke();
  ctx.restore();

  // 4. Holding boundary polygon edged in tangerine + dotted hedge & trajectory (desktop split view)
  if (props.variant === 'split' && width >= 960) {
    const poly: [number, number][] = [
      [width * 0.46, height * 0.14],
      [width * 0.63, height * 0.08],
      [width * 0.92, height * 0.16],
      [width * 0.95, height * 0.82],
      [width * 0.51, height * 0.78],
      [width * 0.44, height * 0.46],
    ];

    ctx.save();
    ctx.beginPath();
    poly.forEach(([px, py], i) => {
      if (i === 0) ctx.moveTo(px, py);
      else ctx.lineTo(px, py);
    });
    ctx.closePath();

    // Soft tangerine outer title-plan halo
    ctx.strokeStyle = accentColor;
    ctx.globalAlpha = 0.24;
    ctx.lineWidth = 5;
    ctx.stroke();

    // Crisp dotted hedge inner boundary
    ctx.setLineDash([2.5, 4]);
    ctx.strokeStyle = hedgeColor;
    ctx.globalAlpha = 0.55;
    ctx.lineWidth = 1.25;
    ctx.stroke();
    ctx.setLineDash([]);

    // Internal parcel division line
    ctx.beginPath();
    ctx.moveTo(width * 0.45, height * 0.45);
    ctx.lineTo(width * 0.93, height * 0.48);
    ctx.strokeStyle = inkColor;
    ctx.globalAlpha = 0.18;
    ctx.lineWidth = 1;
    ctx.stroke();

    // Subtle dashed workspace branch trajectory curve
    ctx.beginPath();
    ctx.moveTo(width * 0.50, height * 0.36);
    ctx.quadraticCurveTo(width * 0.55, height * 0.22, width * 0.66, height * 0.19);
    ctx.setLineDash([5, 5]);
    ctx.strokeStyle = inkColor;
    ctx.globalAlpha = 0.52;
    ctx.lineWidth = 1.4;
    ctx.stroke();
    ctx.setLineDash([]);

    // Origin open node ring
    ctx.beginPath();
    ctx.arc(width * 0.66, height * 0.19, 3.2, 0, Math.PI * 2);
    ctx.fillStyle = sheetColor;
    ctx.fill();
    ctx.strokeStyle = inkColor;
    ctx.globalAlpha = 0.75;
    ctx.lineWidth = 1.5;
    ctx.stroke();

    // Active tangerine node pin
    ctx.beginPath();
    ctx.arc(width * 0.50, height * 0.36, 6.5, 0, Math.PI * 2);
    ctx.fillStyle = accentColor;
    ctx.globalAlpha = 0.92;
    ctx.fill();
    ctx.beginPath();
    ctx.arc(width * 0.50, height * 0.36, 2.2, 0, Math.PI * 2);
    ctx.fillStyle = inkColor;
    ctx.globalAlpha = 0.9;
    ctx.fill();

    ctx.restore();
  }

  // 5. Two delicate paper fold creases (vertical & horizontal)
  ctx.save();
  const foldX = Math.round(width * 0.71) + 0.5;
  const foldY = Math.round(height * 0.45) + 0.5;

  ctx.strokeStyle = inkColor;
  ctx.globalAlpha = 0.06;
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(foldX, 0);
  ctx.lineTo(foldX, height);
  ctx.moveTo(0, foldY);
  ctx.lineTo(width, foldY);
  ctx.stroke();

  ctx.strokeStyle = sheetColor;
  ctx.globalAlpha = 0.45;
  ctx.beginPath();
  ctx.moveTo(foldX + 1, 0);
  ctx.lineTo(foldX + 1, height);
  ctx.moveTo(0, foldY + 1);
  ctx.lineTo(width, foldY + 1);
  ctx.stroke();
  ctx.restore();
}

onMounted(() => {
  drawSurvey();

  if (typeof ResizeObserver !== 'undefined' && canvasRef.value?.parentElement) {
    resizeObserver = new ResizeObserver(() => {
      drawSurvey();
    });
    resizeObserver.observe(canvasRef.value.parentElement);
  }

  if (typeof MutationObserver !== 'undefined' && typeof document !== 'undefined') {
    themeObserver = new MutationObserver(() => {
      drawSurvey();
    });
    themeObserver.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['data-color-scheme'],
    });
  }

  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    mediaQuery = window.matchMedia('(prefers-color-scheme: dark)');
    mediaQuery.addEventListener?.('change', drawSurvey);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  themeObserver?.disconnect();
  mediaQuery?.removeEventListener?.('change', drawSurvey);
});
</script>

<template>
  <canvas
    ref="canvasRef"
    aria-hidden="true"
    class="pointer-events-none absolute inset-0 h-full w-full"
  />
</template>
