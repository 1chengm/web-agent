import { afterEach, describe, expect, it, vi } from 'vitest';
import { createPreviewInspector, parseDataWaLoc } from '@/utils/previewInspector';

describe('previewInspector (postMessage Visual Element Inspector)', () => {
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

  it('drives inspect lifecycle over postMessage and rejects untrusted origins or wrong nonces', () => {
    const iframe = document.createElement('iframe');
    iframe.setAttribute('src', 'https://sandbox.epsilon.beauty/sites-preview/1/15/v2/');
    const postMessage = vi.fn();
    const fakeChildWin = { postMessage } as unknown as Window;
    Object.defineProperty(iframe, 'contentWindow', {
      configurable: true,
      get: () => fakeChildWin,
    });

    const onSelect = vi.fn();
    const onEscape = vi.fn();
    const controller = createPreviewInspector(iframe, {
      siteId: 15,
      version: 2,
      targetOrigin: 'https://sandbox.epsilon.beauty',
      onSelect,
      onEscape,
    });

    expect(controller).not.toBeNull();
    expect(postMessage).toHaveBeenCalledTimes(1);
    const [initPayload, initOrigin] = postMessage.mock.calls[0];
    expect(initOrigin).toBe('https://sandbox.epsilon.beauty');
    expect(initPayload.channel).toBe('wa-preview-inspector');
    expect(initPayload.type).toBe('init');
    const nonce = initPayload.nonce as string;
    expect(nonce).toBeTruthy();

    controller!.setInspectActive(true);
    expect(postMessage).toHaveBeenLastCalledWith(
      expect.objectContaining({ channel: 'wa-preview-inspector', nonce, type: 'set_active', active: true }),
      'https://sandbox.epsilon.beauty',
    );

    // Reject forged origin and mismatched nonce
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://evil.example',
        source: fakeChildWin,
        data: { channel: 'wa-preview-inspector', nonce, type: 'escape' },
      }),
    );
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        source: fakeChildWin,
        data: { channel: 'wa-preview-inspector', nonce: 'wrong-nonce', type: 'escape' },
      }),
    );
    expect(onEscape).not.toHaveBeenCalled();

    // Accept valid origin + nonce selection & escape
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        source: fakeChildWin,
        data: {
          channel: 'wa-preview-inspector',
          nonce,
          type: 'select',
          target: {
            filePath: 'src/views/HomeView.vue',
            line: 22,
            column: 5,
            tagName: 'button',
            selector: 'button.cta',
            textSnippet: '立即体验',
            htmlSnippet: '<button class="cta">立即体验</button>',
            computedStyles: { color: 'rgb(255, 255, 255)' },
          },
        },
      }),
    );
    expect(onSelect).toHaveBeenCalledTimes(1);
    expect(onSelect.mock.calls[0][0]).toMatchObject({
      kind: 'web_element',
      siteId: 15,
      version: 2,
      filePath: 'src/views/HomeView.vue',
      line: 22,
      textSnippet: '立即体验',
    });

    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        source: fakeChildWin,
        data: { channel: 'wa-preview-inspector', nonce, type: 'escape' },
      }),
    );
    expect(onEscape).toHaveBeenCalledTimes(1);

    controller!.detach();
    expect(postMessage).toHaveBeenLastCalledWith(
      expect.objectContaining({ channel: 'wa-preview-inspector', nonce, type: 'detach' }),
      'https://sandbox.epsilon.beauty',
    );
  });

  it('calls onError and returns null when iframe has no reachable contentWindow or origin', () => {
    const iframe = document.createElement('iframe');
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
