import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import CodeViewer from '@/components/CodeViewer.vue';
import MarkdownContent from '@/components/MarkdownContent.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { parseMarkdownBlocks } from '@/utils/markdown';
import { makeTestUser } from './helpers/user';

describe('Modern UI Features: Safe Markdown, Theme Toggle, Viewport Switcher & Reload Turn Resume', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    localStorage.clear();
    sessionStorage.clear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    localStorage.clear();
    sessionStorage.clear();
  });

  it('parseMarkdownBlocks & MarkdownContent safely render headings, lists, code blocks and reject unsafe links', () => {
    const md = [
      '## 架构概览',
      '支持 **JWT** 与 `HttpOnly` Cookie，参见 [官方文档](https://example.com) 与 [危险链接](javascript:alert(1))。',
      '',
      '- 模块一：纯对话',
      '- 模块二：构建沙箱',
      '',
      '```ts',
      'const port = 8080;',
      '```',
    ].join('\n');

    const ast = parseMarkdownBlocks(md);
    expect(ast.map((n) => n.type)).toEqual(['heading', 'paragraph', 'ul', 'code_block']);

    const wrapper = mount(MarkdownContent, { props: { text: md } });
    expect(wrapper.find('h3').text()).toBe('架构概览');
    expect(wrapper.find('strong').text()).toBe('JWT');
    expect(wrapper.find('code').text()).toBe('HttpOnly');
    expect(wrapper.findAll('a')).toHaveLength(1);
    expect(wrapper.find('a').attributes('href')).toBe('https://example.com');
    expect(wrapper.find('pre code').text()).toBe('const port = 8080;');
  });

  it('ThemeToggle updates <meta name="color-scheme"> and clears storage when reverting to system default', async () => {
    let meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
    if (!meta) {
      meta = document.createElement('meta');
      meta.name = 'color-scheme';
      meta.content = 'light dark';
      document.head.appendChild(meta);
    } else {
      meta.content = 'light dark';
    }

    const wrapper = mount(ThemeToggle);
    const btn = wrapper.find('[data-testid="theme-toggle-btn"]');

    // System defaults to light in happy-dom -> first toggle pins 'dark'
    await btn.trigger('click');
    expect(localStorage.getItem('color-scheme')).toBe('dark');
    expect(meta.content).toBe('dark');

    // Second toggle returns to 'light' (matches system) -> removes storage & resets meta to 'light dark'
    await btn.trigger('click');
    expect(localStorage.getItem('color-scheme')).toBeNull();
    expect(meta.content).toBe('light dark');
  });

  it('CodeViewer keeps <pre data-testid="code-content"> pure without line-number text pollution', () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Demo',
      currentVersion: 1,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.selectedFilePathByVersion = { '15:v1': 'src/main.ts' };
    siteStore.fileContentCache = {
      '15:v1:src/main.ts': 'const a = 1;\nconst b = 2;',
    };

    const wrapper = mount(CodeViewer);
    expect(wrapper.find('[data-testid="code-content"]').text()).toBe(
      'const a = 1;\nconst b = 2;',
    );
    expect(wrapper.text()).toContain('2 行');
  });

  it('WebAppCanvas supports responsive viewport switching without detaching preview iframe', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Responsive Site',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v1/';
    siteStore.isCanvasOpen = true;

    const wrapper = mount(WebAppCanvas);
    await wrapper.find('button[aria-label="手机视口"]').trigger('click');
    expect(wrapper.find('[data-testid="preview-iframe"]').exists()).toBe(true);
    expect(wrapper.html()).toContain('max-w-[390px]');
  });

  it('selectConversation() auto-resumes unfinished turn stream saved in sessionStorage', async () => {
    class StubEs {
      static openedUrl = '';
      constructor(url: string) {
        StubEs.openedUrl = url;
      }
      addEventListener() {}
      close() {}
    }
    vi.stubGlobal('EventSource', StubEs);
    vi.stubGlobal(
      'fetch',
      vi.fn((input) => {
        const url = String(input);
        if (url.endsWith('/api/chat/conversations/88')) {
          return Promise.resolve(
            new Response(
              JSON.stringify({
                conversation: { id: 88, mode: 'chat', title: 'Reload Test' },
                latestArtifact: null,
                site: null,
              }),
              { status: 200, headers: { 'Content-Type': 'application/json' } },
            ),
          );
        }
        return Promise.resolve(
          new Response(
            JSON.stringify({
              items: [
                {
                  id: 301,
                  conversationId: 88,
                  turnId: 9001,
                  role: 'user',
                  blocks: [{ type: 'text', text: 'Still running' }],
                },
              ],
              hasMore: false,
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } },
          ),
        );
      }),
    );

    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    sessionStorage.setItem(
      'wa:active-turn',
      JSON.stringify({ conversationId: 88, turnId: 9001 }),
    );

    const convStore = useConversationStore();
    const turnStore = useTurnStore();
    await convStore.selectConversation(88);

    expect(turnStore.isRunning).toBe(true);
    expect(turnStore.activeTurnId).toBe(9001);
    expect(StubEs.openedUrl).toBe('/api/chat/turns/9001/events');
  });
});
