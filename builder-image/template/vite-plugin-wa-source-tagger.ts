import path from 'node:path';
import type { Plugin } from 'vite';
import { parse } from 'vue/compiler-sfc';

const SKIP_TAGS = new Set([
  'template',
  'slot',
  'component',
  'transition',
  'transition-group',
  'transitiongroup',
  'keep-alive',
  'keepalive',
  'teleport',
  'suspense',
]);

interface TemplateAstProp {
  type: number;
  name?: string;
  arg?: {
    type?: number;
    content?: string;
  };
}

interface TemplateAstNode {
  type: number;
  tag?: string;
  tagType?: number;
  props?: TemplateAstProp[];
  children?: TemplateAstNode[];
  loc?: {
    start: {
      offset: number;
      line: number;
      column: number;
    };
  };
}

interface Insertion {
  pos: number;
  text: string;
}

function normalizeRelPath(relPath: string): string {
  return relPath.replace(/\\/g, '/').replace(/^\.\//, '');
}

function hasAttribute(node: TemplateAstNode, attrName: string): boolean {
  if (!Array.isArray(node.props)) return false;
  for (const prop of node.props) {
    // Static attribute (NodeTypes.ATTRIBUTE === 6)
    if (prop.type === 6 && prop.name === attrName) {
      return true;
    }
    // Bound directive v-bind:attr (NodeTypes.DIRECTIVE === 7)
    if (prop.type === 7 && prop.name === 'bind' && prop.arg?.content === attrName) {
      return true;
    }
  }
  return false;
}

function shouldSkipTag(tag: string): boolean {
  const lower = tag.toLowerCase();
  return SKIP_TAGS.has(lower);
}

/**
 * Pure Vue SFC template source tagger using vue/compiler-sfc AST:
 * - Native HTML/SVG elements (tagType === 0) receive `data-wa-loc="src/...:line:col"`
 * - Custom Vue component call sites (tagType === 1) receive `data-wa-owner="src/...:line:col"`
 * Using distinct attribute names prevents Vue 3 single-root fallthrough from overwriting
 * inner element `data-wa-loc` with the parent call site's location.
 */
export function tagVueTemplateSource(code: string, relPath: string): string {
  const normalizedPath = normalizeRelPath(relPath);
  const { descriptor, errors } = parse(code, { filename: normalizedPath });
  if (errors.length > 0 || !descriptor.template) {
    return code;
  }

  const template = descriptor.template;
  if (template.lang && template.lang.toLowerCase() !== 'html') {
    return code;
  }

  const rootAst = template.ast as unknown as TemplateAstNode | undefined;
  if (!rootAst || !Array.isArray(rootAst.children)) {
    return code;
  }

  const templateStartOffset = template.loc.start.offset;
  const insertions: Insertion[] = [];

  function resolveTagStartOffset(node: TemplateAstNode): number | null {
    const tag = node.tag;
    const rawOffset = node.loc?.start?.offset;
    if (!tag || typeof rawOffset !== 'number') return null;

    const expectedPrefix = `<${tag}`;
    if (code.slice(rawOffset, rawOffset + expectedPrefix.length) === expectedPrefix) {
      return rawOffset;
    }

    const shifted = templateStartOffset + rawOffset;
    if (code.slice(shifted, shifted + expectedPrefix.length) === expectedPrefix) {
      return shifted;
    }

    return null;
  }

  function walk(nodes: TemplateAstNode[] | undefined): void {
    if (!Array.isArray(nodes)) return;
    for (const node of nodes) {
      // NodeTypes.ELEMENT === 1
      if (node.type === 1 && node.tag) {
        const isNativeElement = node.tagType === 0;
        const isComponentCallSite = node.tagType === 1;

        if ((isNativeElement || isComponentCallSite) && !shouldSkipTag(node.tag)) {
          const attrName = isNativeElement ? 'data-wa-loc' : 'data-wa-owner';
          if (!hasAttribute(node, attrName)) {
            const startOffset = resolveTagStartOffset(node);
            const line = node.loc?.start?.line;
            const column = node.loc?.start?.column;
            if (
              startOffset !== null &&
              typeof line === 'number' &&
              typeof column === 'number'
            ) {
              const insertPos = startOffset + 1 + node.tag.length;
              const nextChar = code[insertPos];
              if (
                nextChar === ' ' ||
                nextChar === '\t' ||
                nextChar === '\n' ||
                nextChar === '\r' ||
                nextChar === '>' ||
                nextChar === '/'
              ) {
                insertions.push({
                  pos: insertPos,
                  text: ` ${attrName}="${normalizedPath}:${line}:${column}"`,
                });
              }
            }
          }
        }
      }

      if (Array.isArray(node.children) && node.children.length > 0) {
        walk(node.children);
      }
    }
  }

  walk(rootAst.children);

  if (insertions.length === 0) {
    return code;
  }

  insertions.sort((a, b) => b.pos - a.pos);
  let output = code;
  for (const ins of insertions) {
    output = output.slice(0, ins.pos) + ins.text + output.slice(ins.pos);
  }
  return output;
}

export const WA_INSPECTOR_BRIDGE_SCRIPT = `(function () {
  if (typeof window === 'undefined' || window.parent === window) return;
  var CHANNEL = 'wa-preview-inspector';
  var ROOT_ATTR = 'data-wa-inspector-root';
  var STYLE_KEYS = ['color', 'backgroundColor', 'fontSize', 'fontWeight', 'padding', 'borderRadius', 'display'];
  var parentOrigin = '';
  var nonce = '';
  var siteId = 0;
  var version = 0;
  var active = false;
  var hoveredEl = null;
  var currentTargets = [];
  var prevCursor = '';
  var root = null;
  var hoverBox = null;
  var hoverBadge = null;
  var selectionsLayer = null;

  function isAllowedOrigin(origin) {
    if (!origin) return false;
    try {
      var u = new URL(origin);
      if (u.protocol === 'https:') return true;
      return u.protocol === 'http:' && (u.hostname === 'localhost' || u.hostname === '127.0.0.1');
    } catch (e) {
      return false;
    }
  }

  function ensureOverlay() {
    if (root && root.isConnected) return;
    root = document.createElement('div');
    root.setAttribute(ROOT_ATTR, 'true');
    root.style.cssText = 'position:fixed;inset:0;pointer-events:none;z-index:2147483646;overflow:hidden;';
    hoverBox = document.createElement('div');
    hoverBox.setAttribute('data-wa-inspector-hover', 'true');
    hoverBox.style.cssText = 'position:fixed;display:none;pointer-events:none;border:2px solid #0D6E76;background:rgba(13,110,118,0.10);border-radius:4px;box-sizing:border-box;transition:all 60ms ease-out;';
    hoverBadge = document.createElement('div');
    hoverBadge.setAttribute('data-wa-inspector-badge', 'true');
    hoverBadge.style.cssText = 'position:absolute;left:-2px;top:-24px;padding:2px 7px;border-radius:6px;background:#183153;color:#fff;font:11px/16px ui-monospace,SFMono-Regular,Menlo,monospace;white-space:nowrap;box-shadow:0 4px 12px rgba(0,0,0,0.18);';
    hoverBox.appendChild(hoverBadge);
    selectionsLayer = document.createElement('div');
    selectionsLayer.setAttribute('data-wa-inspector-selections', 'true');
    selectionsLayer.style.cssText = 'position:fixed;inset:0;pointer-events:none;';
    root.appendChild(selectionsLayer);
    root.appendChild(hoverBox);
    document.documentElement.appendChild(root);
  }

  function parseLoc(raw) {
    if (!raw) return null;
    var s = String(raw).trim();
    var c1 = s.lastIndexOf(':');
    if (c1 <= 0) return null;
    var c2 = s.lastIndexOf(':', c1 - 1);
    if (c2 > 0) {
      var fp = s.slice(0, c2).trim();
      var ln = Number(s.slice(c2 + 1, c1));
      var col = Number(s.slice(c1 + 1));
      if (fp && Number.isInteger(ln) && ln > 0) {
        return { filePath: fp, line: ln, column: Number.isInteger(col) && col > 0 ? col : null };
      }
    }
    var fp2 = s.slice(0, c1).trim();
    var ln2 = Number(s.slice(c1 + 1));
    return fp2 && Number.isInteger(ln2) && ln2 > 0 ? { filePath: fp2, line: ln2, column: null } : null;
  }

  function buildSelector(el) {
    if (el.id) return '#' + (window.CSS && CSS.escape ? CSS.escape(el.id) : el.id);
    var parts = [], cur = el, depth = 0;
    while (cur && depth < 4 && cur.tagName && cur.tagName.toLowerCase() !== 'html') {
      var tag = cur.tagName.toLowerCase();
      if (tag === 'body') { parts.unshift('body'); break; }
      if (cur.id) { parts.unshift('#' + (window.CSS && CSS.escape ? CSS.escape(cur.id) : cur.id)); break; }
      var seg = tag;
      var cls = Array.prototype.slice.call(cur.classList || []).filter(function (c) { return c && c.indexOf('wa-inspector') !== 0; }).slice(0, 2);
      if (cls.length) seg += cls.map(function (c) { return '.' + (window.CSS && CSS.escape ? CSS.escape(c) : c); }).join('');
      var p = cur.parentElement;
      if (p) {
        var sibs = Array.prototype.filter.call(p.children, function (ch) { return ch.tagName === cur.tagName; });
        if (sibs.length > 1) seg += ':nth-of-type(' + (sibs.indexOf(cur) + 1) + ')';
      }
      parts.unshift(seg);
      cur = p;
      depth += 1;
    }
    return parts.join(' > ') || (el.tagName ? el.tagName.toLowerCase() : 'element');
  }

  function collectSelection(el) {
    var loc = null, owner = null, cur = el;
    while (cur && cur.tagName && cur.tagName.toLowerCase() !== 'html') {
      if (!loc) loc = parseLoc(cur.getAttribute('data-wa-loc'));
      if (!owner) owner = parseLoc(cur.getAttribute('data-wa-owner'));
      if (loc && owner) break;
      cur = cur.parentElement;
    }
    var styles = {};
    try {
      var cs = window.getComputedStyle(el);
      for (var i = 0; i < STYLE_KEYS.length; i++) {
        var val = cs[STYLE_KEYS[i]];
        if (typeof val === 'string' && val.trim()) styles[STYLE_KEYS[i]] = val.trim();
      }
    } catch (e) {}
    var text = (el.textContent || '').replace(/\\s+/g, ' ').trim();
    if (text.length > 120) text = text.slice(0, 119) + '…';
    var html = (el.outerHTML || '').replace(/\\s+/g, ' ').trim();
    if (html.length > 600) html = html.slice(0, 599) + '…';
    return {
      kind: 'web_element',
      siteId: siteId,
      version: version,
      filePath: loc ? loc.filePath : null,
      line: loc ? loc.line : null,
      column: loc ? loc.column : null,
      ownerFilePath: owner ? owner.filePath : null,
      ownerLine: owner ? owner.line : null,
      ownerColumn: owner ? owner.column : null,
      tagName: el.tagName.toLowerCase(),
      selector: buildSelector(el),
      textSnippet: text,
      htmlSnippet: html,
      computedStyles: styles
    };
  }

  function applyRect(box, rect) {
    box.style.left = Math.round(rect.left) + 'px';
    box.style.top = Math.round(rect.top) + 'px';
    box.style.width = Math.max(2, Math.round(rect.width)) + 'px';
    box.style.height = Math.max(2, Math.round(rect.height)) + 'px';
  }

  function hideHover() {
    hoveredEl = null;
    if (hoverBox) hoverBox.style.display = 'none';
  }

  function updateHover(el) {
    if (!active || !el || !el.isConnected) { hideHover(); return; }
    ensureOverlay();
    var rect = el.getBoundingClientRect();
    applyRect(hoverBox, rect);
    var label = '<' + el.tagName.toLowerCase() + '>';
    var cur = el;
    while (cur && cur.tagName && cur.tagName.toLowerCase() !== 'html') {
      var loc = parseLoc(cur.getAttribute('data-wa-loc'));
      if (loc) {
        var base = loc.filePath.split('/').pop() || loc.filePath;
        label += ' · ' + base + ':' + loc.line;
        break;
      }
      cur = cur.parentElement;
    }
    hoverBadge.textContent = label;
    hoverBadge.style.top = rect.top < 28 ? Math.max(2, Math.round(rect.height) + 4) + 'px' : '-24px';
    hoverBox.style.display = 'block';
  }

  function renderBoxes() {
    if (!selectionsLayer) {
      if (!currentTargets.length) return;
      ensureOverlay();
    }
    selectionsLayer.innerHTML = '';
    for (var i = 0; i < currentTargets.length; i++) {
      var item = currentTargets[i];
      if (!item || item.kind !== 'web_element') continue;
      var el = null;
      if (item.filePath && item.line != null) {
        var locVal = item.column != null ? item.filePath + ':' + item.line + ':' + item.column : item.filePath + ':' + item.line;
        try { el = document.querySelector('[data-wa-loc="' + locVal + '"]'); } catch (e) {}
      }
      if (!el && item.selector) {
        try { el = document.querySelector(item.selector); } catch (e) {}
      }
      if (!el || !el.isConnected) continue;
      var rect = el.getBoundingClientRect();
      var box = document.createElement('div');
      box.setAttribute('data-wa-selection-box', String(i + 1));
      box.style.cssText = 'position:fixed;pointer-events:none;border:2px solid #4d6bfe;background:rgba(77,107,254,0.08);border-radius:4px;box-sizing:border-box;';
      applyRect(box, rect);
      var badge = document.createElement('span');
      badge.textContent = '#' + (i + 1);
      badge.style.cssText = 'position:absolute;left:-2px;padding:1px 6px;border-radius:9999px;background:#4d6bfe;color:#fff;font:700 10px/15px ui-monospace,SFMono-Regular,Menlo,monospace;box-shadow:0 2px 8px rgba(77,107,254,0.35);';
      badge.style.top = rect.top < 22 ? '2px' : '-20px';
      box.appendChild(badge);
      selectionsLayer.appendChild(box);
    }
  }

  function reposition() {
    if (active && hoveredEl) updateHover(hoveredEl);
    renderBoxes();
  }

  function resolveEl(raw) {
    var el = raw && raw.nodeType === 1 ? raw : (raw && raw.parentElement ? raw.parentElement : null);
    if (!el || (el.closest && el.closest('[' + ROOT_ATTR + ']'))) return null;
    return el;
  }

  function onMouseMove(e) {
    if (!active) return;
    var el = resolveEl(e.target);
    if (!el) return;
    var tag = el.tagName.toLowerCase();
    if (tag === 'html' || tag === 'body') { hideHover(); return; }
    hoveredEl = el;
    updateHover(el);
  }

  function onClick(e) {
    if (!active) return;
    var el = resolveEl(e.target);
    if (!el) return;
    e.preventDefault();
    e.stopPropagation();
    if (e.stopImmediatePropagation) e.stopImmediatePropagation();
    if (parentOrigin) {
      window.parent.postMessage({ channel: CHANNEL, nonce: nonce, type: 'select', target: collectSelection(el) }, parentOrigin);
    }
  }

  function onKeyDown(e) {
    if (!active || e.key !== 'Escape') return;
    e.preventDefault();
    e.stopPropagation();
    if (parentOrigin) {
      window.parent.postMessage({ channel: CHANNEL, nonce: nonce, type: 'escape' }, parentOrigin);
    }
  }

  function setActive(next) {
    var nextBool = Boolean(next);
    if (active === nextBool) return;
    active = nextBool;
    if (active) {
      ensureOverlay();
      prevCursor = document.documentElement.style.cursor;
      document.documentElement.style.cursor = 'crosshair';
      document.addEventListener('mousemove', onMouseMove, true);
      document.addEventListener('mouseleave', hideHover, true);
      document.addEventListener('click', onClick, true);
      document.addEventListener('keydown', onKeyDown, true);
    } else {
      document.documentElement.style.cursor = prevCursor;
      document.removeEventListener('mousemove', onMouseMove, true);
      document.removeEventListener('mouseleave', hideHover, true);
      document.removeEventListener('click', onClick, true);
      document.removeEventListener('keydown', onKeyDown, true);
      hideHover();
    }
  }

  window.addEventListener('message', function (ev) {
    var d = ev && ev.data;
    if (!d || d.channel !== CHANNEL || ev.source !== window.parent) return;
    if (!isAllowedOrigin(ev.origin)) return;
    if (d.type === 'init') {
      parentOrigin = ev.origin;
      nonce = typeof d.nonce === 'string' ? d.nonce : '';
      siteId = Number(d.siteId || 0);
      version = Number(d.version || 0);
      currentTargets = Array.isArray(d.selections) ? d.selections : [];
      setActive(Boolean(d.active));
      renderBoxes();
      window.parent.postMessage({ channel: CHANNEL, nonce: nonce, type: 'ready' }, parentOrigin);
      return;
    }
    if (!parentOrigin || ev.origin !== parentOrigin || d.nonce !== nonce) return;
    if (d.type === 'set_active') {
      setActive(Boolean(d.active));
    } else if (d.type === 'sync_selections') {
      currentTargets = Array.isArray(d.selections) ? d.selections : [];
      renderBoxes();
    } else if (d.type === 'reposition') {
      reposition();
    } else if (d.type === 'detach') {
      setActive(false);
      currentTargets = [];
      if (root) { root.remove(); root = null; hoverBox = null; hoverBadge = null; selectionsLayer = null; }
    }
  });

  document.addEventListener('scroll', reposition, true);
  window.addEventListener('resize', reposition);
  window.addEventListener('hashchange', reposition);
})();`;

export function waSourceTaggerPlugin(): Plugin {
  let projectRoot = process.cwd();

  return {
    name: 'wa-source-tagger',
    enforce: 'pre',
    configResolved(config) {
      projectRoot = config.root || process.cwd();
    },
    transform(code, id) {
      const cleanId = id.split('?')[0];
      if (!cleanId.endsWith('.vue')) return null;
      if (cleanId.includes('node_modules')) return null;

      const relPath = normalizeRelPath(path.relative(projectRoot, cleanId));
      if (!relPath.startsWith('src/')) return null;

      const tagged = tagVueTemplateSource(code, relPath);
      if (tagged === code) return null;

      return {
        code: tagged,
        map: null,
      };
    },
    transformIndexHtml() {
      return [
        {
          tag: 'script',
          attrs: { 'data-wa-inspector-bridge': 'true' },
          children: WA_INSPECTOR_BRIDGE_SCRIPT,
          injectTo: 'body',
        },
      ];
    },
  };
}

export default waSourceTaggerPlugin;
