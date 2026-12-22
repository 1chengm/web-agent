export type FilePreviewMode =
  | 'image'
  | 'svg'
  | 'pdf'
  | 'docx'
  | 'excel'
  | 'pptx'
  | 'markdown'
  | 'table'
  | 'html'
  | 'code'
  | 'download';

const IMAGE_EXTS = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp']);
const CODE_EXTS = new Set([
  'txt',
  'json',
  'py',
  'js',
  'mjs',
  'cjs',
  'ts',
  'tsx',
  'jsx',
  'vue',
  'java',
  'xml',
  'yaml',
  'yml',
  'sql',
  'sh',
  'bash',
  'css',
  'scss',
  'toml',
  'ini',
  'log',
]);

export function inferFileExtension(filename?: string | null): string {
  if (!filename) return '';
  const idx = filename.lastIndexOf('.');
  if (idx < 0 || idx === filename.length - 1) return '';
  return filename.slice(idx + 1).toLowerCase();
}

export function inferPreviewModeFromExtension(ext?: string | null): FilePreviewMode {
  const lower = (ext ?? '').trim().toLowerCase();
  if (!lower) return 'download';
  if (IMAGE_EXTS.has(lower)) return 'image';
  if (lower === 'svg') return 'svg';
  if (lower === 'pdf') return 'pdf';
  if (lower === 'docx') return 'docx';
  if (lower === 'xlsx' || lower === 'xls') return 'excel';
  if (lower === 'pptx') return 'pptx';
  if (lower === 'md' || lower === 'markdown') return 'markdown';
  if (lower === 'csv' || lower === 'tsv') return 'table';
  if (lower === 'html' || lower === 'htm') return 'html';
  if (CODE_EXTS.has(lower)) return 'code';
  return 'download';
}

/**
 * 归一化后端 previewMode 与文件扩展名：
 * 1) 兼容后端历史/现行 "csv" 与前端 "table"；
 * 2) 当后端存储为 "binary" / "download" / 空时按扩展名回推（老文件自动升级为 docx/excel/pptx 在线预览）。
 */
export function resolveEffectivePreviewMode(
  previewMode?: string | null,
  extension?: string | null,
  filename?: string | null,
): FilePreviewMode {
  const normalized = (previewMode ?? '').trim().toLowerCase();
  if (normalized === 'csv' || normalized === 'tsv' || normalized === 'table') {
    return 'table';
  }
  if (
    normalized === 'image' ||
    normalized === 'svg' ||
    normalized === 'pdf' ||
    normalized === 'docx' ||
    normalized === 'excel' ||
    normalized === 'pptx' ||
    normalized === 'markdown' ||
    normalized === 'html' ||
    normalized === 'code'
  ) {
    return normalized;
  }
  const ext = extension && extension.trim().length > 0 ? extension : inferFileExtension(filename);
  return inferPreviewModeFromExtension(ext);
}

export function formatFileBytes(bytes?: number | null): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function getFileKindLabel(mode: FilePreviewMode, extension?: string | null): string {
  switch (mode) {
    case 'docx':
      return 'Word';
    case 'excel':
      return 'Excel';
    case 'pptx':
      return 'PPTX';
    case 'pdf':
      return 'PDF';
    case 'markdown':
      return 'Markdown';
    case 'table':
      return (extension ?? 'CSV').toUpperCase();
    case 'html':
      return 'HTML';
    case 'svg':
      return 'SVG';
    case 'image':
      return (extension ?? 'IMG').toUpperCase();
    case 'code':
      return (extension ?? 'CODE').toUpperCase();
    default:
      return (extension ?? 'FILE').toUpperCase();
  }
}
