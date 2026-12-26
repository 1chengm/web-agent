import type { VisualSelectionTarget, WebElementSelection } from '@/types/selection';

export interface ParsedSourceLocation {
  filePath: string;
  line: number;
  column: number | null;
}

export interface PreviewInspectorContext {
  siteId: number;
  version: number;
}

export interface PreviewInspectorOptions extends PreviewInspectorContext {
  targetOrigin?: string | null;
  onSelect: (target: WebElementSelection) => void;
  onEscape?: () => void;
  onError?: (err: unknown) => void;
}

export interface PreviewInspectorController {
  setInspectActive: (active: boolean) => void;
  syncSelections: (targets: VisualSelectionTarget[]) => void;
  reposition: () => void;
  detach: () => void;
}

const INSPECTOR_CHANNEL = 'wa-preview-inspector';
const STYLE_KEYS = [
  'color',
  'backgroundColor',
  'fontSize',
  'fontWeight',
  'padding',
  'borderRadius',
  'display',
] as const;
const MAX_TEXT_SNIPPET = 120;
const MAX_HTML_SNIPPET = 600;

/**
 * 解析 `filePath:line[:col]` 格式的源码位置标注。
 */
export function parseDataWaLoc(raw: string | null | undefined): ParsedSourceLocation | null {
  if (!raw) return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const lastColon = trimmed.lastIndexOf(':');
  if (lastColon <= 0) return null;
  const secondLastColon = trimmed.lastIndexOf(':', lastColon - 1);

  if (secondLastColon > 0) {
    const filePath = trimmed.slice(0, secondLastColon).trim();
    const line = Number(trimmed.slice(secondLastColon + 1, lastColon));
    const col = Number(trimmed.slice(lastColon + 1));
    if (filePath && Number.isInteger(line) && line > 0) {
      return {
        filePath,
        line,
        column: Number.isInteger(col) && col > 0 ? col : null,
      };
    }
  }

  const filePath = trimmed.slice(0, lastColon).trim();
  const line = Number(trimmed.slice(lastColon + 1));
  if (filePath && Number.isInteger(line) && line > 0) {
    return { filePath, line, column: null };
  }
  return null;
}

function resolveTargetOrigin(
  iframe: HTMLIFrameElement,
  explicitOrigin?: string | null,
): string | null {
  const candidates = [explicitOrigin, iframe.getAttribute('src'), iframe.src];
  const base = typeof window !== 'undefined' ? window.location.href : 'http://localhost';
  for (const raw of candidates) {
    if (!raw || typeof raw !== 'string') continue;
    try {
      const parsed = new URL(raw, base);
      if (parsed.protocol === 'https:' || parsed.protocol === 'http:') {
        return parsed.origin;
      }
    } catch {
      // Ignore malformed URL candidate
    }
  }
  return null;
}

function generateNonce(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

function sanitizeSelection(
  raw: unknown,
  ctx: PreviewInspectorContext,
): WebElementSelection | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const rawStyles =
    obj.computedStyles && typeof obj.computedStyles === 'object'
      ? (obj.computedStyles as Record<string, unknown>)
      : {};
  const computedStyles: Record<string, string> = {};
  for (const key of STYLE_KEYS) {
    if (typeof rawStyles[key] === 'string' && rawStyles[key].trim().length > 0) {
      computedStyles[key] = rawStyles[key].trim();
    }
  }
  return {
    kind: 'web_element',
    siteId: ctx.siteId,
    version: ctx.version,
    filePath: typeof obj.filePath === 'string' ? obj.filePath : null,
    line: typeof obj.line === 'number' && Number.isInteger(obj.line) ? obj.line : null,
    column: typeof obj.column === 'number' && Number.isInteger(obj.column) ? obj.column : null,
    ownerFilePath: typeof obj.ownerFilePath === 'string' ? obj.ownerFilePath : null,
    ownerLine:
      typeof obj.ownerLine === 'number' && Number.isInteger(obj.ownerLine) ? obj.ownerLine : null,
    ownerColumn:
      typeof obj.ownerColumn === 'number' && Number.isInteger(obj.ownerColumn)
        ? obj.ownerColumn
        : null,
    tagName:
      typeof obj.tagName === 'string' && obj.tagName.trim().length > 0
        ? obj.tagName.trim().toLowerCase()
        : 'element',
    selector: typeof obj.selector === 'string' ? obj.selector.slice(0, 300) : 'element',
    textSnippet: typeof obj.textSnippet === 'string' ? obj.textSnippet.slice(0, MAX_TEXT_SNIPPET) : '',
    htmlSnippet: typeof obj.htmlSnippet === 'string' ? obj.htmlSnippet.slice(0, MAX_HTML_SNIPPET) : '',
    computedStyles,
  };
}

/**
 * 创建基于 `postMessage` 的预览 iframe 可视化元素点选控制器。
 */
export function createPreviewInspector(
  iframe: HTMLIFrameElement,
  options: PreviewInspectorOptions,
): PreviewInspectorController | null {
  const targetOrigin = resolveTargetOrigin(iframe, options.targetOrigin);
  if (!targetOrigin || typeof window === 'undefined') {
    options.onError?.(new Error('Preview iframe target origin unavailable'));
    return null;
  }

  const nonce = generateNonce();
  let inspectActive = false;
  let currentTargets: VisualSelectionTarget[] = [];
  let detached = false;

  function post(payload: Record<string, unknown>): void {
    if (detached) return;
    const win = iframe.contentWindow;
    if (!win) return;
    try {
      win.postMessage({ channel: INSPECTOR_CHANNEL, nonce, ...payload }, targetOrigin!);
    } catch {
      // Ignore postMessage failure after iframe unload
    }
  }

  function handleMessage(event: MessageEvent): void {
    if (detached) return;
    if (event.origin !== targetOrigin) return;
    if (iframe.contentWindow && event.source !== iframe.contentWindow) return;
    const data = event.data as Record<string, unknown> | null;
    if (!data || data.channel !== INSPECTOR_CHANNEL || data.nonce !== nonce) return;

    if (data.type === 'ready') {
      post({ type: 'set_active', active: inspectActive });
      post({ type: 'sync_selections', selections: currentTargets });
      return;
    }
    if (data.type === 'select') {
      const sel = sanitizeSelection(data.target, {
        siteId: options.siteId,
        version: options.version,
      });
      if (sel) {
        options.onSelect(sel);
      }
      return;
    }
    if (data.type === 'escape') {
      options.onEscape?.();
    }
  }

  window.addEventListener('message', handleMessage);
  post({
    type: 'init',
    siteId: options.siteId,
    version: options.version,
    active: inspectActive,
    selections: currentTargets,
  });

  return {
    setInspectActive(active: boolean) {
      if (detached || inspectActive === active) return;
      inspectActive = active;
      post({ type: 'set_active', active });
    },
    syncSelections(targets: VisualSelectionTarget[]) {
      if (detached) return;
      currentTargets = targets.filter(
        (item) =>
          item.kind === 'web_element' &&
          item.siteId === options.siteId &&
          item.version === options.version,
      );
      post({ type: 'sync_selections', selections: currentTargets });
    },
    reposition() {
      post({ type: 'reposition' });
    },
    detach() {
      if (detached) return;
      post({ type: 'detach' });
      detached = true;
      window.removeEventListener('message', handleMessage);
      currentTargets = [];
    },
  };
}
