import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  collectWebElementSelection,
  createPreviewInspector,
  parseDataWaLoc,
} from '@/utils/previewInspector';
import type { WebElementSelection } from '@/types/selection';

function createMockIframe(html: string): {
  iframe: HTMLIFrameElement;
  doc: Document;
} {
  const doc = document.implementation.createHTMLDocument('preview');
  doc.body.innerHTML = html;

  const iframe = document.createElement('iframe');
  Object.defineProperty(iframe, 'contentDocument', {
    configurable: true,
    get: () => doc,
  });
  Object.defineProperty(iframe, 'contentWindow', {
    configurable: true,
    get: () => window,
  });

  return { iframe, doc };
}

describe('previewInspector (Same-Origin Iframe Dual-Layer Inspector)', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('parseDataWaLoc parses filePath:line:col and rejects invalid values', () => {
    expect(parseDataWaLoc('src/components/PricingCard.vue:18:5')).toEqual({
      filePath: 'src/components/PricingCard.vue',
      line: 18,
      column: 5,
    });
    expect(parseDataWaLoc('src/App.vue:42')).toEqual({
      filePath: 'src/App.vue',
      line: 42,
      column: null,
    });
    expect(parseDataWaLoc('')).toBeNull();
    expect(parseDataWaLoc('no-line')).toBeNull();
  });

  it('collectWebElementSelection walks up DOM to capture dual-layer data-wa-loc + data-wa-owner and trims snippets', () => {
    const { doc } = createMockIframe(`
      <section data-wa-owner="src/views/HomeView.vue:24:5" data-wa-loc="src/components/PricingCard.vue:2:3">
        <button id="cta-btn" data-wa-loc="src/components/PricingCard.vue:18:7" class="primary">
          <span>${'立即预约体验 '.repeat(30)}</span>
        </button>
      </section>
    `);

    const span = doc.querySelector('span')!;
    const sel = collectWebElementSelection(span, { siteId: 15, version: 3 });

    expect(sel.kind).toBe('web_element');
    expect(sel.siteId).toBe(15);
    expect(sel.version).toBe(3);
    expect(sel.filePath).toBe('src/components/PricingCard.vue');
    expect(sel.line).toBe(18);
    expect(sel.column).toBe(7);
    expect(sel.ownerFilePath).toBe('src/views/HomeView.vue');
    expect(sel.ownerLine).toBe(24);
    expect(sel.ownerColumn).toBe(5);
    expect(sel.tagName).toBe('span');
    expect(sel.textSnippet.length).toBeLessThanOrEqual(120);
    expect(sel.htmlSnippet.length).toBeLessThanOrEqual(600);
  });

  it('falls back cleanly to semantic DOM fingerprint when data-wa-loc is absent', () => {
    const { doc } = createMockIframe(`
      <main><button class="hero-cta">了解更多</button></main>
    `);
    const btn = doc.querySelector('button')!;
    const sel = collectWebElementSelection(btn, { siteId: 9, version: 1 });

    expect(sel.filePath).toBeNull();
    expect(sel.ownerFilePath).toBeNull();
    expect(sel.tagName).toBe('button');
    expect(sel.selector).toContain('button.hero-cta');
    expect(sel.textSnippet).toBe('了解更多');
  });

  it('intercepts click in capture phase, renders persistent #1..#5 boxes, updates on scroll/detach, and cleans up on detach()', () => {
    const { iframe, doc } = createMockIframe(`
      <div class="wrap">
        <button id="btn-a" data-wa-loc="src/App.vue:12:5">按钮 A</button>
        <button id="btn-b" data-wa-loc="src/App.vue:15:5">按钮 B</button>
      </div>
    `);

    const btnA = doc.getElementById('btn-a')!;
    let rectTop = 80;
    vi.spyOn(btnA, 'getBoundingClientRect').mockImplementation(
      () => new DOMRect(40, rectTop, 120, 36),
    );

    const nativeClickSpy = vi.fn();
    btnA.addEventListener('click', nativeClickSpy);

    const selected: WebElementSelection[] = [];
    const onEscape = vi.fn();

    const controller = createPreviewInspector(iframe, {
      siteId: 15,
      version: 2,
      onSelect: (t) => selected.push(t),
      onEscape,
    });
    expect(controller).not.toBeNull();

    controller!.setInspectActive(true);

    // Hover renders highlight box with file:line badge
    btnA.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
    const hoverBox = doc.querySelector<HTMLElement>('[data-wa-inspector-hover="true"]')!;
    const hoverBadge = doc.querySelector<HTMLElement>('[data-wa-inspector-badge="true"]')!;
    expect(hoverBox.style.display).toBe('block');
    expect(hoverBadge.textContent).toBe('<button> · App.vue:12');

    // Click is intercepted and does NOT trigger underlying button handler
    const clickEv = new MouseEvent('click', { bubbles: true, cancelable: true });
    btnA.dispatchEvent(clickEv);
    expect(clickEv.defaultPrevented).toBe(true);
    expect(nativeClickSpy).not.toHaveBeenCalled();
    expect(selected).toHaveLength(1);

    // Sync persistent #1 selection box
    controller!.syncSelections(selected);
    const selBox = doc.querySelector<HTMLElement>('[data-wa-selection-box="1"]')!;
    expect(selBox).not.toBeNull();
    expect(selBox.style.top).toBe('80px');
    expect(selBox.textContent).toBe('#1');

    // Scroll recalculates box position
    rectTop = 140;
    doc.dispatchEvent(new Event('scroll'));
    const updatedBox = doc.querySelector<HTMLElement>('[data-wa-selection-box="1"]')!;
    expect(updatedBox.style.top).toBe('140px');

    // Escape exits inspect mode
    doc.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(onEscape).toHaveBeenCalledTimes(1);

    // Removing the element from DOM cleans up its box on reposition
    btnA.remove();
    controller!.reposition();
    expect(doc.querySelector('[data-wa-selection-box="1"]')).toBeNull();

    // Detach removes overlay root completely
    controller!.detach();
    expect(doc.querySelector('[data-wa-inspector-root="true"]')).toBeNull();
  });

  it('handles cross-realm iframe elements (where target instanceof host Element is false) and Text node targets', () => {
    const { iframe, doc } = createMockIframe(`
      <header>
        <h1 id="hero-title" data-wa-loc="src/views/HomeView.vue:10:5">光影之间</h1>
      </header>
    `);
    const heading = doc.getElementById('hero-title')!;
    vi.spyOn(heading, 'getBoundingClientRect').mockReturnValue(new DOMRect(20, 40, 240, 48));

    // Simulate cross-realm iframe Element constructor mismatch: host instanceof Element returns false
    const originalHasInstance = Element[Symbol.hasInstance];
    Object.defineProperty(Element, Symbol.hasInstance, {
      configurable: true,
      value: () => false,
    });

    try {
      const selected: WebElementSelection[] = [];
      const controller = createPreviewInspector(iframe, {
        siteId: 14,
        version: 1,
        onSelect: (t) => selected.push(t),
      });
      expect(controller).not.toBeNull();
      controller!.setInspectActive(true);

      // Hover over the inner Text node
      const textNode = heading.firstChild!;
      textNode.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
      const hoverBox = doc.querySelector<HTMLElement>('[data-wa-inspector-hover="true"]')!;
      expect(hoverBox.style.display).toBe('block');

      // Click the heading even though instanceof Element === false
      const clickEv = new MouseEvent('click', { bubbles: true, cancelable: true });
      heading.dispatchEvent(clickEv);
      expect(clickEv.defaultPrevented).toBe(true);
      expect(selected).toHaveLength(1);
      expect(selected[0].filePath).toBe('src/views/HomeView.vue');
      expect(selected[0].line).toBe(10);
      expect(selected[0].textSnippet).toBe('光影之间');

      controller!.detach();
    } finally {
      Object.defineProperty(Element, Symbol.hasInstance, {
        configurable: true,
        value: originalHasInstance,
      });
    }
  });

  it('catches SecurityError gracefully when iframe is cross-origin', () => {
    const iframe = document.createElement('iframe');
    Object.defineProperty(iframe, 'contentDocument', {
      get: () => {
        throw new DOMException('Blocked a frame with origin', 'SecurityError');
      },
    });
    const onError = vi.fn();
    const controller = createPreviewInspector(iframe, {
      siteId: 1,
      version: 1,
      onSelect: vi.fn(),
      onError,
    });
    expect(controller).toBeNull();
    expect(onError).toHaveBeenCalledTimes(1);
  });
});
