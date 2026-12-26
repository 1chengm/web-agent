import type { ResolvedTheme } from '@/utils/theme';

export const WIDGET_CHANNEL = 'wa-inline-widget';
export const WIDGET_INNER_CHANNEL = 'wa-inline-widget-inner';
export const MIN_WIDGET_HEIGHT = 160;
export const MAX_WIDGET_HEIGHT = 640;
export const DEFAULT_WIDGET_HEIGHT = 380;

const CSS_VAR_DEFAULTS: Record<ResolvedTheme, Record<string, string>> = {
  light: {
    '--wa-bg-canvas': '#ffffff',
    '--wa-bg-surface': '#ffffff',
    '--wa-bg-elevated': '#ffffff',
    '--wa-bg-subtle': '#f3f4f6',
    '--wa-border': 'rgba(15, 23, 42, 0.10)',
    '--wa-border-strong': 'rgba(15, 23, 42, 0.18)',
    '--wa-text-primary': '#111827',
    '--wa-text-secondary': '#4b5563',
    '--wa-text-muted': '#6b7280',
    '--wa-brand': '#4d6bfe',
    '--wa-brand-fg': '#ffffff',
    '--wa-brand-soft': '#eef4ff',
    '--wa-brand-text': '#2b4de6',
    '--wa-emerald-text': '#047857',
  },
  dark: {
    '--wa-bg-canvas': '#14161b',
    '--wa-bg-surface': '#1c2028',
    '--wa-bg-elevated': '#20242e',
    '--wa-bg-subtle': '#262b36',
    '--wa-border': 'rgba(148, 163, 184, 0.16)',
    '--wa-border-strong': 'rgba(148, 163, 184, 0.28)',
    '--wa-text-primary': '#f1f5f9',
    '--wa-text-secondary': '#a1acc0',
    '--wa-text-muted': '#7d899f',
    '--wa-brand': '#5c7cfa',
    '--wa-brand-fg': '#ffffff',
    '--wa-brand-soft': 'rgba(92, 124, 250, 0.18)',
    '--wa-brand-text': '#93b0ff',
    '--wa-emerald-text': '#34d399',
  },
};

export interface EpsilonRuntimeConfig {
  sandboxOrigin?: string;
}

declare global {
  interface Window {
    __EPSILON_RUNTIME__?: EpsilonRuntimeConfig;
  }
}

/**
 * 解析当前生效的独立沙箱源地址。
 */
export function getSandboxOrigin(): string {
  const runtimeRaw =
    typeof window !== 'undefined' ? window.__EPSILON_RUNTIME__?.sandboxOrigin : undefined;
  const envRaw =
    typeof import.meta !== 'undefined' && import.meta.env
      ? (import.meta.env.VITE_SANDBOX_ORIGIN as string | undefined)
      : undefined;
  const candidate = (runtimeRaw || envRaw || '').trim();
  if (!candidate) return '';

  try {
    const parsed = new URL(candidate);
    const isAllowedProto =
      parsed.protocol === 'https:' ||
      (parsed.protocol === 'http:' &&
        (parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1'));
    if (!isAllowedProto) return '';
    if (typeof window !== 'undefined' && parsed.origin === window.location.origin) {
      return '';
    }
    return parsed.origin;
  } catch {
    return '';
  }
}

/**
 * 生成单次交互卡片通信校验令牌。
 */
export function generateWidgetToken(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `w-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

/**
 * 将交互卡片高度限制在安全展示区间内。
 */
export function clampWidgetHeight(raw: unknown): number {
  const num = Number(raw);
  if (!Number.isFinite(num) || num <= 0) {
    return DEFAULT_WIDGET_HEIGHT;
  }
  return Math.max(MIN_WIDGET_HEIGHT, Math.min(MAX_WIDGET_HEIGHT, Math.round(num)));
}

/**
 * 拼装跨源沙箱代理页 URL。
 */
export function buildWidgetProxyUrl(
  sandboxOrigin: string,
  token: string,
  parentOrigin: string,
): string {
  const params = new URLSearchParams();
  params.set('t', token);
  if (parentOrigin) {
    params.set('parentOrigin', parentOrigin);
  }
  return `${sandboxOrigin}/widget-proxy.html?${params.toString()}`;
}

/**
 * 读取当前主题对应的 `--wa-*` 语义 CSS 变量快照。
 */
export function readThemeCssVars(theme: ResolvedTheme): Record<string, string> {
  const defaults = { ...CSS_VAR_DEFAULTS[theme] };
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return defaults;
  }
  try {
    const computed = window.getComputedStyle(document.documentElement);
    for (const key of Object.keys(defaults)) {
      const val = computed.getPropertyValue(key).trim();
      if (val && !/[;{}<>]/.test(val)) {
        defaults[key] = val;
      }
    }
  } catch {
    // Minimal test DOM fallback
  }
  return defaults;
}

function buildCssVarsDeclaration(cssVars: Record<string, string>, theme: ResolvedTheme): string {
  const lines = [`color-scheme: ${theme};`];
  for (const [key, value] of Object.entries(cssVars)) {
    if (/^--wa-[a-z0-9-]+$/i.test(key) && typeof value === 'string' && !/[;{}<>]/.test(value)) {
      lines.push(`${key}: ${value};`);
    }
  }
  return `:root { ${lines.join(' ')} }`;
}

function escapeScriptEndTag(raw: string): string {
  return raw.replace(/<\/script/gi, '<\\/script');
}

function buildBaseCss(cssVars: Record<string, string>, theme: ResolvedTheme): string {
  const varsCss = buildCssVarsDeclaration(cssVars, theme);
  return (
    `${varsCss} *,*::before,*::after{box-sizing:border-box;}` +
    ` html,body{margin:0;padding:0;background:var(--wa-bg-surface,#ffffff);color:var(--wa-text-primary,#111827);` +
    `font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"PingFang SC","Microsoft YaHei",sans-serif;` +
    `font-size:14px;line-height:1.6;-webkit-font-smoothing:antialiased;}` +
    ` body{padding:12px 16px 16px;overflow-x:auto;} button,input,select,textarea{font:inherit;color:inherit;}`
  );
}

/**
 * 从流式未闭合 HTML 片段中拆分 `<style>` 样式与无 `<script>` 的可渲染正文。
 */
export function extractStreamingWidgetParts(partialCode: string): {
  styles: string;
  bodyHtml: string;
} {
  if (!partialCode) {
    return { styles: '', bodyHtml: '' };
  }

  const styleChunks: string[] = [];
  let working = partialCode.replace(/<style\b[^>]*>([\s\S]*?)<\/style>/gi, (_m, css: string) => {
    if (css) styleChunks.push(css);
    return '';
  });

  const openStyleIdx = working.search(/<style\b[^>]*>/i);
  if (openStyleIdx >= 0) {
    const startEnd = working.indexOf('>', openStyleIdx);
    if (startEnd >= 0) {
      styleChunks.push(working.slice(startEnd + 1));
    }
    working = working.slice(0, openStyleIdx);
  }

  working = working.replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '');
  const openScriptIdx = working.search(/<script\b/i);
  if (openScriptIdx >= 0) {
    working = working.slice(0, openScriptIdx);
  }

  // 裁剪尾部尚未闭合的半截标签，避免流式中间帧闪烁裸标签文本
  const lastLt = working.lastIndexOf('<');
  const lastGt = working.lastIndexOf('>');
  if (lastLt > lastGt) {
    working = working.slice(0, lastLt);
  }

  return {
    styles: styleChunks.join('\n'),
    bodyHtml: working.trim(),
  };
}

/**
 * 组装流式渐进渲染期沙箱文档壳，通过 `stream_patch` 消息原地更新样式与 DOM。
 */
export function buildWidgetStreamingSrcdoc(
  theme: ResolvedTheme,
  cssVars: Record<string, string>,
  token: string,
  channel: string = WIDGET_CHANNEL,
): string {
  const csp =
    "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
    "img-src data: blob:; font-src data:; connect-src 'none'; form-action 'none';";
  const safeTokenJson = escapeScriptEndTag(JSON.stringify(token));
  const safeChannelJson = JSON.stringify(channel);
  const baseCss = buildBaseCss(cssVars, theme);

  const streamScript = `(function(){
  var TOKEN=${safeTokenJson};
  var CH=${safeChannelJson};
  function post(type,payload){try{window.parent.postMessage({channel:CH,token:TOKEN,type:type,payload:payload},'*');}catch(e){}}
  var raf=0,lastH=0;
  function measure(){raf=0;var b=document.body,e=document.documentElement;if(!b||!e)return;var h=Math.max(b.scrollHeight,b.offsetHeight,e.scrollHeight);if(h>0&&Math.abs(h-lastH)>=2){lastH=h;post('resize',{height:h});}}
  function schedule(){if(!raf)raf=requestAnimationFrame(measure);}
  window.addEventListener('message',function(ev){
    var d=ev&&ev.data;if(!d||d.channel!==CH||d.token!==TOKEN)return;
    if(d.type==='theme'&&d.payload){
      var root=document.documentElement;
      if(d.payload.theme==='dark'||d.payload.theme==='light'){root.style.colorScheme=d.payload.theme;root.dataset.theme=d.payload.theme;}
      var vars=d.payload.cssVars||{};
      Object.keys(vars).forEach(function(k){if(/^--wa-[a-z0-9-]+$/i.test(k)&&typeof vars[k]==='string'){root.style.setProperty(k,vars[k]);}});
    } else if(d.type==='stream_patch'&&d.payload){
      var styleEl=document.getElementById('wa-live-style');
      var rootEl=document.getElementById('wa-live-root');
      if(styleEl&&typeof d.payload.styles==='string'){styleEl.textContent=d.payload.styles;}
      if(rootEl&&typeof d.payload.bodyHtml==='string'){rootEl.innerHTML=d.payload.bodyHtml;}
      schedule();
    }
  });
  window.addEventListener('load',function(){post('stream_ready',{ok:true});schedule();});
  if(typeof ResizeObserver==='function'){new ResizeObserver(schedule).observe(document.documentElement);}
})();`;

  return (
    `<!doctype html><html lang="zh-CN" data-theme="${theme}"><head>` +
    `<meta charset="UTF-8"/>` +
    `<meta name="viewport" content="width=device-width,initial-scale=1.0"/>` +
    `<meta http-equiv="Content-Security-Policy" content="${csp}"/>` +
    `<style>${baseCss}</style>` +
    `<style id="wa-live-style"></style>` +
    `<script>${streamScript}<\/script>` +
    `</head><body><div id="wa-live-root"></div></body></html>`
  );
}

/**
 * 组装带有严格 CSP、主题变量、`ResizeObserver` 与 `window.waBridge` 的沙箱 HTML 文档。
 */
export function buildWidgetSrcdoc(
  userHtml: string,
  theme: ResolvedTheme,
  cssVars: Record<string, string>,
  token: string,
  channel: string = WIDGET_CHANNEL,
): string {
  const csp =
    "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
    "img-src data: blob:; font-src data:; connect-src 'none'; form-action 'none';";
  const safeTokenJson = escapeScriptEndTag(JSON.stringify(token));
  const safeChannelJson = JSON.stringify(channel);
  const baseCss = buildBaseCss(cssVars, theme);

  const bridgeScript = `(function(){
  var TOKEN=${safeTokenJson};
  var CH=${safeChannelJson};
  function post(type,payload){try{window.parent.postMessage({channel:CH,token:TOKEN,type:type,payload:payload},'*');}catch(e){}}
  window.waBridge=Object.freeze({
    sendPrompt:function(text,data){var msg=typeof text==='string'?text.trim():'';if(!msg)return;post('send_prompt',{text:msg.slice(0,4000),data:data||null});},
    copy:function(text){if(typeof text!=='string'||!text)return;post('copy',{text:text.slice(0,20000)});},
    resize:function(h){var n=Number(h);if(Number.isFinite(n)&&n>0)post('resize',{height:Math.round(n)});}
  });
  window.sendPrompt=window.waBridge.sendPrompt;
  window.addEventListener('message',function(ev){
    var d=ev&&ev.data;if(!d||d.channel!==CH||d.token!==TOKEN)return;
    if(d.type==='theme'&&d.payload){
      var root=document.documentElement;
      if(d.payload.theme==='dark'||d.payload.theme==='light'){root.style.colorScheme=d.payload.theme;root.dataset.theme=d.payload.theme;}
      var vars=d.payload.cssVars||{};
      Object.keys(vars).forEach(function(k){if(/^--wa-[a-z0-9-]+$/i.test(k)&&typeof vars[k]==='string'){root.style.setProperty(k,vars[k]);}});
    }
  });
  var raf=0,lastH=0;
  function measure(){raf=0;var b=document.body,e=document.documentElement;if(!b||!e)return;var h=Math.max(b.scrollHeight,b.offsetHeight,e.scrollHeight);if(h>0&&Math.abs(h-lastH)>=2){lastH=h;post('resize',{height:h});}}
  function schedule(){if(!raf)raf=requestAnimationFrame(measure);}
  window.addEventListener('load',schedule);
  if(typeof ResizeObserver==='function'){new ResizeObserver(schedule).observe(document.documentElement);}
  setTimeout(schedule,60);setTimeout(schedule,240);
})();`;

  return (
    `<!doctype html><html lang="zh-CN" data-theme="${theme}"><head>` +
    `<meta charset="UTF-8"/>` +
    `<meta name="viewport" content="width=device-width,initial-scale=1.0"/>` +
    `<meta http-equiv="Content-Security-Policy" content="${csp}"/>` +
    `<style>${baseCss}</style>` +
    `<script>${bridgeScript}<\/script>` +
    `</head><body>${userHtml}</body></html>`
  );
}
