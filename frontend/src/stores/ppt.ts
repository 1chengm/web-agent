import { computed, ref } from 'vue';
import { defineStore } from 'pinia';
import * as pptApi from '@/api/ppt';
import { normalizeSlide } from '@/api/ppt';
import type { Conversation } from '@/types/conversation';
import type { ArtifactBlock } from '@/types/message';
import type {
  PptDeck,
  PptDeckStatus,
  PptOutline,
  PptSlide,
  PptStage,
  PptTheme,
} from '@/types/ppt';
import type { ArtifactUpdatePayload } from '@/types/sse';

const FALLBACK_THEME: PptTheme = {
  id: 'editorial',
  name: '雅致叙事',
  description: '浅底衬线与克制点缀',
  bgColor: '#FBFAF6',
  surfaceColor: '#FFFFFF',
  primaryColor: '#183153',
  accentColor: '#0D6E76',
  accentSoftColor: 'rgba(13, 110, 118, 0.12)',
  textColor: '#1A1917',
  textSoftColor: '#4A463E',
  mutedColor: '#78716C',
  borderColor: '#E2DCD0',
  chartColors: ['#183153', '#0D6E76', '#EAB028', '#B53E24', '#4B6B8A', '#6B7280'],
  titleFont: "'Georgia', 'Songti SC', serif",
  bodyFont: "'PingFang SC', 'Microsoft YaHei', system-ui, sans-serif",
  borderRadiusPt: 8,
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export const usePptStore = defineStore('ppt', () => {
  const isCanvasOpen = ref(false);
  const deck = ref<PptDeck | null>(null);
  const themes = ref<PptTheme[]>([]);
  const themesLoaded = ref(false);
  const loadingThemes = ref(false);
  const loadingDeck = ref(false);
  const savingOutline = ref(false);
  const savingSlide = ref(false);
  const switchingTheme = ref(false);
  const activePageIndex = ref(1);
  const readyPages = ref(0);
  const totalPages = ref(0);
  const actionError = ref<string | null>(null);
  const actionSuccess = ref<string | null>(null);

  let canvasNonce = 0;
  let fetchNonce = 0;

  const activeTheme = computed<PptTheme>(() => {
    const themeId = deck.value?.themeId ?? 'editorial';
    return (
      themes.value.find((t) => t.id === themeId) ??
      themes.value[0] ??
      FALLBACK_THEME
    );
  });

  const activeSlide = computed<PptSlide | null>(() => {
    const slides = deck.value?.slides ?? [];
    if (slides.length === 0) return null;
    return (
      slides.find((s) => s.pageIndex === activePageIndex.value) ??
      slides[0] ??
      null
    );
  });

  const resolvedDownloadUrl = computed<string | null>(() => {
    if (!deck.value) return null;
    if (deck.value.downloadUrl) return deck.value.downloadUrl;
    if (deck.value.artifactId != null && deck.value.status === 'READY') {
      return pptApi.getArtifactDownloadUrl(deck.value.artifactId);
    }
    return null;
  });

  const isMutating = computed(
    () => savingOutline.value || savingSlide.value || switchingTheme.value,
  );

  function resetCanvas(): void {
    canvasNonce += 1;
    fetchNonce += 1;
    isCanvasOpen.value = false;
    deck.value = null;
    loadingDeck.value = false;
    savingOutline.value = false;
    savingSlide.value = false;
    switchingTheme.value = false;
    activePageIndex.value = 1;
    readyPages.value = 0;
    totalPages.value = 0;
    actionError.value = null;
    actionSuccess.value = null;
  }

  function toggleCanvas(open?: boolean): void {
    isCanvasOpen.value = open ?? !isCanvasOpen.value;
  }

  function selectPage(pageIndex: number): void {
    activePageIndex.value = pageIndex;
  }

  async function ensureThemesLoaded(force = false): Promise<PptTheme[]> {
    if (themesLoaded.value && !force && themes.value.length > 0) {
      return themes.value;
    }
    if (loadingThemes.value) return themes.value;
    loadingThemes.value = true;
    try {
      const list = await pptApi.listPptThemes();
      if (list.length > 0) {
        themes.value = list;
      }
      themesLoaded.value = true;
      return themes.value;
    } catch {
      return themes.value;
    } finally {
      loadingThemes.value = false;
    }
  }

  function syncProgressFromDeck(nextDeck: PptDeck | null): void {
    if (!nextDeck) {
      readyPages.value = 0;
      totalPages.value = 0;
      return;
    }
    const outlineTotal = nextDeck.outline?.slides?.length ?? 0;
    const slidesTotal = nextDeck.slides.length;
    totalPages.value = Math.max(outlineTotal, slidesTotal);
    readyPages.value = nextDeck.slides.filter(
      (s) => s.status === 'READY' || s.status === 'FALLBACK',
    ).length;

    if (
      nextDeck.slides.length > 0 &&
      !nextDeck.slides.some((s) => s.pageIndex === activePageIndex.value)
    ) {
      activePageIndex.value = nextDeck.slides[0].pageIndex;
    }
  }

  async function fetchDeckByConversation(
    conversationId: number,
    openIfFound = true,
  ): Promise<PptDeck | null> {
    const capturedCanvas = canvasNonce;
    const capturedFetch = ++fetchNonce;
    loadingDeck.value = true;
    actionError.value = null;

    try {
      void ensureThemesLoaded();
      const loaded = await pptApi.getPptByConversation(conversationId);
      if (canvasNonce !== capturedCanvas || fetchNonce !== capturedFetch) {
        return null;
      }
      deck.value = loaded;
      syncProgressFromDeck(loaded);
      if (loaded && openIfFound) {
        isCanvasOpen.value = true;
      }
      return loaded;
    } catch (err) {
      if (canvasNonce !== capturedCanvas || fetchNonce !== capturedFetch) {
        return null;
      }
      actionError.value =
        err instanceof Error ? err.message : '加载演示文稿数据失败';
      return null;
    } finally {
      if (canvasNonce === capturedCanvas && fetchNonce === capturedFetch) {
        loadingDeck.value = false;
      }
    }
  }

  async function fetchDeckByArtifact(
    artifactId: number,
    openIfFound = true,
  ): Promise<PptDeck | null> {
    const capturedCanvas = canvasNonce;
    const capturedFetch = ++fetchNonce;
    loadingDeck.value = true;
    actionError.value = null;

    try {
      void ensureThemesLoaded();
      const loaded = await pptApi.getArtifactPptContent(artifactId);
      if (canvasNonce !== capturedCanvas || fetchNonce !== capturedFetch) {
        return null;
      }
      if (loaded) {
        deck.value = loaded;
        syncProgressFromDeck(loaded);
        if (openIfFound) {
          isCanvasOpen.value = true;
        }
      }
      return loaded;
    } catch (err) {
      if (canvasNonce !== capturedCanvas || fetchNonce !== capturedFetch) {
        return null;
      }
      actionError.value =
        err instanceof Error ? err.message : '读取 PPT 产物详情失败';
      return null;
    } finally {
      if (canvasNonce === capturedCanvas && fetchNonce === capturedFetch) {
        loadingDeck.value = false;
      }
    }
  }

  async function hydrateFromConversation(
    conversation: Conversation,
  ): Promise<void> {
    if (conversation.mode !== 'ppt') {
      resetCanvas();
      return;
    }
    resetCanvas();
    await fetchDeckByConversation(conversation.id, true);
  }

  function mergeSlideInPlace(incoming: PptSlide): void {
    if (!deck.value) return;
    const slides = [...deck.value.slides];
    const idx = slides.findIndex((s) => s.pageIndex === incoming.pageIndex);
    if (idx >= 0) {
      slides[idx] = incoming;
    } else {
      slides.push(incoming);
      slides.sort((a, b) => a.pageIndex - b.pageIndex);
    }
    deck.value = {
      ...deck.value,
      slides,
    };
  }

  function onArtifactUpdate(
    payload: ArtifactUpdatePayload,
    conversationId?: number | null,
  ): void {
    if (payload.kind !== 'ppt') return;

    const meta = isRecord(payload.meta) ? payload.meta : {};
    const stage = typeof meta.stage === 'string' ? meta.stage : '';
    const deckId = meta.deckId != null ? Number(meta.deckId) : deck.value?.id ?? 0;
    const rawDeckStatus =
      typeof meta.deckStatus === 'string'
        ? meta.deckStatus
        : typeof meta.status === 'string'
          ? meta.status
          : undefined;
    const deckStatus = rawDeckStatus
      ? (rawDeckStatus.toUpperCase() as PptDeckStatus)
      : undefined;
    const deckStage =
      typeof meta.deckStage === 'string'
        ? (meta.deckStage.toUpperCase() as PptStage)
        : undefined;
    const metaThemeId =
      typeof meta.themeId === 'string' && meta.themeId.trim()
        ? meta.themeId.trim()
        : undefined;
    const metaRevision =
      meta.revision != null && Number.isFinite(Number(meta.revision))
        ? Number(meta.revision)
        : undefined;
    const metaError =
      typeof meta.errorMsg === 'string'
        ? meta.errorMsg
        : typeof meta.error === 'string'
          ? meta.error
          : null;

    void ensureThemesLoaded();
    isCanvasOpen.value = true;
    actionError.value = null;

    if (!deck.value || (deckId > 0 && deck.value.id !== deckId)) {
      deck.value = {
        id: deckId,
        conversationId: conversationId ?? deck.value?.conversationId ?? 0,
        artifactId: payload.artifactId ?? null,
        title: payload.title || deck.value?.title || '未命名演示文稿',
        themeId: metaThemeId ?? deck.value?.themeId ?? 'editorial',
        status:
          deckStatus ??
          (stage === 'outline'
            ? 'OUTLINE_DRAFT'
            : stage === 'paused'
              ? 'PAUSED'
              : payload.status === 'ready'
                ? 'READY'
                : payload.status === 'failed'
                  ? 'FAILED'
                  : 'RUNNING'),
        stage:
          deckStage ??
          (stage === 'outline'
            ? 'OUTLINE'
            : stage === 'slide_ready'
              ? 'SLIDES'
              : stage === 'ready'
                ? 'RENDER'
                : 'SLIDES'),
        errorMsg: metaError,
        revision: metaRevision ?? deck.value?.revision ?? 1,
        outline: deck.value?.outline ?? null,
        slides: deck.value?.slides ?? [],
        downloadUrl: payload.downloadUrl ?? deck.value?.downloadUrl ?? null,
      };
    } else {
      deck.value = {
        ...deck.value,
        artifactId: payload.artifactId ?? deck.value.artifactId,
        title: payload.title || deck.value.title,
        themeId: metaThemeId ?? deck.value.themeId,
        revision: metaRevision ?? deck.value.revision,
        status:
          deckStatus ??
          (stage === 'outline'
            ? 'OUTLINE_DRAFT'
            : stage === 'paused'
              ? 'PAUSED'
              : payload.status === 'ready'
                ? 'READY'
                : payload.status === 'failed'
                  ? 'FAILED'
                  : deck.value.status === 'OUTLINE_DRAFT'
                    ? 'RUNNING'
                    : deck.value.status),
        stage:
          deckStage ??
          (stage === 'outline'
            ? 'OUTLINE'
            : stage === 'slide_ready'
              ? 'SLIDES'
              : stage === 'ready'
                ? 'RENDER'
                : deck.value.stage),
        errorMsg: payload.status === 'failed' ? metaError : stage === 'ready' ? null : deck.value.errorMsg,
        downloadUrl: payload.downloadUrl ?? deck.value.downloadUrl,
      };
    }

    if (meta.readyPages != null && Number.isFinite(Number(meta.readyPages))) {
      readyPages.value = Number(meta.readyPages);
    }
    if (meta.totalPages != null && Number.isFinite(Number(meta.totalPages))) {
      totalPages.value = Number(meta.totalPages);
    } else if (meta.slideCount != null && Number.isFinite(Number(meta.slideCount))) {
      totalPages.value = Number(meta.slideCount);
    }

    if (stage === 'slide_ready' && isRecord(meta.slide)) {
      const normalizedSlide = normalizeSlide(meta.slide);
      mergeSlideInPlace(normalizedSlide);
      if (deck.value.slides.length === 1) {
        activePageIndex.value = normalizedSlide.pageIndex;
      }
      if (meta.readyPages == null) {
        readyPages.value = deck.value.slides.filter(
          (s) => s.status === 'READY' || s.status === 'FALLBACK',
        ).length;
      }
      return;
    }

    if (stage === 'outline') {
      const normalizedOutline = pptApi.normalizeOutline(meta.outline);
      if (normalizedOutline && deck.value) {
        deck.value = {
          ...deck.value,
          outline: normalizedOutline,
        };
        syncProgressFromDeck(deck.value);
      }
      const targetConvId = conversationId ?? deck.value.conversationId;
      if (payload.artifactId > 0) {
        void fetchDeckByArtifact(payload.artifactId, true);
      } else if (targetConvId > 0) {
        void fetchDeckByConversation(targetConvId, true);
      }
      return;
    }

    if (stage === 'paused') {
      deck.value = {
        ...deck.value,
        status: 'PAUSED',
      };
      return;
    }

    if (stage === 'ready' || payload.status === 'ready') {
      deck.value = {
        ...deck.value,
        status: 'READY',
        stage: 'RENDER',
        errorMsg: null,
        downloadUrl:
          payload.downloadUrl ??
          deck.value.downloadUrl ??
          (payload.artifactId > 0
            ? pptApi.getArtifactDownloadUrl(payload.artifactId)
            : null),
      };
      if (payload.artifactId > 0) {
        void fetchDeckByArtifact(payload.artifactId, true);
      } else if ((conversationId ?? deck.value.conversationId) > 0) {
        void fetchDeckByConversation(conversationId ?? deck.value.conversationId, true);
      }
      return;
    }

    if (payload.status === 'failed') {
      deck.value = {
        ...deck.value,
        status: 'FAILED',
        errorMsg: metaError ?? 'PPT 生成失败',
      };
      actionError.value = metaError ?? 'PPT 生成失败';
    }
  }

  async function openCanvasForArtifact(
    block: ArtifactBlock,
    conversationId?: number | null,
  ): Promise<void> {
    isCanvasOpen.value = true;
    void ensureThemesLoaded();
    if (block.artifactId > 0) {
      const loaded = await fetchDeckByArtifact(block.artifactId, true);
      if (loaded) return;
    }
    if (conversationId != null && conversationId > 0) {
      await fetchDeckByConversation(conversationId, true);
    }
  }

  async function saveOutline(
    outline: PptOutline,
    options?: { title?: string; themeId?: string },
  ): Promise<PptDeck | null> {
    if (!deck.value || savingOutline.value) return null;
    const deckId = deck.value.id;
    const capturedCanvas = canvasNonce;
    savingOutline.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const updated = await pptApi.updatePptOutline(deckId, {
        revision: deck.value.revision,
        title: options?.title ?? outline.title,
        themeId: options?.themeId ?? deck.value.themeId,
        outline,
      });
      if (canvasNonce !== capturedCanvas) return null;
      deck.value = updated;
      syncProgressFromDeck(updated);
      actionSuccess.value = '大纲修改已保存';
      return updated;
    } catch (err) {
      if (canvasNonce !== capturedCanvas) return null;
      actionError.value =
        err instanceof Error ? err.message : '保存大纲失败';
      return null;
    } finally {
      if (canvasNonce === capturedCanvas) {
        savingOutline.value = false;
      }
    }
  }

  async function saveSlide(slide: PptSlide): Promise<PptDeck | null> {
    if (!deck.value || savingSlide.value) return null;
    const deckId = deck.value.id;
    const capturedCanvas = canvasNonce;
    savingSlide.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const updated = await pptApi.updatePptSlide(deckId, {
        revision: deck.value.revision,
        pageIndex: slide.pageIndex,
        slide,
      });
      if (canvasNonce !== capturedCanvas) return null;
      deck.value = updated;
      syncProgressFromDeck(updated);
      actionSuccess.value = `第 ${slide.pageIndex} 页已更新并同步重渲染 .pptx`;
      return updated;
    } catch (err) {
      if (canvasNonce !== capturedCanvas) return null;
      actionError.value =
        err instanceof Error ? err.message : '保存幻灯片失败';
      return null;
    } finally {
      if (canvasNonce === capturedCanvas) {
        savingSlide.value = false;
      }
    }
  }

  async function changeTheme(themeId: string): Promise<PptDeck | null> {
    if (!deck.value || switchingTheme.value || deck.value.themeId === themeId) {
      return deck.value;
    }
    const deckId = deck.value.id;
    const capturedCanvas = canvasNonce;
    switchingTheme.value = true;
    actionError.value = null;
    actionSuccess.value = null;

    try {
      const updated = await pptApi.switchPptTheme(deckId, {
        revision: deck.value.revision,
        themeId,
      });
      if (canvasNonce !== capturedCanvas) return null;
      deck.value = updated;
      syncProgressFromDeck(updated);
      actionSuccess.value =
        updated.slides.length > 0
          ? '已切换主题并同步重渲染 .pptx'
          : '已切换演示文稿主题';
      return updated;
    } catch (err) {
      if (canvasNonce !== capturedCanvas) return null;
      actionError.value =
        err instanceof Error ? err.message : '切换主题失败';
      return null;
    } finally {
      if (canvasNonce === capturedCanvas) {
        switchingTheme.value = false;
      }
    }
  }

  return {
    isCanvasOpen,
    deck,
    themes,
    themesLoaded,
    loadingThemes,
    loadingDeck,
    savingOutline,
    savingSlide,
    switchingTheme,
    activePageIndex,
    readyPages,
    totalPages,
    actionError,
    actionSuccess,
    activeTheme,
    activeSlide,
    resolvedDownloadUrl,
    isMutating,
    resetCanvas,
    toggleCanvas,
    selectPage,
    ensureThemesLoaded,
    fetchDeckByConversation,
    fetchDeckByArtifact,
    hydrateFromConversation,
    onArtifactUpdate,
    openCanvasForArtifact,
    saveOutline,
    saveSlide,
    changeTheme,
  };
});
