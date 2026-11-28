export type PptDeckStatus =
  | 'OUTLINE_DRAFT'
  | 'RUNNING'
  | 'PAUSED'
  | 'READY'
  | 'FAILED';

export type PptStage = 'OUTLINE' | 'SLIDES' | 'IMAGES' | 'RENDER';

export type PptSlideStatus = 'PENDING' | 'READY' | 'FALLBACK' | 'FAILED';

export interface PptTheme {
  id: string;
  name: string;
  description?: string;
  bgColor: string;
  surfaceColor: string;
  primaryColor: string;
  accentColor: string;
  accentSoftColor: string;
  textColor: string;
  textSoftColor: string;
  mutedColor: string;
  borderColor: string;
  chartColors: string[];
  titleFont: string;
  bodyFont: string;
  borderRadiusPt: number;
}

export interface PptOutlineSlide {
  pageIndex: number;
  title: string;
  subtitle?: string;
  layoutHint?: string;
  keyPoints: string[];
  visualSuggestion?: string;
  notes?: string;
}

export interface PptOutline {
  title: string;
  subtitle?: string;
  audience?: string;
  tone?: string;
  themeId?: string;
  slides: PptOutlineSlide[];
}

export type PptFlexNodeType = 'row' | 'column' | 'block';

export interface PptFlexNode {
  type: PptFlexNodeType;
  blockId?: string;
  ratios?: number[];
  gapPt?: number;
  paddingPt?: number;
  children?: PptFlexNode[];
}

export type PptChartType = 'bar' | 'column' | 'line' | 'pie';

export interface PptChartSeries {
  name?: string;
  values: number[];
  color?: string;
}

export interface PptChartData {
  chartType: PptChartType;
  title?: string;
  categories: string[];
  series: PptChartSeries[];
  unit?: string;
}

export interface PptKpiItem {
  label: string;
  value: string;
  note?: string;
  trend?: string;
}

export type PptBlockType =
  | 'text'
  | 'bullets'
  | 'kpi'
  | 'table'
  | 'chart'
  | 'image'
  | 'quote'
  | 'timeline'
  | (string & {});

export interface PptBlock {
  id: string;
  type: PptBlockType;
  title?: string;
  subtitle?: string;
  text?: string;
  items?: string[];
  headers?: string[];
  rows?: string[][];
  chart?: PptChartData;
  kpiValue?: string;
  kpiLabel?: string;
  kpiNote?: string;
  kpis?: PptKpiItem[];
  imagePrompt?: string;
  imageUrl?: string;
  caption?: string;
  emphasis?: 'default' | 'accent' | 'subtle' | string;
  align?: 'left' | 'center' | 'right';
  fontSizePt?: number;
  [key: string]: unknown;
}

export interface PptSlide {
  pageIndex: number;
  title: string;
  subtitle?: string;
  status: PptSlideStatus;
  speakerNotes?: string;
  layoutTree: PptFlexNode | null;
  blocks: PptBlock[];
}

export interface PptDeck {
  id: number;
  conversationId: number;
  artifactId: number | null;
  title: string;
  themeId: string;
  status: PptDeckStatus;
  stage: PptStage;
  errorMsg?: string | null;
  revision: number;
  outline: PptOutline | null;
  slides: PptSlide[];
  downloadUrl?: string | null;
  updatedAt?: string;
}

export interface UploadedAttachment {
  artifactId: number;
  filename: string;
  contentType: string;
  sizeBytes: number;
  url: string;
}

export interface UpdatePptOutlineRequest {
  revision: number;
  title?: string;
  themeId?: string;
  outline: PptOutline;
}

export interface UpdatePptSlideRequest {
  revision: number;
  pageIndex: number;
  slide: PptSlide;
}

export interface SwitchPptThemeRequest {
  revision: number;
  themeId: string;
}

export interface RectPt {
  x: number;
  y: number;
  width: number;
  height: number;
}
