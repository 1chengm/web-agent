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
  };
}

export default waSourceTaggerPlugin;
