import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import * as XLSX from 'xlsx';
import ExcelPreview from '@/components/preview/ExcelPreview.vue';
import FileArtifactCanvas from '@/components/FileArtifactCanvas.vue';
import WebAppCanvas from '@/components/WebAppCanvas.vue';
import { useCanvasShell } from '@/composables/useCanvasShell';
import { useFileArtifactStore } from '@/stores/fileArtifact';
import { useSiteStore } from '@/stores/site';
import {
  highlightCodeToLines,
  parseHighlightedHtmlToLines,
} from '@/utils/codeHighlight';
import { resolveEffectivePreviewMode } from '@/utils/filePreview';

function buildTestWorkbookBlob(): Blob {
  const wb = XLSX.utils.book_new();
  const sheet1 = XLSX.utils.aoa_to_sheet([
    ['部门', '季度营收', '增长率'],
    ['产品研发', 128000, '18.5%'],
    ['商业增长', 94500, '12.1%'],
  ]);
  const sheet2 = XLSX.utils.aoa_to_sheet([
    ['指标', '目标值'],
    ['留存率', '86%'],
  ]);
  XLSX.utils.book_append_sheet(wb, sheet1, '营收汇总');
  XLSX.utils.book_append_sheet(wb, sheet2, '核心指标');
  const bytes = XLSX.write(wb, { bookType: 'xlsx', type: 'array' });
  return new Blob([bytes], {
    type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  });
}

describe('Canvas UI Upgrade, Syntax Highlighting & Office Three-Piece Previews', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    useCanvasShell().resetShellState();
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    useCanvasShell().resetShellState();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('resolveEffectivePreviewMode normalizes backend csv and upgrades legacy binary office extensions', () => {
    expect(resolveEffectivePreviewMode('csv', 'csv', 'report.csv')).toBe('table');
    expect(resolveEffectivePreviewMode('tsv', 'tsv', 'data.tsv')).toBe('table');
    expect(resolveEffectivePreviewMode('binary', 'docx', 'spec.docx')).toBe('docx');
    expect(resolveEffectivePreviewMode('download', 'xlsx', 'budget.xlsx')).toBe('excel');
    expect(resolveEffectivePreviewMode(null, 'xls', 'legacy.xls')).toBe('excel');
    expect(resolveEffectivePreviewMode('binary', 'pptx', 'slides.pptx')).toBe('pptx');
    expect(resolveEffectivePreviewMode('pdf', 'pdf', 'paper.pdf')).toBe('pdf');
  });

  it('highlightCodeToLines preserves exact raw source text without v-html XSS risk', async () => {
    const raw = 'const title = "<script>alert(1)</script>";\n/* multi\nline */\nexport default 42;';
    const lines = await highlightCodeToLines(raw, 'src/demo.ts');
    const reconstructed = lines
      .map((tokens) => tokens.map((t) => t.text).join(''))
      .join('\n');
    expect(reconstructed).toBe(raw);
    expect(lines.flat().some((t) => t.className?.startsWith('hljs-'))).toBe(true);

    // Stripped unexpected class names stay safe
    const parsed = parseHighlightedHtmlToLines(
      '<span class="hljs-keyword evil-class">const</span> x = &lt;div&gt;',
    );
    expect(parsed[0][0].className).toBe('hljs-keyword');
    expect(parsed[0].map((t) => t.text).join('')).toBe('const x = <div>');
  });

  it('ExcelPreview parses multi-sheet workbook, filters rows, and switches sheet tabs', async () => {
    const blob = buildTestWorkbookBlob();
    const wrapper = mount(ExcelPreview, {
      props: { blob, filename: 'q4-finance.xlsx' },
    });
    await vi.waitFor(() => {
      expect(wrapper.find('table').exists()).toBe(true);
    });

    expect(wrapper.text()).toContain('产品研发');
    expect(wrapper.text()).toContain('商业增长');

    // Filter rows via search input
    await wrapper.find('[data-testid="excel-search-input"]').setValue('商业增长');
    expect(wrapper.text()).toContain('商业增长');
    expect(wrapper.text()).not.toContain('产品研发');

    // Switch to second sheet tab
    await wrapper.find('[data-testid="excel-sheet-tab-1"]').trigger('click');
    await flushPromises();
    expect(wrapper.text()).toContain('核心指标');
    expect(wrapper.text()).toContain('留存率');
    expect(wrapper.text()).toContain('86%');
  });

  it('FileArtifactCanvas renders backend previewMode="csv" as table and routes .xlsx to ExcelPreview', async () => {
    const xlsxBlob = buildTestWorkbookBlob();
    const fileStore = useFileArtifactStore();
    fileStore.hydrateFromConversation(
      [
        {
          artifactId: 601,
          title: 'CSV 数据',
          filename: 'metrics.csv',
          extension: 'csv',
          previewMode: 'csv',
        },
        {
          artifactId: 602,
          title: '财务工作簿',
          filename: 'q4.xlsx',
          extension: 'xlsx',
          previewMode: 'binary',
        },
      ],
      true,
    );
    fileStore.selectFile(601);

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/artifacts/601/raw')) {
        return Promise.resolve(
          new Response('Region,Score\nEast,98\nWest,91\n', {
            status: 200,
            headers: { 'Content-Type': 'text/csv' },
          }),
        );
      }
      if (url.includes('/api/artifacts/602/raw')) {
        return Promise.resolve(
          new Response(xlsxBlob, {
            status: 200,
            headers: {
              'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
            },
          }),
        );
      }
      return Promise.resolve(new Response('', { status: 404 }));
    });

    const wrapper = mount(FileArtifactCanvas);
    await flushPromises();

    // Backend previewMode='csv' now renders sticky table instead of download fallback
    expect(wrapper.find('table').exists()).toBe(true);
    expect(wrapper.text()).toContain('Region');
    expect(wrapper.text()).toContain('98');

    // Switch to .xlsx file -> loads lazy ExcelPreview and renders workbook content
    await wrapper.find('[data-testid="file-tab-602"]').trigger('click');
    await vi.waitFor(() => {
      expect(wrapper.find('[data-testid="excel-preview"]').exists()).toBe(true);
      expect(wrapper.text()).toContain('产品研发');
    });
  });

  it('WebAppCanvas supports fullscreen toggle and resets cleanly on Escape', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 21,
      userId: 7,
      title: 'Fullscreen Test',
      currentVersion: null,
      previewVersion: 1,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 1;
    siteStore.activePreviewUrl = '/sites-preview/7/21/v1/';
    siteStore.isCanvasOpen = true;

    const shell = useCanvasShell();
    const wrapper = mount(WebAppCanvas);

    const fsBtn = wrapper.find('[data-testid="canvas-fullscreen-btn"]');
    expect(fsBtn.exists()).toBe(true);
    await fsBtn.trigger('click');
    expect(shell.isCanvasFullscreen.value).toBe(true);

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    await wrapper.vm.$nextTick();
    expect(shell.isCanvasFullscreen.value).toBe(false);
    wrapper.unmount();
  });
});
