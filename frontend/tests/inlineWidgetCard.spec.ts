import { afterEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import InlineWidgetCard from '@/components/InlineWidgetCard.vue';
import type { ArtifactBlock } from '@/types/message';
import { buildRenderSegments, describeToolCall, ensureTrailingSlash } from '@/utils/blocks';
import {
  buildWidgetSrcdoc,
  buildWidgetStreamingSrcdoc,
  clampWidgetHeight,
  extractStreamingWidgetParts,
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

describe('InlineWidgetCard & widgetSandbox (Minimal UI + Streaming + Dual-Mode Isolation)', () => {
  afterEach(() => {
    delete window.__EPSILON_RUNTIME__;
    vi.restoreAllMocks();
  });

  it('builds srcdoc and streaming parts safely without leaking partial scripts or tags', () => {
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

    const parts = extractStreamingWidgetParts(
      '<style>.card{color:red}</style><div class="card"><h3>refactor</h3><script>alert(1)',
    );
    expect(parts.styles).toBe('.card{color:red}');
    expect(parts.bodyHtml).toBe('<div class="card"><h3>refactor</h3>');

    const incompleteTag = extractStreamingWidgetParts('<div class="a">ok</div><button cla');
    expect(incompleteTag.bodyHtml).toBe('<div class="a">ok</div>');

    const shell = buildWidgetStreamingSrcdoc('dark', {}, 'tok-s');
    expect(shell).toContain('wa-live-style');
    expect(shell).toContain('wa-live-root');
    expect(shell).toContain('stream_patch');
  });

  it('renders minimal chrome (only Task arrow, no preview/source/copy/fullscreen/badge) and opaque-origin srcdoc locally', () => {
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

    expect(wrapper.find('[data-testid="widget-sandbox-badge"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="widget-tab-preview"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="widget-tab-code"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="widget-copy-btn"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="widget-fullscreen-btn"]').exists()).toBe(false);
    expect(wrapper.get('[data-testid="widget-promote-task-btn"]').text()).toBe('Task');

    wrapper.unmount();
  });

  it('shows streaming skeleton first, then live preview iframe, then ready state with Task trigger', async () => {
    window.__EPSILON_RUNTIME__ = { sandboxOrigin: '' };

    const wrapper = mount(InlineWidgetCard, {
      props: {
        block: makeWidgetBlock({
          status: 'generating',
          meta: { stage: 'streaming', code: '<style>.a{color:blue}</style>' },
        }),
        canPromoteToTask: true,
      },
    });

    expect(wrapper.find('[data-testid="widget-streaming-indicator"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="widget-streaming-skeleton"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="widget-promote-task-btn"]').exists()).toBe(false);

    await wrapper.setProps({
      block: makeWidgetBlock({
        status: 'generating',
        meta: { stage: 'streaming', code: '<style>.a{color:blue}</style><div><h3>refactor</h3></div>' },
      }),
    });

    expect(wrapper.find('[data-testid="widget-streaming-skeleton"]').exists()).toBe(false);
    const liveIframe = wrapper.get('[data-testid="widget-sandbox-iframe"]');
    expect(liveIframe.attributes('srcdoc')).toContain('wa-live-root');

    await wrapper.setProps({ block: makeWidgetBlock({ status: 'ready' }) });
    expect(wrapper.find('[data-testid="widget-streaming-indicator"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="widget-promote-task-btn"]').exists()).toBe(true);

    wrapper.unmount();
  });

  it('uses cross-origin proxy, validates postMessage token, and emits concise promote-task payload', async () => {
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

    const token = new URL(src).searchParams.get('t');
    expect(token).toBeTruthy();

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
    expect(wrapper.emitted('promote-task')?.[0]).toEqual([
      { title: '房贷月供对比计算器' },
    ]);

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
