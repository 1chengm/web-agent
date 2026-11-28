import type { PptFlexNode, RectPt } from '@/types/ppt';

export const SLIDE_WIDTH_PT = 960;
export const SLIDE_HEIGHT_PT = 540;

/**
 * Safe content box in 16:9 960x540pt coordinates, strictly matching backend PptLayoutSolverManager.
 */
export const SAFE_CONTENT_BOX: RectPt = Object.freeze({
  x: 48,
  y: 104,
  width: 864,
  height: 396,
});

const DEFAULT_GAP_PT = 16;

function clampNonNegative(value: number): number {
  return Number.isFinite(value) && value > 0 ? value : 0;
}

function applyPadding(rect: RectPt, paddingPt?: number): RectPt {
  const pad = clampNonNegative(paddingPt ?? 0);
  if (pad === 0) return rect;
  const maxPadX = Math.min(pad, rect.width / 2);
  const maxPadY = Math.min(pad, rect.height / 2);
  return {
    x: rect.x + maxPadX,
    y: rect.y + maxPadY,
    width: Math.max(0, rect.width - maxPadX * 2),
    height: Math.max(0, rect.height - maxPadY * 2),
  };
}

function normalizeRatios(rawRatios: number[] | undefined, count: number): number[] {
  if (count <= 0) return [];
  const resolved: number[] = [];
  for (let i = 0; i < count; i += 1) {
    const candidate = rawRatios?.[i];
    resolved.push(
      typeof candidate === 'number' && Number.isFinite(candidate) && candidate > 0
        ? candidate
        : 1,
    );
  }
  const sum = resolved.reduce((acc, v) => acc + v, 0);
  if (sum <= 0) {
    return Array.from({ length: count }, () => 1 / count);
  }
  return resolved.map((v) => v / sum);
}

function solveNode(
  node: PptFlexNode,
  box: RectPt,
  out: Record<string, RectPt>,
  depth: number,
): void {
  if (depth > 8) return;
  const inner = applyPadding(box, node.paddingPt);

  if (node.type === 'block') {
    if (node.blockId) {
      out[node.blockId] = {
        x: Math.round(inner.x * 100) / 100,
        y: Math.round(inner.y * 100) / 100,
        width: Math.round(inner.width * 100) / 100,
        height: Math.round(inner.height * 100) / 100,
      };
    }
    return;
  }

  const children = node.children ?? [];
  if (children.length === 0) return;

  const gap = clampNonNegative(node.gapPt ?? DEFAULT_GAP_PT);
  const totalGap = gap * Math.max(0, children.length - 1);
  const weights = normalizeRatios(node.ratios, children.length);

  if (node.type === 'row') {
    const usableW = Math.max(0, inner.width - totalGap);
    let cursorX = inner.x;
    for (let i = 0; i < children.length; i += 1) {
      const childW = usableW * weights[i];
      solveNode(
        children[i],
        {
          x: cursorX,
          y: inner.y,
          width: childW,
          height: inner.height,
        },
        out,
        depth + 1,
      );
      cursorX += childW + gap;
    }
    return;
  }

  // Default: column
  const usableH = Math.max(0, inner.height - totalGap);
  let cursorY = inner.y;
  for (let i = 0; i < children.length; i += 1) {
    const childH = usableH * weights[i];
    solveNode(
      children[i],
      {
        x: inner.x,
        y: cursorY,
        width: inner.width,
        height: childH,
      },
      out,
      depth + 1,
    );
    cursorY += childH + gap;
  }
}

/**
 * Pure 960x540pt Flex geometry solver strictly isomorphic to backend PptLayoutSolverManager.
 */
export function solveFlexLayout(
  root: PptFlexNode | null | undefined,
  container: RectPt = SAFE_CONTENT_BOX,
): Record<string, RectPt> {
  const out: Record<string, RectPt> = {};
  if (!root) return out;
  solveNode(root, container, out, 0);
  return out;
}

/**
 * Fallback stacked vertical layout if a slide arrives without a valid layoutTree.
 */
export function solveFallbackLayout(
  blockIds: string[],
  container: RectPt = SAFE_CONTENT_BOX,
): Record<string, RectPt> {
  if (blockIds.length === 0) return {};
  const root: PptFlexNode = {
    type: 'column',
    gapPt: DEFAULT_GAP_PT,
    ratios: blockIds.map(() => 1),
    children: blockIds.map((blockId) => ({ type: 'block', blockId })),
  };
  return solveFlexLayout(root, container);
}
