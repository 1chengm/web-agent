import {
  basenameOfPath,
  getSelectionKey,
  type VisualSelectionTarget,
  type WebElementSelection,
} from '@/types/selection';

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

const INSPECTOR_ROOT_ATTR = 'data-wa-inspector-root';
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

function escapeCssIdent(ident: string): string {
  if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') {
    return CSS.escape(ident);
  }
  return ident.replace(/[^a-zA-Z0-9_-]/g, '\\$&');
}

export function buildCssSelector(el: Element): string {
  const id = el.getAttribute('id');
  if (id && id.trim().length > 0) {
    return `#${escapeCssIdent(id.trim())}`;
  }

  const parts: string[] = [];
  let cur: Element | null = el;
  let depth = 0;

  while (cur && depth < 4 && cur.tagName.toLowerCase() !== 'html') {
    const tag = cur.tagName.toLowerCase();
    if (tag === 'body') {
      parts.unshift('body');
      break;
    }

    const curId = cur.getAttribute('id');
    if (curId && curId.trim().length > 0) {
      parts.unshift(`#${escapeCssIdent(curId.trim())}`);
      break;
    }

    const classList = Array.from(cur.classList)
      .filter((c) => c.length > 0 && !c.startsWith('wa-inspector'))
      .slice(0, 2);

    let segment = tag;
    if (classList.length > 0) {
      segment += classList.map((c) => `.${escapeCssIdent(c)}`).join('');
    }

    const parent: Element | null = cur.parentElement;
    if (parent) {
      const sameTagSiblings = Array.from(parent.children).filter(
        (child) => child.tagName === cur!.tagName,
      );
      if (sameTagSiblings.length > 1) {
        const idx = sameTagSiblings.indexOf(cur) + 1;
        segment += `:nth-of-type(${idx})`;
      }
    }

    parts.unshift(segment);
    cur = parent;
    depth += 1;
  }

  return parts.join(' > ') || el.tagName.toLowerCase();
}

function extractTextSnippet(el: Element): string {
  const raw = (el.textContent ?? '').replace(/\s+/g, ' ').trim();
  if (raw.length <= MAX_TEXT_SNIPPET) return raw;
  return `${raw.slice(0, MAX_TEXT_SNIPPET - 1)}…`;
}

function extractHtmlSnippet(el: Element): string {
  const raw = (el.outerHTML ?? '').replace(/\s+/g, ' ').trim();
  if (raw.length <= MAX_HTML_SNIPPET) return raw;
  return `${raw.slice(0, MAX_HTML_SNIPPET - 1)}…`;
}

function extractComputedStyles(el: Element): Record<string, string> {
  const result: Record<string, string> = {};
  const win = el.ownerDocument?.defaultView;
  if (!win || typeof win.getComputedStyle !== 'function') return result;

  try {
    const style = win.getComputedStyle(el);
    for (const key of STYLE_KEYS) {
      const val = style[key];
      if (typeof val === 'string' && val.trim().length > 0) {
        result[key] = val.trim();
      }
    }
  } catch {
    // Ignore style computation errors in minimal DOM environments
  }
  return result;
}

export function collectWebElementSelection(
  el: Element,
  ctx: PreviewInspectorContext,
): WebElementSelection {
  let loc: ParsedSourceLocation | null = null;
  let owner: ParsedSourceLocation | null = null;

  let cur: Element | null = el;
  while (cur && cur.tagName.toLowerCase() !== 'html') {
    if (!loc) {
      loc = parseDataWaLoc(cur.getAttribute('data-wa-loc'));
    }
    if (!owner) {
      owner = parseDataWaLoc(cur.getAttribute('data-wa-owner'));
    }
    if (loc && owner) break;
    cur = cur.parentElement;
  }

  return {
    kind: 'web_element',
    siteId: ctx.siteId,
    version: ctx.version,
    filePath: loc?.filePath ?? null,
    line: loc?.line ?? null,
    column: loc?.column ?? null,
    ownerFilePath: owner?.filePath ?? null,
    ownerLine: owner?.line ?? null,
    ownerColumn: owner?.column ?? null,
    tagName: el.tagName.toLowerCase(),
    selector: buildCssSelector(el),
    textSnippet: extractTextSnippet(el),
    htmlSnippet: extractHtmlSnippet(el),
    computedStyles: extractComputedStyles(el),
  };
}

function isElementNode(node: unknown): node is Element {
  return (
    typeof node === 'object' &&
    node !== null &&
    'nodeType' in node &&
    (node as { nodeType: unknown }).nodeType === 1 &&
    typeof (node as { tagName?: unknown }).tagName === 'string'
  );
}

function isInspectorOverlayNode(node: EventTarget | null): boolean {
  if (!isElementNode(node)) return false;
  return node.closest(`[${INSPECTOR_ROOT_ATTR}]`) !== null;
}

function formatHoverLabel(el: Element): string {
  const tag = `<${el.tagName.toLowerCase()}>`;
  let cur: Element | null = el;
  while (cur && cur.tagName.toLowerCase() !== 'html') {
    const loc = parseDataWaLoc(cur.getAttribute('data-wa-loc'));
    if (loc) {
      return `${tag} · ${basenameOfPath(loc.filePath)}:${loc.line}`;
    }
    cur = cur.parentElement;
  }
  return tag;
}

function applyRectToBox(box: HTMLElement, rect: DOMRect): void {
  box.style.left = `${Math.round(rect.left)}px`;
  box.style.top = `${Math.round(rect.top)}px`;
  box.style.width = `${Math.max(2, Math.round(rect.width))}px`;
  box.style.height = `${Math.max(2, Math.round(rect.height))}px`;
}

export function createPreviewInspector(
  iframe: HTMLIFrameElement,
  options: PreviewInspectorOptions,
): PreviewInspectorController | null {
  let doc: Document | null = null;
  let win: Window | null = null;
  try {
    doc = iframe.contentDocument;
    win = iframe.contentWindow;
    if (!doc || !doc.documentElement) return null;
  } catch (err) {
    options.onError?.(err);
    return null;
  }

  const root = doc.createElement('div');
  root.setAttribute(INSPECTOR_ROOT_ATTR, 'true');
  root.style.position = 'fixed';
  root.style.inset = '0';
  root.style.pointerEvents = 'none';
  root.style.zIndex = '2147483646';
  root.style.overflow = 'hidden';

  // Hover highlight box
  const hoverBox = doc.createElement('div');
  hoverBox.setAttribute('data-wa-inspector-hover', 'true');
  hoverBox.style.position = 'fixed';
  hoverBox.style.display = 'none';
  hoverBox.style.pointerEvents = 'none';
  hoverBox.style.border = '2px solid #0D6E76';
  hoverBox.style.backgroundColor = 'rgba(13, 110, 118, 0.10)';
  hoverBox.style.borderRadius = '4px';
  hoverBox.style.boxSizing = 'border-box';
  hoverBox.style.transition = 'all 60ms ease-out';

  const hoverBadge = doc.createElement('div');
  hoverBadge.setAttribute('data-wa-inspector-badge', 'true');
  hoverBadge.style.position = 'absolute';
  hoverBadge.style.left = '-2px';
  hoverBadge.style.top = '-24px';
  hoverBadge.style.padding = '2px 7px';
  hoverBadge.style.borderRadius = '6px';
  hoverBadge.style.backgroundColor = '#183153';
  hoverBadge.style.color = '#ffffff';
  hoverBadge.style.fontFamily = 'ui-monospace, SFMono-Regular, Menlo, monospace';
  hoverBadge.style.fontSize = '11px';
  hoverBadge.style.lineHeight = '16px';
  hoverBadge.style.whiteSpace = 'nowrap';
  hoverBadge.style.boxShadow = '0 4px 12px rgba(0,0,0,0.18)';
  hoverBox.appendChild(hoverBadge);

  const selectionsLayer = doc.createElement('div');
  selectionsLayer.setAttribute('data-wa-inspector-selections', 'true');
  selectionsLayer.style.position = 'fixed';
  selectionsLayer.style.inset = '0';
  selectionsLayer.style.pointerEvents = 'none';

  root.appendChild(selectionsLayer);
  root.appendChild(hoverBox);
  doc.documentElement.appendChild(root);

  let inspectActive = false;
  let hoveredEl: Element | null = null;
  let currentTargets: VisualSelectionTarget[] = [];
  const elementCache = new Map<string, Element>();
  let detached = false;
  let previousCursor = '';

  function hideHover(): void {
    hoveredEl = null;
    hoverBox.style.display = 'none';
  }

  function updateHoverBox(el: Element | null): void {
    if (!inspectActive || !el || !el.isConnected) {
      hideHover();
      return;
    }
    const rect = el.getBoundingClientRect();
    applyRectToBox(hoverBox, rect);
    hoverBadge.textContent = formatHoverLabel(el);
    hoverBadge.style.top = rect.top < 28 ? `${Math.max(2, Math.round(rect.height) + 4)}px` : '-24px';
    hoverBox.style.display = 'block';
  }

  function resolveElementForTarget(target: WebElementSelection): Element | null {
    if (!doc) return null;
    const key = getSelectionKey(target);
    const cached = elementCache.get(key);
    if (cached && cached.isConnected) {
      return cached;
    }
    if (cached && !cached.isConnected) {
      elementCache.delete(key);
    }

    if (target.filePath && target.line != null) {
      const locValue =
        target.column != null
          ? `${target.filePath}:${target.line}:${target.column}`
          : `${target.filePath}:${target.line}`;
      try {
        const byLoc = doc.querySelector(`[data-wa-loc="${locValue}"]`);
        if (byLoc && byLoc.isConnected) {
          elementCache.set(key, byLoc);
          return byLoc;
        }
      } catch {
        // Ignore invalid attribute selector
      }
    }

    if (target.selector) {
      try {
        const bySel = doc.querySelector(target.selector);
        if (bySel && bySel.isConnected) {
          elementCache.set(key, bySel);
          return bySel;
        }
      } catch {
        // Ignore invalid selector
      }
    }

    return null;
  }

  function renderSelectionBoxes(): void {
    if (detached || !doc) return;
    selectionsLayer.innerHTML = '';

    currentTargets.forEach((item, idx) => {
      if (item.kind !== 'web_element') return;
      if (item.siteId !== options.siteId || item.version !== options.version) return;

      const el = resolveElementForTarget(item);
      if (!el || !el.isConnected) return;

      const rect = el.getBoundingClientRect();
      const box = doc!.createElement('div');
      box.setAttribute('data-wa-selection-box', String(idx + 1));
      box.style.position = 'fixed';
      box.style.pointerEvents = 'none';
      box.style.border = '2px solid #4d6bfe';
      box.style.backgroundColor = 'rgba(77, 107, 254, 0.08)';
      box.style.borderRadius = '4px';
      box.style.boxSizing = 'border-box';
      applyRectToBox(box, rect);

      const badge = doc!.createElement('span');
      badge.setAttribute('data-wa-selection-badge', String(idx + 1));
      badge.textContent = `#${idx + 1}`;
      badge.style.position = 'absolute';
      badge.style.left = '-2px';
      badge.style.top = rect.top < 22 ? '2px' : '-20px';
      badge.style.padding = '1px 6px';
      badge.style.borderRadius = '9999px';
      badge.style.backgroundColor = '#4d6bfe';
      badge.style.color = '#ffffff';
      badge.style.fontFamily = 'ui-monospace, SFMono-Regular, Menlo, monospace';
      badge.style.fontSize = '10px';
      badge.style.fontWeight = '700';
      badge.style.lineHeight = '15px';
      badge.style.boxShadow = '0 2px 8px rgba(77, 107, 254, 0.35)';

      box.appendChild(badge);
      selectionsLayer.appendChild(box);
    });
  }

  function reposition(): void {
    if (detached) return;
    if (inspectActive && hoveredEl) {
      updateHoverBox(hoveredEl);
    }
    renderSelectionBoxes();
  }

  function handleMouseMove(event: MouseEvent): void {
    if (!inspectActive) return;
    const rawTarget = event.target;
    const target = isElementNode(rawTarget)
      ? rawTarget
      : rawTarget && typeof rawTarget === 'object' && 'parentElement' in rawTarget
        ? (rawTarget as { parentElement?: Element | null }).parentElement ?? null
        : null;
    if (!target || isInspectorOverlayNode(target)) {
      return;
    }
    if (target.tagName.toLowerCase() === 'html' || target.tagName.toLowerCase() === 'body') {
      hideHover();
      return;
    }
    hoveredEl = target;
    updateHoverBox(target);
  }

  function handleMouseLeave(): void {
    if (!inspectActive) return;
    hideHover();
  }

  function handleClick(event: MouseEvent): void {
    if (!inspectActive) return;
    const rawTarget = event.target;
    const target = isElementNode(rawTarget)
      ? rawTarget
      : rawTarget && typeof rawTarget === 'object' && 'parentElement' in rawTarget
        ? (rawTarget as { parentElement?: Element | null }).parentElement ?? null
        : null;
    if (!target || isInspectorOverlayNode(target)) {
      return;
    }
    event.preventDefault();
    event.stopPropagation();
    event.stopImmediatePropagation?.();

    const selection = collectWebElementSelection(target, {
      siteId: options.siteId,
      version: options.version,
    });
    elementCache.set(getSelectionKey(selection), target);
    options.onSelect(selection);
  }

  function handleKeyDown(event: KeyboardEvent): void {
    if (!inspectActive) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      options.onEscape?.();
    }
  }

  // Always keep scroll/resize/hashchange/mutation listeners active while attached so #1..#5 boxes stay aligned
  doc.addEventListener('scroll', reposition, true);
  win?.addEventListener('resize', reposition);
  win?.addEventListener('hashchange', reposition);

  let mutationObserver: MutationObserver | null = null;
  if (typeof MutationObserver !== 'undefined' && doc.body) {
    mutationObserver = new MutationObserver(() => {
      reposition();
    });
    mutationObserver.observe(doc.body, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['class', 'style', 'hidden'],
    });
  }

  function setInspectActive(active: boolean): void {
    if (detached || !doc || inspectActive === active) return;
    inspectActive = active;

    if (active) {
      previousCursor = doc.documentElement.style.cursor;
      doc.documentElement.style.cursor = 'crosshair';
      doc.addEventListener('mousemove', handleMouseMove, true);
      doc.addEventListener('mouseleave', handleMouseLeave, true);
      doc.addEventListener('click', handleClick, true);
      doc.addEventListener('keydown', handleKeyDown, true);
    } else {
      doc.documentElement.style.cursor = previousCursor;
      doc.removeEventListener('mousemove', handleMouseMove, true);
      doc.removeEventListener('mouseleave', handleMouseLeave, true);
      doc.removeEventListener('click', handleClick, true);
      doc.removeEventListener('keydown', handleKeyDown, true);
      hideHover();
    }
  }

  function syncSelections(targets: VisualSelectionTarget[]): void {
    currentTargets = [...targets];
    renderSelectionBoxes();
  }

  function detach(): void {
    if (detached) return;
    setInspectActive(false);
    detached = true;

    mutationObserver?.disconnect();
    mutationObserver = null;

    if (doc) {
      doc.removeEventListener('scroll', reposition, true);
    }
    win?.removeEventListener('resize', reposition);
    win?.removeEventListener('hashchange', reposition);

    root.remove();
    elementCache.clear();
    currentTargets = [];
    hoveredEl = null;
  }

  return {
    setInspectActive,
    syncSelections,
    reposition,
    detach,
  };
}
