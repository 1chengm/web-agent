import { beforeEach, describe, expect, it } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useSelectionStore } from '@/stores/selection';
import { MAX_VISUAL_SELECTIONS, type PptBlockSelection, type WebElementSelection } from '@/types/selection';

function makeWebTarget(idx: number): WebElementSelection {
  return {
    kind: 'web_element',
    siteId: 15,
    version: 3,
    filePath: 'src/App.vue',
    line: 10 + idx,
    column: 5,
    tagName: 'button',
    selector: `button.cta-${idx}`,
    textSnippet: `按钮 ${idx}`,
    htmlSnippet: `<button class="cta-${idx}">按钮 ${idx}</button>`,
    computedStyles: { color: '#ffffff' },
  };
}

function makePptTarget(idx: number): PptBlockSelection {
  return {
    kind: 'ppt_block',
    deckId: 88,
    pageIndex: 2,
    blockId: `blk_${idx}`,
    blockType: 'bullets',
    textSnippet: `要点 ${idx}`,
  };
}

describe('useSelectionStore', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  it('deduplicates targets by stable key and enforces MAX_VISUAL_SELECTIONS (5)', () => {
    const store = useSelectionStore();

    for (let i = 1; i <= MAX_VISUAL_SELECTIONS; i += 1) {
      expect(store.addTarget(makeWebTarget(i))).toBe(true);
    }
    expect(store.count).toBe(5);
    expect(store.isFull).toBe(true);

    // Duplicate updates in place without exceeding cap
    expect(store.addTarget(makeWebTarget(2))).toBe(true);
    expect(store.count).toBe(5);

    // 6th distinct target is rejected with limitNotice
    expect(store.addTarget(makePptTarget(6))).toBe(false);
    expect(store.count).toBe(5);
    expect(store.limitNotice).toContain('5');
  });

  it('supports toggleTarget, removeTarget, clear, and reset', () => {
    const store = useSelectionStore();
    store.setInspectMode(true);

    const ppt = makePptTarget(1);
    expect(store.toggleTarget(ppt)).toBe('added');
    expect(store.count).toBe(1);

    expect(store.toggleTarget(ppt)).toBe('removed');
    expect(store.count).toBe(0);

    store.addTarget(makeWebTarget(1));
    store.addTarget(makePptTarget(2));
    store.removeTarget(0);
    expect(store.count).toBe(1);
    expect(store.targets[0].kind).toBe('ppt_block');

    store.clear();
    expect(store.count).toBe(0);
    expect(store.inspectMode).toBe(true);

    store.addTarget(makeWebTarget(1));
    store.reset();
    expect(store.count).toBe(0);
    expect(store.inspectMode).toBe(false);
  });
});
