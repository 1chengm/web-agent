export interface WebElementSelection {
  kind: 'web_element';
  siteId: number;
  version: number;
  filePath?: string | null;
  line?: number | null;
  column?: number | null;
  ownerFilePath?: string | null;
  ownerLine?: number | null;
  ownerColumn?: number | null;
  tagName: string;
  selector: string;
  textSnippet: string;
  htmlSnippet: string;
  computedStyles: Record<string, string>;
}

export interface PptBlockSelection {
  kind: 'ppt_block';
  deckId: number;
  pageIndex: number;
  blockId: string;
  blockType: string;
  textSnippet: string;
}

export type VisualSelectionTarget = WebElementSelection | PptBlockSelection;

export const MAX_VISUAL_SELECTIONS = 5;

export function getSelectionKey(target: VisualSelectionTarget): string {
  if (target.kind === 'ppt_block') {
    return `ppt:${target.deckId}:p${target.pageIndex}:${target.blockId}`;
  }
  const loc = target.filePath
    ? `${target.filePath}:${target.line ?? 0}:${target.column ?? 0}`
    : '';
  const owner = target.ownerFilePath
    ? `${target.ownerFilePath}:${target.ownerLine ?? 0}:${target.ownerColumn ?? 0}`
    : '';
  return `web:${target.siteId}:v${target.version}:${loc}:${owner}:${target.selector}`;
}

export function basenameOfPath(filePath: string): string {
  const normalized = filePath.replace(/\\/g, '/');
  const idx = normalized.lastIndexOf('/');
  return idx >= 0 ? normalized.slice(idx + 1) : normalized;
}

export function formatBlockTypeLabel(blockType: string): string {
  switch (blockType.toLowerCase()) {
    case 'text':
      return '文本块';
    case 'bullets':
      return '要点列表';
    case 'kpi':
      return '核心指标';
    case 'table':
      return '表格';
    case 'chart':
      return '图表';
    case 'image':
      return '配图块';
    case 'quote':
      return '引言块';
    case 'callout':
      return '提示块';
    case 'timeline':
      return '时间线';
    default:
      return '内容块';
  }
}

export function formatSelectionBadgeLocation(target: VisualSelectionTarget): string {
  if (target.kind === 'ppt_block') {
    return `第 ${target.pageIndex} 页 · ${formatBlockTypeLabel(target.blockType)}`;
  }
  if (target.filePath) {
    const file = basenameOfPath(target.filePath);
    return target.line != null ? `${file}:${target.line}` : file;
  }
  return `<${target.tagName.toLowerCase()}>`;
}
