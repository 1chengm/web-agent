export interface CodeToken {
  text: string;
  className?: string;
}

type HljsCore = typeof import('highlight.js/lib/core').default;

const EXT_TO_LANG: Record<string, string> = {
  vue: 'xml',
  html: 'xml',
  htm: 'xml',
  svg: 'xml',
  xml: 'xml',
  ts: 'typescript',
  tsx: 'typescript',
  mts: 'typescript',
  js: 'javascript',
  jsx: 'javascript',
  mjs: 'javascript',
  cjs: 'javascript',
  json: 'json',
  css: 'css',
  scss: 'scss',
  py: 'python',
  java: 'java',
  sql: 'sql',
  sh: 'bash',
  bash: 'bash',
  zsh: 'bash',
  yaml: 'yaml',
  yml: 'yaml',
  md: 'markdown',
  markdown: 'markdown',
};

let hljsPromise: Promise<HljsCore> | null = null;

async function getHighlighter(): Promise<HljsCore> {
  if (!hljsPromise) {
    hljsPromise = (async () => {
      const [
        coreMod,
        xmlMod,
        jsMod,
        tsMod,
        cssMod,
        scssMod,
        jsonMod,
        pyMod,
        javaMod,
        sqlMod,
        bashMod,
        yamlMod,
        mdMod,
      ] = await Promise.all([
        import('highlight.js/lib/core'),
        import('highlight.js/lib/languages/xml'),
        import('highlight.js/lib/languages/javascript'),
        import('highlight.js/lib/languages/typescript'),
        import('highlight.js/lib/languages/css'),
        import('highlight.js/lib/languages/scss'),
        import('highlight.js/lib/languages/json'),
        import('highlight.js/lib/languages/python'),
        import('highlight.js/lib/languages/java'),
        import('highlight.js/lib/languages/sql'),
        import('highlight.js/lib/languages/bash'),
        import('highlight.js/lib/languages/yaml'),
        import('highlight.js/lib/languages/markdown'),
      ]);
      const hljs = coreMod.default;
      hljs.registerLanguage('xml', xmlMod.default);
      hljs.registerLanguage('javascript', jsMod.default);
      hljs.registerLanguage('typescript', tsMod.default);
      hljs.registerLanguage('css', cssMod.default);
      hljs.registerLanguage('scss', scssMod.default);
      hljs.registerLanguage('json', jsonMod.default);
      hljs.registerLanguage('python', pyMod.default);
      hljs.registerLanguage('java', javaMod.default);
      hljs.registerLanguage('sql', sqlMod.default);
      hljs.registerLanguage('bash', bashMod.default);
      hljs.registerLanguage('yaml', yamlMod.default);
      hljs.registerLanguage('markdown', mdMod.default);
      return hljs;
    })();
  }
  return hljsPromise;
}

export function resolveHighlightLanguage(filenameOrPath?: string | null): string | null {
  if (!filenameOrPath) return null;
  const dot = filenameOrPath.lastIndexOf('.');
  if (dot < 0 || dot === filenameOrPath.length - 1) return null;
  const ext = filenameOrPath.slice(dot + 1).toLowerCase();
  return EXT_TO_LANG[ext] ?? null;
}

export function plainCodeLines(code: string): CodeToken[][] {
  if (!code) return [[]];
  return code.split('\n').map((line) => (line.length > 0 ? [{ text: line }] : []));
}

function decodeHtmlEntities(raw: string): string {
  return raw
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#x27;|&#39;/g, "'")
    .replace(/&amp;/g, '&');
}

/**
 * 将 highlight.js 输出的受控 span 片段安全解析为按行切分的纯文本 Token 数组，
 * 渲染侧通过 Vue 文本插值（零 v-html）展示，天然免疫 XSS 且保持 <pre><code>.textContent 精确一致。
 */
export function parseHighlightedHtmlToLines(html: string): CodeToken[][] {
  const lines: CodeToken[][] = [[]];
  const classStack: string[] = [];
  const tagRegex = /<span class="([^"]+)">|<\/span>/g;

  const pushText = (rawChunk: string) => {
    if (!rawChunk) return;
    const decoded = decodeHtmlEntities(rawChunk);
    const activeClass = classStack.length > 0 ? classStack[classStack.length - 1] : undefined;
    const parts = decoded.split('\n');
    for (let i = 0; i < parts.length; i += 1) {
      if (i > 0) {
        lines.push([]);
      }
      const segment = parts[i];
      if (segment.length > 0) {
        lines[lines.length - 1].push(
          activeClass ? { text: segment, className: activeClass } : { text: segment },
        );
      }
    }
  };

  let lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = tagRegex.exec(html)) !== null) {
    if (match.index > lastIndex) {
      pushText(html.slice(lastIndex, match.index));
    }
    if (match[1] !== undefined) {
      const safeClasses = match[1]
        .split(/\s+/)
        .filter((cls) => /^hljs-[a-zA-Z0-9_-]+$/.test(cls))
        .join(' ');
      classStack.push(safeClasses);
    } else if (classStack.length > 0) {
      classStack.pop();
    }
    lastIndex = tagRegex.lastIndex;
  }

  if (lastIndex < html.length) {
    pushText(html.slice(lastIndex));
  }

  return lines;
}

const MAX_HIGHLIGHT_CHARS = 180_000;

export async function highlightCodeToLines(
  code: string,
  filenameOrPath?: string | null,
): Promise<CodeToken[][]> {
  if (!code || code.length > MAX_HIGHLIGHT_CHARS) {
    return plainCodeLines(code);
  }
  const lang = resolveHighlightLanguage(filenameOrPath);
  if (!lang) {
    return plainCodeLines(code);
  }
  try {
    const hljs = await getHighlighter();
    const { value } = hljs.highlight(code, { language: lang, ignoreIllegals: true });
    return parseHighlightedHtmlToLines(value);
  } catch {
    return plainCodeLines(code);
  }
}
