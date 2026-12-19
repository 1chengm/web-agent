import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import PptChartSvg from '@/components/ppt/PptChartSvg.vue';
import PptSlideRenderer from '@/components/ppt/PptSlideRenderer.vue';
import { usePptStore } from '@/stores/ppt';
import type { PptSlide, PptTheme } from '@/types/ppt';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('usePptStore, PptChartSvg & PptSlideRenderer', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('ensureThemesLoaded() fetches and caches GET /api/ppt-decks/themes only once', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonRes(200, {
        code: 0,
        data: [
          {
            id: 'editorial',
            name: '雅致叙事',
            palette: {
              background: '#FBFAF6',
              surface: '#FFFFFF',
              ink: '#1A1917',
              ink_soft: '#4A463E',
              ink_muted: '#8A8478',
              accent: '#B4432B',
              accent_soft: '#F0E4DF',
              line: '#E2DCD0',
              chart_series: ['#B4432B', '#0D6E76', '#EAB028'],
            },
          },
          {
            id: 'dark',
            name: '深邃暗夜',
            bgColor: '#0E1520',
            surfaceColor: '#16202E',
            accentColor: '#4FD1C5',
            textColor: '#F2F5F8',
          },
        ],
      }),
    );

    const pptStore = usePptStore();
    const first = await pptStore.ensureThemesLoaded();
    const second = await pptStore.ensureThemesLoaded();

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledWith('/api/ppt-decks/themes', expect.any(Object));
    expect(first).toHaveLength(2);
    expect(second).toHaveLength(2);
    expect(first[0].accentColor).toBe('#B4432B');
    expect(first[1].id).toBe('dark');
  });

  it('onArtifactUpdate() handles outline, incremental slide_ready merge, paused, and ready transitions', async () => {
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url === '/api/ppt-decks/themes') {
        return Promise.resolve(jsonRes(200, { code: 0, data: [] }));
      }
      if (url === '/api/artifacts/90/content') {
        return Promise.resolve(
          jsonRes(200, {
            code: 0,
            data: {
              id: 501,
              conversationId: 33,
              artifactId: 90,
              title: 'Q4 业务复盘',
              themeId: 'editorial',
              status: 'OUTLINE_DRAFT',
              stage: 'OUTLINE',
              revision: 1,
              outline: {
                title: 'Q4 业务复盘',
                slides: [
                  { pageIndex: 1, title: '封面', keyPoints: ['年度亮点'] },
                  { pageIndex: 2, title: '增长趋势', keyPoints: ['营收增长 42%'] },
                ],
              },
              slides: [],
            },
          }),
        );
      }
      return Promise.resolve(jsonRes(200, { code: 0, data: null }));
    });

    const pptStore = usePptStore();

    // 1) Outline stage opens canvas and fetches outline
    pptStore.onArtifactUpdate(
      {
        artifactId: 90,
        kind: 'ppt',
        status: 'generating',
        title: 'Q4 业务复盘',
        meta: {
          stage: 'outline',
          deckId: 501,
          deckStatus: 'OUTLINE_DRAFT',
          deckStage: 'OUTLINE',
          totalPages: 2,
        },
      },
      33,
    );
    expect(pptStore.isCanvasOpen).toBe(true);
    expect(pptStore.deck?.status).toBe('OUTLINE_DRAFT');

    await vi.waitFor(() => {
      expect(pptStore.deck?.outline?.slides).toHaveLength(2);
    });

    // 2) Incremental slide_ready frames merge in place without dropping existing slides
    pptStore.onArtifactUpdate(
      {
        artifactId: 90,
        kind: 'ppt',
        status: 'generating',
        title: 'Q4 业务复盘',
        meta: {
          stage: 'slide_ready',
          deckId: 501,
          deckStatus: 'RUNNING',
          deckStage: 'SLIDES',
          readyPages: 1,
          totalPages: 2,
          slide: {
            pageIndex: 1,
            title: '封面',
            status: 'READY',
            layoutTree: { type: 'block', blockId: 'b1' },
            blocks: [{ id: 'b1', type: 'text', text: '2026 Q4 业务复盘' }],
          },
        },
      },
      33,
    );
    expect(pptStore.deck?.slides).toHaveLength(1);
    expect(pptStore.readyPages).toBe(1);

    // 3) Paused state preserves completed slides
    pptStore.onArtifactUpdate(
      {
        artifactId: 90,
        kind: 'ppt',
        status: 'generating',
        meta: {
          stage: 'paused',
          deckId: 501,
          deckStatus: 'PAUSED',
          readyPages: 1,
          totalPages: 2,
        },
      },
      33,
    );
    expect(pptStore.deck?.status).toBe('PAUSED');
    expect(pptStore.deck?.slides).toHaveLength(1);

    // 4) Second slide arrives + ready transition sets downloadUrl
    pptStore.onArtifactUpdate(
      {
        artifactId: 90,
        kind: 'ppt',
        status: 'generating',
        meta: {
          stage: 'slide_ready',
          deckId: 501,
          deckStatus: 'RUNNING',
          readyPages: 2,
          totalPages: 2,
          slide: {
            pageIndex: 2,
            title: '增长趋势',
            status: 'FALLBACK',
            layoutTree: { type: 'block', blockId: 'b2' },
            blocks: [{ id: 'b2', type: 'bullets', items: ['营收 +42%', '留存 +18%'] }],
          },
        },
      },
      33,
    );
    expect(pptStore.deck?.slides).toHaveLength(2);
    expect(pptStore.deck?.slides[1].status).toBe('FALLBACK');

    pptStore.onArtifactUpdate(
      {
        artifactId: 90,
        kind: 'ppt',
        status: 'ready',
        downloadUrl: '/api/artifacts/90/download',
        meta: {
          stage: 'ready',
          deckId: 501,
          deckStatus: 'READY',
          deckStage: 'RENDER',
          slideCount: 2,
        },
      },
      33,
    );
    expect(pptStore.deck?.status).toBe('READY');
    expect(pptStore.resolvedDownloadUrl).toBe('/api/artifacts/90/download');
  });

  it('PptChartSvg renders all 4 chart types (bar, column, line, pie) cleanly in pure SVG', () => {
    const theme: PptTheme = {
      id: 'editorial',
      name: '雅致叙事',
      bgColor: '#FBFAF6',
      surfaceColor: '#FFFFFF',
      primaryColor: '#183153',
      accentColor: '#0D6E76',
      accentSoftColor: '#E6EDEA',
      textColor: '#1A1917',
      textSoftColor: '#4A463E',
      mutedColor: '#78716C',
      borderColor: '#E2DCD0',
      chartColors: ['#183153', '#0D6E76', '#EAB028', '#B53E24'],
      titleFont: 'Georgia, serif',
      bodyFont: 'sans-serif',
      borderRadiusPt: 8,
    };

    for (const chartType of ['bar', 'column', 'line', 'pie'] as const) {
      const wrapper = mount(PptChartSvg, {
        props: {
          theme,
          chart: {
            chartType,
            title: `${chartType} 图表`,
            categories: ['Q1', 'Q2', 'Q3'],
            series: [{ name: '收入', values: [30, 65, 92] }],
          },
        },
      });
      expect(wrapper.find('svg').exists()).toBe(true);
      expect(wrapper.find('[data-testid="ppt-chart-svg"]').attributes('data-chart-type')).toBe(
        chartType,
      );
      expect(wrapper.text()).toContain(`${chartType} 图表`);
      wrapper.unmount();
    }
  });

  it('PptSlideRenderer attaches data-wa-block-id and data-wa-page-index on every block wrapper for Module 2 visual selection', () => {
    const theme: PptTheme = {
      id: 'editorial',
      name: '雅致叙事',
      bgColor: '#FBFAF6',
      surfaceColor: '#FFFFFF',
      primaryColor: '#183153',
      accentColor: '#0D6E76',
      accentSoftColor: '#E6EDEA',
      textColor: '#1A1917',
      textSoftColor: '#4A463E',
      mutedColor: '#78716C',
      borderColor: '#E2DCD0',
      chartColors: ['#183153', '#0D6E76', '#EAB028'],
      titleFont: 'Georgia, serif',
      bodyFont: 'sans-serif',
      borderRadiusPt: 8,
    };

    const slide: PptSlide = {
      pageIndex: 3,
      title: '核心业务指标',
      status: 'READY',
      layoutTree: {
        type: 'row',
        gapPt: 16,
        ratios: [1, 1],
        children: [
          { type: 'block', blockId: 'blk_kpi' },
          { type: 'block', blockId: 'blk_chart' },
        ],
      },
      blocks: [
        { id: 'blk_kpi', type: 'kpi', kpiValue: '128%', kpiLabel: '同比增长' },
        {
          id: 'blk_chart',
          type: 'chart',
          chart: {
            chartType: 'column',
            categories: ['A', 'B'],
            series: [{ values: [40, 80] }],
          },
        },
      ],
    };

    const wrapper = mount(PptSlideRenderer, {
      props: { slide, theme, totalSlides: 8 },
    });

    const kpiEl = wrapper.find('[data-wa-block-id="blk_kpi"]');
    const chartEl = wrapper.find('[data-wa-block-id="blk_chart"]');
    expect(kpiEl.exists()).toBe(true);
    expect(chartEl.exists()).toBe(true);
    expect(kpiEl.attributes('data-wa-page-index')).toBe('3');
    expect(chartEl.attributes('data-wa-page-index')).toBe('3');
  });
});
