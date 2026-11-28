import { describe, expect, it } from 'vitest';
import {
  SAFE_CONTENT_BOX,
  SLIDE_HEIGHT_PT,
  SLIDE_WIDTH_PT,
  solveFallbackLayout,
  solveFlexLayout,
} from '@/utils/pptFlexSolver';
import type { PptFlexNode } from '@/types/ppt';

describe('pptFlexSolver (960x540pt isomorphic Flex geometry solver)', () => {
  it('solves two-column row inside safe content box with exact gap and bounds', () => {
    const root: PptFlexNode = {
      type: 'row',
      gapPt: 20,
      ratios: [1, 1],
      children: [
        { type: 'block', blockId: 'left_b' },
        { type: 'block', blockId: 'right_b' },
      ],
    };

    const rects = solveFlexLayout(root);
    const left = rects.left_b;
    const right = rects.right_b;

    expect(left).toBeDefined();
    expect(right).toBeDefined();
    expect(left.x).toBe(SAFE_CONTENT_BOX.x);
    expect(left.y).toBe(SAFE_CONTENT_BOX.y);
    expect(left.width).toBeCloseTo(422, 1);
    expect(right.width).toBeCloseTo(422, 1);
    expect(left.x + left.width + 20).toBeCloseTo(right.x, 1);
    expect(right.x + right.width).toBeLessThanOrEqual(SLIDE_WIDTH_PT);
    expect(left.y + left.height).toBeLessThanOrEqual(SLIDE_HEIGHT_PT);
  });

  it('solves nested row/column ratios and paddingPt accurately', () => {
    const root: PptFlexNode = {
      type: 'column',
      gapPt: 16,
      paddingPt: 8,
      ratios: [1, 3],
      children: [
        { type: 'block', blockId: 'kpi_top' },
        {
          type: 'row',
          gapPt: 12,
          ratios: [2, 1],
          children: [
            { type: 'block', blockId: 'chart_main' },
            { type: 'block', blockId: 'bullets_side' },
          ],
        },
      ],
    };

    const rects = solveFlexLayout(root);
    expect(rects.kpi_top.x).toBe(56);
    expect(rects.kpi_top.y).toBe(112);
    expect(rects.kpi_top.width).toBe(848);

    // Chart is 2x wider than bullets_side
    expect(rects.chart_main.width / rects.bullets_side.width).toBeCloseTo(2, 2);
    expect(rects.chart_main.y).toBeCloseTo(rects.kpi_top.y + rects.kpi_top.height + 16, 1);
    expect(rects.bullets_side.x + rects.bullets_side.width).toBeCloseTo(56 + 848, 1);
  });

  it('handles missing ratios gracefully and provides fallback stacked layout', () => {
    const rects = solveFallbackLayout(['b1', 'b2']);
    expect(rects.b1.height).toBeCloseTo(rects.b2.height, 1);
    expect(rects.b2.y).toBeCloseTo(rects.b1.y + rects.b1.height + 16, 1);
    expect(solveFlexLayout(null)).toEqual({});
  });
});
