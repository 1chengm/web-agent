import { beforeEach, describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import MessageBlockList from '@/components/MessageBlockList.vue';
import Sidebar from '@/components/Sidebar.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import type { MessageBlock } from '@/types/message';
import { buildRenderSegments, describeToolCall, normalizeToolOutput } from '@/utils/blocks';
import { makeTestUser } from './helpers/user';

describe('DeepSeek-style Execution Chain & Sub-Agent Nesting', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  it('nests web-builder steps inside main build_and_preview_site and hoists artifact so post-build memory stays in one chain', () => {
    const blocks: MessageBlock[] = [
      { type: 'thinking', source: 'main', text: '分析用户需求，准备委派构建器生成作品集网站。' },
      {
        type: 'tool_call',
        source: 'main',
        callId: 'call-main-1',
        name: 'build_and_preview_site',
        args: { title: '李明 · 个人作品集', instruction: '生成一个深蓝主题个人作品集网站' },
        status: 'success',
        summary: '已生成版本 v1',
        costMs: 7300,
      },
      { type: 'status', source: 'web-builder', text: '正在启动构建沙箱…' },
      { type: 'thinking', source: 'web-builder', text: '先写入首页视图和项目弹窗组件。' },
      {
        type: 'tool_call',
        source: 'web-builder',
        callId: 'call-sub-1',
        name: 'write_files',
        args: {
          run_build: true,
          files: [
            { path: 'src/views/HomeView.vue', content: '<template />' },
            { path: 'src/components/ProjectModal.vue', content: '<template />' },
          ],
        },
        status: 'success',
        summary: '写入 2 个文件并构建成功',
        costMs: 6800,
      },
      {
        type: 'artifact',
        artifactId: 10,
        kind: 'web_app',
        status: 'ready',
        title: '李明 · 个人作品集',
        siteId: 7,
        version: 1,
        previewUrl: '/sites-preview/1/7/v1/',
      },
      {
        type: 'tool_call',
        source: 'main',
        callId: 'call-mem-1',
        name: 'memory_record',
        args: { content: '- 2026-11-25: 极客主页改为林澈' },
        status: 'success',
        summary: '"Saved 1 memory to MEMORY.md"',
        tail: '"Saved 1 memory to MEMORY.md"',
        costMs: 1200,
      },
      { type: 'text', source: 'main', text: '个人作品集已构建完成，可在右侧画布预览。' },
    ];

    const segments = buildRenderSegments(blocks);
    // Single unified execution_chain -> final text -> clean trailing artifact card
    expect(segments.map((s) => s.kind)).toEqual(['execution_chain', 'text', 'artifact']);

    const chain = segments[0];
    expect(chain.kind).toBe('execution_chain');
    if (chain.kind !== 'execution_chain') return;

    expect(chain.subAgentCount).toBe(1);
    expect(chain.toolCount).toBe(3);
    expect(chain.totalCostMs).toBe(8500);
    expect(chain.steps).toHaveLength(3);
    expect(chain.steps[0].kind).toBe('thinking');
    expect(chain.steps[1].kind).toBe('sub_agent');
    expect(chain.steps[2].kind).toBe('tool_call');

    if (chain.steps[1].kind === 'sub_agent') {
      expect(chain.steps[1].source).toBe('web-builder');
      expect(chain.steps[1].activator?.name).toBe('build_and_preview_site');
      expect(chain.steps[1].children.map((c) => c.kind)).toEqual([
        'status',
        'thinking',
        'tool_call',
      ]);
    }
  });

  it('describes tool calls with friendly Chinese labels and deduplicates identical summary/tail', () => {
    const activator = describeToolCall({
      type: 'tool_call',
      callId: '1',
      name: 'build_and_preview_site',
      args: { title: '咖啡馆官网', instruction: '带预约表单' },
    });
    expect(activator.isSubAgentActivator).toBe(true);
    expect(activator.label).toContain('Sub-Agent');
    expect(activator.target).toBe('咖啡馆官网');

    const batchWrite = describeToolCall({
      type: 'tool_call',
      callId: '2',
      name: 'write_files',
      args: {
        run_build: true,
        files: [
          { path: 'src/App.vue', content: '' },
          { path: 'src/views/HomeView.vue', content: '' },
        ],
      },
    });
    expect(batchWrite.label).toBe('批量写入 2 个文件并执行构建');
    expect(batchWrite.files).toEqual(['src/App.vue', 'src/views/HomeView.vue']);

    const deduped = normalizeToolOutput({
      type: 'tool_call',
      callId: '3',
      name: 'memory_record',
      summary: '"Saved 1 memory to MEMORY.md"',
      tail: '"Saved 1 memory to MEMORY.md"',
    });
    expect(deduped).toEqual({
      summary: 'Saved 1 memory to MEMORY.md',
      tail: null,
    });
  });

  it('MessageBlockList renders unified ExecutionChain with Sub-Agent branch and clean memory tool output', () => {
    const blocks: MessageBlock[] = [
      { type: 'thinking', source: 'main', text: '正在规划站点结构。' },
      {
        type: 'tool_call',
        source: 'main',
        callId: 'm1',
        name: 'build_and_preview_site',
        args: { title: '个人博客', instruction: '做一个极简个人博客' },
        status: 'success',
        costMs: 5200,
      },
      { type: 'status', source: 'web-builder', text: '正在初始化 Vue 项目模板…' },
      {
        type: 'tool_call',
        source: 'web-builder',
        callId: 's1',
        name: 'write_files',
        args: {
          run_build: true,
          files: [
            { path: 'src/views/HomeView.vue', content: '' },
            { path: 'src/components/PostCard.vue', content: '' },
          ],
        },
        status: 'success',
        summary: '构建通过',
        costMs: 4900,
      },
      {
        type: 'tool_call',
        source: 'main',
        callId: 'm2',
        name: 'memory_record',
        args: { content: '- 2026-11-25: 偏好极简黑白主题' },
        status: 'success',
        summary: '"Saved 1 memory to MEMORY.md"',
        tail: '"Saved 1 memory to MEMORY.md"',
        costMs: 800,
      },
      { type: 'text', source: 'main', text: '构建完成！' },
    ];

    const wrapper = mount(MessageBlockList, {
      props: { blocks, elapsedMs: 5200 },
    });

    expect(wrapper.find('[data-testid="execution-chain"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('已思考（用时 5 秒）');

    const subAgent = wrapper.find('[data-testid="activity-group-web-builder"]');
    expect(subAgent.exists()).toBe(true);
    expect(subAgent.text()).toContain('调用 Sub-Agent');
    expect(subAgent.text()).toContain('web-builder');
    expect(subAgent.text()).toContain('批量写入 2 个文件并执行构建');
    expect(subAgent.text()).toContain('HomeView.vue');
    expect(subAgent.text()).toContain('PostCard.vue');

    const memStep = wrapper.find('[data-testid="tool-step-memory_record"]');
    expect(memStep.exists()).toBe(true);
    expect(memStep.text()).toContain('更新长期记忆');
    expect(memStep.text()).toContain('2026-11-25: 偏好极简黑白主题');
    // Saved message appears only once (no duplicated tail box)
    const matches = memStep.text().match(/Saved 1 memory to MEMORY\.md/g) ?? [];
    expect(matches).toHaveLength(1);
  });

  it('Sidebar groups conversations by recency and filters by search query', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 1, nickname: 'mcc' });

    const now = new Date();
    const yesterday = new Date(now.getTime() - 86_400_000);
    const oldDate = new Date(now.getTime() - 45 * 86_400_000);

    const convStore = useConversationStore();
    convStore.conversations = [
      {
        id: 1,
        mode: 'chat',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'Vue 面试题总结',
        sessionId: 'c1',
        lastMessageAt: now.toISOString(),
        messageCount: 2,
      },
      {
        id: 2,
        mode: 'web_app',
        parentConversationId: null,
        forkFromMessageId: null,
        title: '咖啡馆官网',
        sessionId: 'c2',
        lastMessageAt: yesterday.toISOString(),
        messageCount: 2,
      },
      {
        id: 3,
        mode: 'chat',
        parentConversationId: null,
        forkFromMessageId: null,
        title: '早期归档讨论',
        sessionId: 'c3',
        lastMessageAt: oldDate.toISOString(),
        messageCount: 1,
      },
    ];

    const wrapper = mount(Sidebar);
    expect(wrapper.text()).toContain('今天');
    expect(wrapper.text()).toContain('昨天');
    expect(wrapper.text()).toContain('更早');

    await wrapper.find('[data-testid="sidebar-search-toggle"]').trigger('click');
    await wrapper.find('[data-testid="sidebar-search-input"]').setValue('咖啡馆');

    expect(wrapper.find('[data-testid="conv-item-2"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="conv-item-1"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="conv-item-3"]').exists()).toBe(false);
  });
});
