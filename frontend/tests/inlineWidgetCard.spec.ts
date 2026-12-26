import { afterEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import InlineWidgetCard from '@/components/InlineWidgetCard.vue';
import type { ArtifactBlock } from '@/types/message';
import { buildRenderSegments, describeToolCall, ensureTrailingSlash } from '@/utils/blocks';
import {
  buildWidgetSrcdoc,
  clampWidgetHeight,
  getSandboxOrigin,
  WIDGET_CHANNEL,
} from '@/utils/widgetSandbox';

function makeWidgetBlock(overrides?: Partial<ArtifactBlock>): ArtifactBlock {
  return {
    type: 'artifact',
    artifactId: 90001,
    kind: 'inline_widget',
    status: 'ready',
    title: '房贷月供对比计算器',
    meta: {
      widgetType: 'html',
      heightHint: 360,
      code: '<div><h3>计算器</h3><button onclick="window.waBridge.sendPrompt(\'分析提前还款\')">分析</button></div>',
    },
    ...overrides,
  };
}

describe('InlineWidgetCard & widgetSandbox (Chat Mode Route B Dual-Mode Isolation)', () => {
  afterEach(() => {
    delete window.__EPSILON_RUNTIME__;
    vi.restoreAllMocks();
  });

  it('builds srcdoc with strict zero-network CSP and waBridge hooks', () => {
    const html = buildWidgetSrcdoc(
      '<div>Hello Widget</div>',
      'light',
      { '--wa-brand': '#4d6bfe', '--wa-bg-surface': '#ffffff' },
      'tok-123',
    );
    expect(html).toContain("default-src 'none'");
    expect(html).toContain("connect-src 'none'");
    expect(html).toContain("form-action 'none'");
    expect(html).toContain('img-src data: blob:');
    expect(html).toContain('window.waBridge=Object.freeze');
    expect(html).toContain('Hello Widget');
    expect(clampWidgetHeight(50)).toBe(160);
    expect(clampWidgetHeight(2000)).toBe(640);
  });

  it('uses opaque-origin srcdoc sandbox WITHOUT allow-same-origin when sandboxOrigin is unset', () => {
    window.__EPSILON_RUNTIME__ = { sandboxOrigin: '' };
    expect(getSandboxOrigin()).toBe('');

    const wrapper = mount(InlineWidgetCard, {
      props: {
        block: makeWidgetBlock(),
        canPromoteToTask: true,
      },
    });

    const iframe = wrapper.get('[data-testid="widget-sandbox-iframe"]');
    expect(iframe.attributes('sandbox')).toBe('allow-scripts allow-forms');
    expect(iframe.attributes('sandbox')).not.toContain('allow-same-origin');
    expect(iframe.attributes('srcdoc')).toContain("connect-src 'none'");
    expect(wrapper.get('[data-testid="widget-sandbox-badge"]').text()).toContain('隔离沙箱');

    // Toggle source view (safe zero v-html code display)
    wrapper.unmount();
  });

  it('uses cross-origin double-sandbox proxy URL when runtime sandboxOrigin is configured', () => {
    window.__EPSILON_RUNTIME__ = { sandboxOrigin: 'https://sandbox.epsilon.beauty' };
    expect(getSandboxOrigin()).toBe('https://sandbox.epsilon.beauty');

    const wrapper = mount(InlineWidgetCard, {
      props: {
        block: makeWidgetBlock(),
        canPromoteToTask: true,
      },
    });

    const iframe = wrapper.get('[data-testid="widget-sandbox-iframe"]');
    const src = iframe.attributes('src') ?? '';
    expect(src).toMatch(/^https:\/\/sandbox\.epsilon\.beauty\/widget-proxy\.html\?t=/);
    expect(iframe.attributes('sandbox')).toBe('allow-scripts allow-same-origin allow-forms');
    expect(wrapper.get('[data-testid="widget-sandbox-badge"]').text()).toContain('跨源沙箱');

    wrapper.unmount();
  });

  it('validates postMessage token and handles resize, send_prompt, and promote-task events', async () => {
    window.__EPSILON_RUNTIME__ = { sandboxOrigin: 'https://sandbox.epsilon.beauty' };

    const wrapper = mount(InlineWidgetCard, {
      props: {
        block: makeWidgetBlock(),
        canPromoteToTask: true,
      },
    });

    const iframe = wrapper.get('[data-testid="widget-sandbox-iframe"]');
    const src = iframe.attributes('src') ?? '';
    const token = new URL(src).searchParams.get('t');
    expect(token).toBeTruthy();

    // Forged token or wrong origin must be ignored
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://evil.example',
        data: { channel: WIDGET_CHANNEL, token, type: 'send_prompt', payload: { text: '恶意追问' } },
      }),
    );
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        data: { channel: WIDGET_CHANNEL, token: 'wrong-token', type: 'send_prompt', payload: { text: '伪造Token' } },
      }),
    );
    expect(wrapper.emitted('send-prompt')).toBeUndefined();

    // Valid origin + valid token triggers resize and send-prompt
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        data: { channel: WIDGET_CHANNEL, token, type: 'resize', payload: { height: 512 } },
      }),
    );
    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://sandbox.epsilon.beauty',
        data: { channel: WIDGET_CHANNEL, token, type: 'send_prompt', payload: { text: '按当前参数分析提前还款' } },
      }),
    );
    await wrapper.vm.$nextTick();

    expect(iframe.attributes('style')).toContain('height: 512px');
    expect(wrapper.emitted('send-prompt')?.[0]).toEqual(['按当前参数分析提前还款']);

    await wrapper.get('[data-testid="widget-promote-task-btn"]').trigger('click');
    expect(wrapper.emitted('promote-task')?.[0]?.[0]).toMatchObject({
      title: '房贷月供对比计算器',
    });

    wrapper.unmount();
  });

  it('preserves query parameters in ensureTrailingSlash and segments inline_widget blocks cleanly', () => {
    expect(
      ensureTrailingSlash('https://sandbox.epsilon.beauty/sites-preview/1/15/v2?v=2#top'),
    ).toBe('https://sandbox.epsilon.beauty/sites-preview/1/15/v2/?v=2#top');
    expect(ensureTrailingSlash('/sites/1/15')).toBe('/sites/1/15/');

    const segments = buildRenderSegments([
      {
        type: 'tool_call',
        callId: 'c1',
        name: 'render_interactive_widget',
        args: { title: '复利计算器' },
        status: 'success',
      },
      makeWidgetBlock(),
      { type: 'text', source: 'main', text: '拖动滑块即可实时对比月供变化。' },
    ]);
    expect(segments.map((s) => s.kind)).toEqual(['execution_chain', 'inline_widget', 'text']);
    expect(
      describeToolCall({
        type: 'tool_call',
        callId: 'c1',
        name: 'render_interactive_widget',
        args: { title: '复利计算器' },
      }),
    ).toMatchObject({
      label: '生成交互式组件',
      target: '复利计算器',
    });
  });
});
