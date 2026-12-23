import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import SkillManagerPanel from '@/components/SkillManagerPanel.vue';
import ArtifactCanvas from '@/components/ArtifactCanvas.vue';
import FileArtifactCanvas from '@/components/FileArtifactCanvas.vue';
import Sidebar from '@/components/Sidebar.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import { useSiteStore } from '@/stores/site';
import { useTurnStore } from '@/stores/turn';
import { makeTestUser } from './helpers/user';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('v0.7.0 Task Mode, FileArtifactCanvas & SkillManagerModal', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    if (typeof HTMLDialogElement !== 'undefined' && !HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() {
        this.setAttribute('open', '');
      };
      HTMLDialogElement.prototype.close = function close() {
        this.removeAttribute('open');
        this.dispatchEvent(new Event('close'));
      };
    }
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('useConversationStore hydrates multi-file workspaceFiles on F5 reload and useTurnStore handles workspace_file SSE', async () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'alice' });
    authStore.hydrated = true;

    const convStore = useConversationStore();
    const fileStore = useFileArtifactStore();
    const turnStore = useTurnStore();

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/api/chat/conversations/88')) {
        return Promise.resolve(
          jsonRes(200, {
            conversation: { id: 88, mode: 'task', title: '数据分析任务', siteId: null },
            latestArtifact: null,
            site: null,
            activeTurn: null,
            workspaceFiles: [
              {
                artifactId: 301,
                title: '营收报表',
                filename: 'sales.csv',
                sourcePath: 'output/sales.csv',
                contentType: 'text/csv',
                sizeBytes: 2048,
                extension: 'csv',
                previewMode: 'table',
                previewUrl: '/api/artifacts/301/raw',
                downloadUrl: '/api/artifacts/301/download',
              },
            ],
          }),
        );
      }
      if (url.includes('/api/chat/conversations/88/messages')) {
        return Promise.resolve(jsonRes(200, { items: [], hasMore: false }));
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    await convStore.selectConversation(88);

    expect(fileStore.isCanvasOpen).toBe(true);
    expect(fileStore.files).toHaveLength(1);
    expect(fileStore.activeFile?.filename).toBe('sales.csv');

    // Live SSE artifact_update for a newly generated workspace_file switches active file
    turnStore.handleFrame({
      id: '10',
      seq: 10,
      type: 'artifact_update',
      data: {
        artifactId: 302,
        kind: 'workspace_file',
        status: 'ready',
        title: '趋势图',
        previewUrl: '/api/artifacts/302/raw',
        downloadUrl: '/api/artifacts/302/download',
        meta: {
          filename: 'trend.png',
          contentType: 'image/png',
          sizeBytes: 8192,
          extension: 'png',
          previewMode: 'image',
        },
      },
    });

    expect(fileStore.files).toHaveLength(2);
    expect(fileStore.activeFile?.artifactId).toBe(302);
    expect(fileStore.activeFile?.filename).toBe('trend.png');
  });

  it('FileArtifactCanvas renders CSV sticky table and isolated sandbox="" HTML iframe', async () => {
    const fileStore = useFileArtifactStore();
    fileStore.hydrateFromConversation(
      [
        {
          artifactId: 401,
          title: '季度数据',
          filename: 'q4.csv',
          contentType: 'text/csv',
          sizeBytes: 120,
          extension: 'csv',
          previewMode: 'table',
        },
        {
          artifactId: 402,
          title: '静态报告',
          filename: 'report.html',
          contentType: 'text/html',
          sizeBytes: 256,
          extension: 'html',
          previewMode: 'html',
        },
      ],
      true,
    );
    fileStore.selectFile(401);

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/artifacts/401/raw')) {
        return Promise.resolve(
          new Response('Month,Revenue\nOct,120\nNov,150\n', {
            status: 200,
            headers: { 'Content-Type': 'text/csv' },
          }),
        );
      }
      if (url.includes('/api/artifacts/402/raw')) {
        return Promise.resolve(
          new Response('<h1>Hello Report</h1><script>alert(1)</script>', {
            status: 200,
            headers: { 'Content-Type': 'text/html' },
          }),
        );
      }
      return Promise.resolve(new Response('', { status: 404 }));
    });

    const wrapper = mount(FileArtifactCanvas);
    await flushPromises();

    // CSV table rendered with sticky header and data rows
    expect(wrapper.find('table').exists()).toBe(true);
    expect(wrapper.text()).toContain('Month');
    expect(wrapper.text()).toContain('150');

    // Switch to HTML artifact -> strict empty sandbox="" iframe
    await wrapper.find('[data-testid="file-tab-402"]').trigger('click');
    await flushPromises();

    const iframe = wrapper.find('[data-testid="file-canvas-html-iframe"]');
    expect(iframe.exists()).toBe(true);
    expect(iframe.attributes('sandbox')).toBe('');
    expect(iframe.attributes('srcdoc')).toContain('Hello Report');
  });

  it('ArtifactCanvas shows dual switcher when Task conversation has both WebApp and Workspace Files', async () => {
    const convStore = useConversationStore();
    convStore.activeConversation = {
      id: 77,
      mode: 'task',
      parentConversationId: null,
      forkFromMessageId: null,
      title: '全栈分析项目',
      sessionId: 'chat-77',
      siteId: 15,
      lastMessageAt: '2026-12-19T00:00:00Z',
      messageCount: 2,
    };

    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Demo Site',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.activePreviewUrl = '/sites-preview/7/15/v1/';
    siteStore.isCanvasOpen = true;

    const fileStore = useFileArtifactStore();
    fileStore.hydrateFromConversation(
      [
        {
          artifactId: 501,
          filename: 'summary.md',
          extension: 'md',
          previewMode: 'markdown',
        },
      ],
      false,
    );
    fileStore.setPreferredTaskView('web_app');

    fetchMock.mockResolvedValue(new Response('# Summary\nOK', { status: 200 }));

    const wrapper = mount(ArtifactCanvas);
    expect(wrapper.find('[data-testid="task-canvas-dual-switcher"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="webapp-canvas"]').exists()).toBe(true);

    await wrapper.find('[data-testid="switch-task-files-btn"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="file-artifact-canvas"]').exists()).toBe(true);
  });

  it('Sidebar no longer exposes stray skill-manager icon (moved into unified settings modal)', () => {
    const authStore = useAuthStore();
    authStore.user = makeTestUser({ id: 7, nickname: 'normal', roles: ['USER'] });
    authStore.hydrated = true;

    const userWrapper = mount(Sidebar);
    expect(userWrapper.find('[data-testid="skill-manager-entry-btn"]').exists()).toBe(false);

    authStore.user = makeTestUser({ id: 1, nickname: 'root', roles: ['USER', 'ADMIN'] });
    const adminWrapper = mount(Sidebar);
    expect(adminWrapper.find('[data-testid="skill-manager-entry-btn"]').exists()).toBe(false);
  });

  it('SkillManagerPanel lists skills, toggles enabled, and renders 1-step Git import findings via /api/skills/**', async () => {
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.endsWith('/api/skills') && (!init?.method || init.method === 'GET')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: [
              {
                name: 'csv-chart',
                description: '分析 CSV 并绘制图表',
                source: 'manual',
                enabled: true,
                resourceCount: 1,
                scanVerdict: 'SAFE',
              },
            ],
          }),
        );
      }
      if (url.endsWith('/api/skills/status')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              name: 'csv-chart',
              description: '分析 CSV 并绘制图表',
              source: 'manual',
              enabled: false,
              resourceCount: 1,
              scanVerdict: 'SAFE',
            },
          }),
        );
      }
      if (url.endsWith('/api/skills/import-git')) {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              repoUrl: 'https://github.com/org/skills.git',
              branch: 'main',
              discoveredCount: 2,
              imported: [{ name: 'pdf-tools', scanVerdict: 'SAFE', resourceCount: 2 }],
              skipped: [],
              blocked: [
                {
                  name: 'evil-skill',
                  scanVerdict: 'DANGEROUS',
                  findings: [
                    {
                      patternId: 'P001',
                      severity: 'HIGH',
                      category: 'COMMAND_INJECTION',
                      file: 'scripts/run.sh',
                      line: 3,
                      description: 'Detected suspicious curl | sh pattern',
                    },
                  ],
                },
              ],
            },
          }),
        );
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    const wrapper = mount(SkillManagerPanel, { props: { active: true } });
    await flushPromises();

    expect(wrapper.find('[data-testid="skill-row-csv-chart"]').exists()).toBe(true);

    // Toggle skill enabled -> disabled via accessible Switch control
    expect(wrapper.find('[data-testid="skill-toggle-csv-chart"]').attributes('role')).toBe('switch');
    expect(wrapper.find('[data-testid="skill-toggle-csv-chart"]').attributes('aria-checked')).toBe('true');
    await wrapper.find('[data-testid="skill-toggle-csv-chart"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="skill-toggle-csv-chart"]').attributes('aria-checked')).toBe('false');

    // Switch to Git import tab and submit
    await wrapper.find('[data-testid="skill-tab-git"]').trigger('click');
    await wrapper.find('[data-testid="skill-git-url"]').setValue('https://github.com/org/skills.git');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    const report = wrapper.find('[data-testid="skill-git-result"]');
    expect(report.exists()).toBe(true);
    expect(report.text()).toContain('pdf-tools');
    expect(report.text()).toContain('evil-skill');
    expect(report.text()).toContain('Detected suspicious curl | sh pattern');
  });
});
