import { apiRequest } from './client';
import type {
  PptBlock,
  PptChartData,
  PptChartSeries,
  PptChartType,
  PptDeck,
  PptDeckStatus,
  PptFlexNode,
  PptOutline,
  PptOutlineSlide,
  PptSlide,
  PptSlideStatus,
  PptStage,
  PptTheme,
  SwitchPptThemeRequest,
  UpdatePptOutlineRequest,
  UpdatePptSlideRequest,
  UploadedAttachment,
} from '@/types/ppt';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function readStr(obj: Record<string, unknown>, keys: string[], fallback = ''): string {
  for (const key of keys) {
    const val = obj[key];
    if (typeof val === 'string' && val.trim().length > 0) {
      return val.trim();
    }
  }
  return fallback;
}

function readNum(obj: Record<string, unknown>, keys: string[], fallback: number): number {
  for (const key of keys) {
    const val = obj[key];
    if (typeof val === 'number' && Number.isFinite(val)) return val;
    if (typeof val === 'string' && val.trim().length > 0) {
      const parsed = Number(val);
      if (Number.isFinite(parsed)) return parsed;
    }
  }
  return fallback;
}

function normalizeDeckStatus(raw: unknown): PptDeckStatus {
  const upper = typeof raw === 'string' ? raw.trim().toUpperCase() : '';
  if (
    upper === 'OUTLINE_DRAFT' ||
    upper === 'RUNNING' ||
    upper === 'PAUSED' ||
    upper === 'READY' ||
    upper === 'FAILED'
  ) {
    return upper;
  }
  return 'OUTLINE_DRAFT';
}

function normalizeStage(raw: unknown): PptStage {
  const upper = typeof raw === 'string' ? raw.trim().toUpperCase() : '';
  if (upper === 'OUTLINE' || upper === 'SLIDES' || upper === 'IMAGES' || upper === 'RENDER') {
    return upper;
  }
  return 'OUTLINE';
}

export function normalizeSlideStatus(raw: unknown): PptSlideStatus {
  const upper = typeof raw === 'string' ? raw.trim().toUpperCase() : '';
  if (upper === 'PENDING' || upper === 'READY' || upper === 'FALLBACK' || upper === 'FAILED') {
    return upper;
  }
  return 'READY';
}

export function normalizeTheme(raw: unknown): PptTheme {
  const obj = isRecord(raw) ? raw : {};
  const palette = isRecord(obj.palette) ? obj.palette : obj;
  const fonts = isRecord(obj.fonts) ? obj.fonts : {};
  const displayFontObj = isRecord(fonts.display) ? fonts.display : null;
  const bodyFontObj = isRecord(fonts.body) ? fonts.body : null;
  const shape = isRecord(obj.shape) ? obj.shape : {};

  const rawChartColors =
    palette.chartColors ??
    palette.chartSeries ??
    palette.chart_series ??
    obj.chartColors ??
    obj.chartSeries ??
    obj.chart_series;
  const chartColors =
    Array.isArray(rawChartColors) && rawChartColors.length > 0
      ? rawChartColors.filter((c): c is string => typeof c === 'string' && c.length > 0)
      : ['#183153', '#0D6E76', '#EAB028', '#B53E24', '#4B6B8A', '#6B7280'];

  const accentColor = readStr(
    palette,
    ['accentColor', 'accent', 'primaryColor', 'primary'],
    '#0D6E76',
  );

  return {
    id: readStr(obj, ['id', 'themeId'], 'editorial'),
    name: readStr(obj, ['name', 'label'], '默认主题'),
    description: readStr(obj, ['description', 'desc']) || undefined,
    bgColor: readStr(palette, ['bgColor', 'background', 'bg'], '#FBFAF6'),
    surfaceColor: readStr(palette, ['surfaceColor', 'surface', 'cardBg'], '#FFFFFF'),
    primaryColor: readStr(palette, ['primaryColor', 'primary', 'accent', 'ink'], accentColor),
    accentColor,
    accentSoftColor: readStr(
      palette,
      ['accentSoftColor', 'accentSoft', 'accent_soft'],
      'rgba(13, 110, 118, 0.12)',
    ),
    textColor: readStr(palette, ['textColor', 'ink', 'foreground'], '#1A1917'),
    textSoftColor: readStr(palette, ['textSoftColor', 'inkSoft', 'ink_soft', 'secondaryText'], '#4A463E'),
    mutedColor: readStr(palette, ['mutedColor', 'inkMuted', 'ink_muted', 'muted'], '#78716C'),
    borderColor: readStr(palette, ['borderColor', 'line', 'border'], '#E2DCD0'),
    chartColors,
    titleFont:
      readStr(fonts, ['displayWeb', 'display_web', 'pptxLatin']) ||
      (displayFontObj ? readStr(displayFontObj, ['web', 'pptx_latin']) : '') ||
      readStr(obj, ['titleFont', 'displayFont', 'headingFont'], "'Georgia', 'Songti SC', serif"),
    bodyFont:
      readStr(fonts, ['bodyWeb', 'body_web', 'pptxEastAsian']) ||
      (bodyFontObj ? readStr(bodyFontObj, ['web', 'pptx_latin']) : '') ||
      readStr(
        obj,
        ['bodyFont', 'contentFont'],
        "'PingFang SC', 'Microsoft YaHei', system-ui, sans-serif",
      ),
    borderRadiusPt: readNum(shape, ['radiusPt', 'radius_pt', 'borderRadiusPt', 'radius'], 8),
  };
}

function normalizeFlexNode(raw: unknown): PptFlexNode | null {
  if (!isRecord(raw)) return null;
  const rawType = typeof raw.type === 'string' ? raw.type.toLowerCase() : '';
  const type: PptFlexNode['type'] =
    rawType === 'row' || rawType === 'column' || rawType === 'block'
      ? rawType
      : raw.blockId
        ? 'block'
        : 'column';

  const node: PptFlexNode = { type };
  if (typeof raw.blockId === 'string' && raw.blockId) {
    node.blockId = raw.blockId;
  }
  if (Array.isArray(raw.ratios)) {
    node.ratios = raw.ratios.map((n) => Number(n)).filter((n) => Number.isFinite(n) && n > 0);
  }
  if (raw.gapPt != null && Number.isFinite(Number(raw.gapPt))) {
    node.gapPt = Number(raw.gapPt);
  }
  if (raw.paddingPt != null && Number.isFinite(Number(raw.paddingPt))) {
    node.paddingPt = Number(raw.paddingPt);
  }
  if (Array.isArray(raw.children)) {
    node.children = raw.children
      .map(normalizeFlexNode)
      .filter((c): c is PptFlexNode => c !== null);
  }
  return node;
}

function normalizeChart(raw: unknown): PptChartData | undefined {
  if (!isRecord(raw)) return undefined;
  const rawType = String(raw.chartType ?? raw.type ?? 'column').toLowerCase();
  const chartType: PptChartType =
    rawType === 'bar' || rawType === 'column' || rawType === 'line' || rawType === 'pie'
      ? rawType
      : 'column';

  const categories = Array.isArray(raw.categories)
    ? raw.categories.map((c) => String(c))
    : Array.isArray(raw.labels)
      ? raw.labels.map((c) => String(c))
      : [];

  let series: PptChartSeries[] = [];
  if (Array.isArray(raw.series)) {
    series = raw.series
      .filter(isRecord)
      .map((s) => ({
        name: typeof s.name === 'string' ? s.name : undefined,
        color: typeof s.color === 'string' ? s.color : undefined,
        values: Array.isArray(s.values)
          ? s.values.map((v) => Number(v) || 0)
          : Array.isArray(s.data)
            ? s.data.map((v) => Number(v) || 0)
            : [],
      }));
  } else if (Array.isArray(raw.values)) {
    series = [{ values: raw.values.map((v) => Number(v) || 0) }];
  }

  return {
    chartType,
    title:
      typeof raw.chartTitle === 'string'
        ? raw.chartTitle
        : typeof raw.title === 'string'
          ? raw.title
          : undefined,
    categories,
    series,
    unit: typeof raw.unit === 'string' ? raw.unit : undefined,
  };
}

export function normalizeBlock(raw: unknown, index: number): PptBlock {
  const obj = isRecord(raw) ? raw : {};
  const type = typeof obj.type === 'string' && obj.type.trim() ? obj.type.trim() : 'text';
  const id = typeof obj.id === 'string' && obj.id.trim() ? obj.id.trim() : `b${index + 1}`;
  const chart =
    normalizeChart(obj.chart) ??
    (type === 'chart' ? normalizeChart(obj) : undefined);

  return {
    ...obj,
    id,
    type,
    title: typeof obj.title === 'string' ? obj.title : undefined,
    subtitle: typeof obj.subtitle === 'string' ? obj.subtitle : undefined,
    text: typeof obj.text === 'string' ? obj.text : undefined,
    items: Array.isArray(obj.items) ? obj.items.map((x) => String(x)) : undefined,
    headers: Array.isArray(obj.headers) ? obj.headers.map((x) => String(x)) : undefined,
    rows: Array.isArray(obj.rows)
      ? obj.rows.map((r) => (Array.isArray(r) ? r.map((c) => String(c)) : [String(r)]))
      : undefined,
    chart,
    kpiValue: typeof obj.kpiValue === 'string' ? obj.kpiValue : typeof obj.value === 'string' ? obj.value : undefined,
    kpiLabel: typeof obj.kpiLabel === 'string' ? obj.kpiLabel : typeof obj.label === 'string' ? obj.label : undefined,
    kpiNote: typeof obj.kpiNote === 'string' ? obj.kpiNote : typeof obj.note === 'string' ? obj.note : undefined,
    kpis: Array.isArray(obj.kpis)
      ? obj.kpis.filter(isRecord).map((k) => ({
          label: String(k.label ?? ''),
          value: String(k.value ?? ''),
          note: typeof k.note === 'string' ? k.note : undefined,
          trend: typeof k.trend === 'string' ? k.trend : undefined,
        }))
      : undefined,
    imagePrompt: typeof obj.imagePrompt === 'string' ? obj.imagePrompt : typeof obj.prompt === 'string' ? obj.prompt : undefined,
    imageUrl: typeof obj.imageUrl === 'string' ? obj.imageUrl : typeof obj.url === 'string' ? obj.url : undefined,
    caption:
      typeof obj.imageCaption === 'string'
        ? obj.imageCaption
        : typeof obj.caption === 'string'
          ? obj.caption
          : undefined,
    emphasis:
      typeof obj.emphasis === 'string'
        ? obj.emphasis
        : typeof obj.variant === 'string'
          ? obj.variant
          : undefined,
    align:
      obj.align === 'left' || obj.align === 'center' || obj.align === 'right'
        ? obj.align
        : undefined,
    fontSizePt: obj.fontSizePt != null ? Number(obj.fontSizePt) : undefined,
  };
}

export function normalizeSlide(raw: unknown, fallbackIndex = 1): PptSlide {
  const obj = isRecord(raw) ? raw : {};
  const blocks = Array.isArray(obj.blocks)
    ? obj.blocks.map((b, idx) => normalizeBlock(b, idx))
    : [];

  return {
    pageIndex: readNum(obj, ['pageIndex', 'page', 'index'], fallbackIndex),
    title: typeof obj.title === 'string' ? obj.title : `第 ${fallbackIndex} 页`,
    subtitle: typeof obj.subtitle === 'string' ? obj.subtitle : undefined,
    status: normalizeSlideStatus(obj.status),
    speakerNotes:
      typeof obj.speakerNotes === 'string'
        ? obj.speakerNotes
        : typeof obj.notes === 'string'
          ? obj.notes
          : undefined,
    layoutTree: normalizeFlexNode(obj.layoutTree),
    blocks,
  };
}

export function normalizeOutline(raw: unknown): PptOutline | null {
  if (!isRecord(raw)) return null;
  const rawSlides = Array.isArray(raw.slides) ? raw.slides : [];
  if (rawSlides.length === 0 && !raw.title) return null;

  const slides: PptOutlineSlide[] = rawSlides.map((item, idx) => {
    const s = isRecord(item) ? item : {};
    const rawPoints = Array.isArray(s.keyPoints)
      ? s.keyPoints
      : Array.isArray(s.points)
        ? s.points
        : Array.isArray(s.bullets)
          ? s.bullets
          : [];
    return {
      pageIndex: readNum(s, ['pageIndex', 'page', 'index'], idx + 1),
      title: typeof s.title === 'string' && s.title.trim() ? s.title : `第 ${idx + 1} 页`,
      subtitle: typeof s.subtitle === 'string' ? s.subtitle : undefined,
      layoutHint: typeof s.layoutHint === 'string' ? s.layoutHint : undefined,
      keyPoints: rawPoints.map((p) => String(p)),
      visualSuggestion:
        typeof s.visualHint === 'string'
          ? s.visualHint
          : typeof s.visualSuggestion === 'string'
            ? s.visualSuggestion
            : undefined,
      notes: typeof s.notes === 'string' ? s.notes : undefined,
    };
  });

  return {
    title: typeof raw.title === 'string' ? raw.title : '未命名演示文稿',
    subtitle: typeof raw.subtitle === 'string' ? raw.subtitle : undefined,
    audience: typeof raw.audience === 'string' ? raw.audience : undefined,
    tone: typeof raw.tone === 'string' ? raw.tone : undefined,
    themeId: typeof raw.themeId === 'string' ? raw.themeId : undefined,
    slides,
  };
}

export function normalizeDeck(raw: unknown): PptDeck | null {
  if (!isRecord(raw)) return null;
  const id = readNum(raw, ['id', 'deckId'], 0);
  if (id <= 0 && !raw.outline && !Array.isArray(raw.slides)) {
    return null;
  }

  const slides = Array.isArray(raw.slides)
    ? raw.slides
        .map((s, idx) => normalizeSlide(s, idx + 1))
        .sort((a, b) => a.pageIndex - b.pageIndex)
    : [];

  return {
    id,
    conversationId: readNum(raw, ['conversationId'], 0),
    artifactId: raw.artifactId != null ? Number(raw.artifactId) : null,
    title: typeof raw.title === 'string' && raw.title.trim() ? raw.title : '未命名演示文稿',
    themeId: typeof raw.themeId === 'string' && raw.themeId.trim() ? raw.themeId : 'editorial',
    status: normalizeDeckStatus(raw.status),
    stage: normalizeStage(raw.stage),
    errorMsg: typeof raw.errorMsg === 'string' ? raw.errorMsg : null,
    revision: readNum(raw, ['revision'], 1),
    outline: normalizeOutline(raw.outline),
    slides,
    downloadUrl: typeof raw.downloadUrl === 'string' ? raw.downloadUrl : null,
    updatedAt: typeof raw.updatedAt === 'string' ? raw.updatedAt : undefined,
  };
}

export function getArtifactDownloadUrl(artifactId: number): string {
  return `/api/artifacts/${artifactId}/download`;
}

export async function uploadArtifactAttachment(
  file: File,
  conversationId?: number | null,
): Promise<UploadedAttachment> {
  const formData = new FormData();
  formData.append('file', file);
  if (conversationId != null && conversationId > 0) {
    formData.append('conversationId', String(conversationId));
  }

  const raw = await apiRequest<Record<string, unknown>>('/api/artifacts/upload', {
    method: 'POST',
    body: formData,
  });

  return {
    artifactId: Number(raw.artifactId ?? raw.id ?? 0),
    filename: typeof raw.filename === 'string' ? raw.filename : file.name,
    contentType: typeof raw.contentType === 'string' ? raw.contentType : file.type || 'application/octet-stream',
    sizeBytes: Number(raw.sizeBytes ?? file.size ?? 0),
    url: typeof raw.url === 'string' ? raw.url : '',
  };
}

export async function listPptThemes(): Promise<PptTheme[]> {
  const raw = await apiRequest<unknown>('/api/ppt-decks/themes');
  const list = Array.isArray(raw)
    ? raw
    : isRecord(raw) && Array.isArray(raw.items)
      ? raw.items
      : [];
  return list.map(normalizeTheme);
}

export async function getPptByConversation(conversationId: number): Promise<PptDeck | null> {
  const raw = await apiRequest<unknown>(`/api/ppt-decks?conversationId=${conversationId}`);
  return normalizeDeck(raw);
}

export async function getArtifactPptContent(artifactId: number): Promise<PptDeck | null> {
  const raw = await apiRequest<unknown>(`/api/artifacts/${artifactId}/content`);
  return normalizeDeck(raw);
}

export async function updatePptOutline(
  deckId: number,
  payload: UpdatePptOutlineRequest,
): Promise<PptDeck> {
  const wirePayload = {
    ...payload,
    outline: {
      ...payload.outline,
      slides: payload.outline.slides.map((s) => ({
        ...s,
        visualHint: s.visualSuggestion,
      })),
    },
  };
  const raw = await apiRequest<unknown>(`/api/ppt-decks/${deckId}/outline/update`, {
    method: 'POST',
    body: wirePayload,
  });
  const deck = normalizeDeck(raw);
  if (!deck) {
    throw new Error('更新大纲返回数据无效');
  }
  return deck;
}

export async function updatePptSlide(
  deckId: number,
  payload: UpdatePptSlideRequest,
): Promise<PptDeck> {
  const wirePayload = {
    ...payload,
    slide: {
      ...payload.slide,
      blocks: payload.slide.blocks.map((block) => ({
        ...block,
        imageCaption: block.caption ?? (typeof block.imageCaption === 'string' ? block.imageCaption : undefined),
        ...(block.chart
          ? {
              chartType: block.chart.chartType,
              chartTitle: block.chart.title,
              categories: block.chart.categories,
              series: block.chart.series.map((s) => ({
                name: s.name ?? '',
                values: s.values,
              })),
            }
          : {}),
      })),
    },
  };
  const raw = await apiRequest<unknown>(`/api/ppt-decks/${deckId}/slides/update`, {
    method: 'POST',
    body: wirePayload,
  });
  const deck = normalizeDeck(raw);
  if (!deck) {
    throw new Error('更新幻灯片返回数据无效');
  }
  return deck;
}

export async function switchPptTheme(
  deckId: number,
  payload: SwitchPptThemeRequest,
): Promise<PptDeck> {
  const raw = await apiRequest<unknown>(`/api/ppt-decks/${deckId}/theme/update`, {
    method: 'POST',
    body: payload,
  });
  const deck = normalizeDeck(raw);
  if (!deck) {
    throw new Error('切换主题返回数据无效');
  }
  return deck;
}
