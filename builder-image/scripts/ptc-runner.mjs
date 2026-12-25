#!/usr/bin/env node
/**
 * Epsilon PTC（Programmatic Tool Calling）沙箱内异步 TypeScript/JavaScript 编排运行时。
 *
 * 用法：node runner.mjs <codeFile> [workspaceRoot]
 * - 将用户编写的异步函数体包装为 ESM 模块，优先使用全局预装的 esbuild 毫秒级剥离 TypeScript 类型；
 * - 注入受控工作区 `tools` SDK（sh / readFile / writeFiles / editFile / glob / grep / fetch / html2pdf）；
 * - 捕获 console 输出与函数返回值，以紧凑文本回传上下文。
 */
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';
import { html2pdf as runHtml2Pdf } from './html2pdf.mjs';

const FORBIDDEN_WRITE_PREFIXES = ['node_modules/', 'dist/', '.git/', '.skills-cache/', 'uploads/'];
const IGNORED_SCAN_DIRS = new Set(['node_modules', '.git', 'dist', '.next', '__pycache__']);
const MAX_BATCH_WRITE_FILES = 50;
const MAX_RETURN_CHARS = 48_000;

function normalizeWorkspaceRelPath(rawPath, forWrite) {
  if (typeof rawPath !== 'string' || !rawPath.trim()) {
    throw new Error('path 不能为空');
  }
  const unix = rawPath.trim().replace(/\\/g, '/');
  if (unix.includes('\0')) {
    throw new Error('path 包含非法空字符');
  }
  if (unix.startsWith('/')) {
    throw new Error(`请使用工作区相对路径，禁止访问绝对路径: ${rawPath}`);
  }
  let normalized = path.posix.normalize(unix);
  if (normalized === '..' || normalized.startsWith('../')) {
    throw new Error(`禁止路径穿越: ${rawPath}`);
  }
  if (normalized.startsWith('./')) {
    normalized = normalized.slice(2);
  }
  if (forWrite) {
    if (!normalized || normalized === '.') {
      throw new Error(`写入路径必须指向具体文件: ${rawPath}`);
    }
    const lower = normalized.toLowerCase();
    for (const prefix of FORBIDDEN_WRITE_PREFIXES) {
      if (lower.startsWith(prefix) || lower === prefix.slice(0, -1)) {
        throw new Error(`禁止直接写入受保护只读目录: ${normalized}`);
      }
    }
    const base = path.posix.basename(lower);
    if (base === '.env' || base.startsWith('.env.')) {
      throw new Error(`禁止创建或修改环境变量文件: ${normalized}`);
    }
  }
  return normalized;
}

function resolveSafePath(workspaceRoot, rawPath, forWrite) {
  const rel = normalizeWorkspaceRelPath(rawPath, forWrite);
  const absRoot = path.resolve(workspaceRoot);
  const absTarget = path.resolve(absRoot, rel);
  if (absTarget !== absRoot && !absTarget.startsWith(absRoot + path.sep)) {
    throw new Error(`禁止越界访问工作区外部路径: ${rawPath}`);
  }
  return { rel, abs: absTarget };
}

function globToRegExp(pattern) {
  let normalized = String(pattern || '**/*').trim().replace(/\\/g, '/');
  if (normalized.startsWith('./')) normalized = normalized.slice(2);
  let regex = '^';
  for (let i = 0; i < normalized.length; i++) {
    const ch = normalized[i];
    if (ch === '*') {
      if (normalized[i + 1] === '*') {
        if (normalized[i + 2] === '/') {
          regex += '(?:.*/)?';
          i += 2;
        } else {
          regex += '.*';
          i += 1;
        }
      } else {
        regex += '[^/]*';
      }
    } else if (ch === '?') {
      regex += '[^/]';
    } else if ('.+^$()|[]{}\\'.includes(ch)) {
      regex += '\\' + ch;
    } else {
      regex += ch;
    }
  }
  regex += '$';
  return new RegExp(regex);
}

function walkFiles(baseDir, relPrefix, out, limit = 5000) {
  if (out.length >= limit) return;
  let entries;
  try {
    entries = fs.readdirSync(baseDir, { withFileTypes: true });
  } catch {
    return;
  }
  for (const entry of entries) {
    if (out.length >= limit) return;
    if (entry.isDirectory()) {
      if (IGNORED_SCAN_DIRS.has(entry.name)) continue;
      walkFiles(path.join(baseDir, entry.name), relPrefix ? `${relPrefix}/${entry.name}` : entry.name, out, limit);
    } else if (entry.isFile()) {
      out.push(relPrefix ? `${relPrefix}/${entry.name}` : entry.name);
    }
  }
}

function createTools(workspaceRoot) {
  return {
    async sh(command, opts = {}) {
      if (typeof command !== 'string' || !command.trim()) {
        throw new Error('tools.sh: command 不能为空');
      }
      const timeoutSec = Math.max(1, Math.min(600, Number(opts.timeoutSec || 120)));
      const cwd = opts.cwd ? resolveSafePath(workspaceRoot, opts.cwd, false).abs : workspaceRoot;
      return new Promise((resolve) => {
        const child = spawn('bash', ['-lc', command], { cwd, env: process.env });
        const outChunks = [];
        const errChunks = [];
        let killedByTimeout = false;

        const timer = setTimeout(() => {
          killedByTimeout = true;
          try {
            child.kill('SIGTERM');
          } catch {
            // ignore
          }
          setTimeout(() => {
            try {
              if (child.exitCode === null) child.kill('SIGKILL');
            } catch {
              // ignore
            }
          }, 2000).unref();
        }, timeoutSec * 1000);

        child.stdout.on('data', (c) => outChunks.push(c));
        child.stderr.on('data', (c) => errChunks.push(c));
        child.on('error', (err) => {
          clearTimeout(timer);
          resolve({ exitCode: -1, stdout: '', stderr: String(err), ok: false });
        });
        child.on('close', (code) => {
          clearTimeout(timer);
          const exitCode = killedByTimeout ? 124 : (code ?? -1);
          const stdout = Buffer.concat(outChunks).toString('utf8');
          const stderr =
            Buffer.concat(errChunks).toString('utf8') +
            (killedByTimeout ? `\n[timeout after ${timeoutSec}s]` : '');
          resolve({ exitCode, stdout, stderr, ok: exitCode === 0 });
        });
      });
    },

    async readFile(relPath, opts = {}) {
      const { abs } = resolveSafePath(workspaceRoot, relPath, false);
      const raw = await fs.promises.readFile(abs, 'utf8');
      if (opts.offset == null && opts.limit == null) {
        return raw;
      }
      const lines = raw.split(/\r?\n/);
      const start = Math.max(0, Number(opts.offset || 1) - 1);
      const end = opts.limit != null ? start + Math.max(0, Number(opts.limit)) : lines.length;
      return lines.slice(start, end).join('\n');
    },

    async writeFiles(files) {
      if (!Array.isArray(files) || files.length === 0) {
        throw new Error('tools.writeFiles: files 必须是非空数组');
      }
      if (files.length > MAX_BATCH_WRITE_FILES) {
        throw new Error(`tools.writeFiles: 单次最多写入 ${MAX_BATCH_WRITE_FILES} 个文件`);
      }
      const written = [];
      for (const item of files) {
        if (!item || typeof item.path !== 'string' || item.content == null) {
          throw new Error('tools.writeFiles: 每项必须包含 path 与 content');
        }
        const { rel, abs } = resolveSafePath(workspaceRoot, item.path, true);
        await fs.promises.mkdir(path.dirname(abs), { recursive: true });
        await fs.promises.writeFile(abs, String(item.content), 'utf8');
        written.push(rel);
      }
      return { written };
    },

    async editFile(relPath, oldString, newString, replaceAll = false) {
      if (typeof oldString !== 'string' || oldString.length === 0) {
        throw new Error('tools.editFile: oldString 不能为空');
      }
      const { abs } = resolveSafePath(workspaceRoot, relPath, true);
      const content = await fs.promises.readFile(abs, 'utf8');
      if (!content.includes(oldString)) {
        throw new Error(`tools.editFile: 未在 ${relPath} 中找到匹配片段`);
      }
      let nextContent;
      let replaced;
      if (replaceAll) {
        const parts = content.split(oldString);
        replaced = parts.length - 1;
        nextContent = parts.join(String(newString ?? ''));
      } else {
        replaced = 1;
        nextContent = content.replace(oldString, () => String(newString ?? ''));
      }
      await fs.promises.writeFile(abs, nextContent, 'utf8');
      return { replaced };
    },

    async glob(pattern = '**/*') {
      const files = [];
      walkFiles(workspaceRoot, '', files);
      const re = globToRegExp(pattern);
      return files.filter((f) => re.test(f));
    },

    async grep(pattern, opts = {}) {
      if (typeof pattern !== 'string' || !pattern) {
        throw new Error('tools.grep: pattern 不能为空');
      }
      const re = new RegExp(pattern, opts.flags || 'i');
      const maxMatches = Math.max(1, Math.min(500, Number(opts.maxMatches || 100)));
      const scanBase = opts.dir ? resolveSafePath(workspaceRoot, opts.dir, false).abs : workspaceRoot;
      const baseRel = opts.dir ? normalizeWorkspaceRelPath(opts.dir, false) : '';
      const files = [];
      walkFiles(scanBase, baseRel === '.' ? '' : baseRel, files);
      const matches = [];
      for (const rel of files) {
        if (matches.length >= maxMatches) break;
        const abs = path.resolve(workspaceRoot, rel);
        let stat;
        try {
          stat = fs.statSync(abs);
          if (stat.size > 2 * 1024 * 1024) continue;
        } catch {
          continue;
        }
        let text;
        try {
          text = fs.readFileSync(abs, 'utf8');
        } catch {
          continue;
        }
        if (text.includes('\0')) continue;
        const lines = text.split(/\r?\n/);
        for (let i = 0; i < lines.length; i++) {
          if (re.test(lines[i])) {
            matches.push({ file: rel, line: i + 1, text: lines[i].slice(0, 300) });
            if (matches.length >= maxMatches) break;
          }
        }
      }
      return matches;
    },

    async fetch(url, opts = {}) {
      if (typeof url !== 'string' || !/^https?:\/\//i.test(url.trim())) {
        throw new Error('tools.fetch: 仅支持 http:// 或 https:// URL');
      }
      const timeoutMs = Math.max(2, Math.min(180, Number(opts.timeoutSec || 30))) * 1000;
      const resp = await fetch(url.trim(), {
        headers: {
          'User-Agent': 'Mozilla/5.0 (compatible; EpsilonPTC/1.0)',
          ...(opts.headers || {}),
        },
        signal: AbortSignal.timeout(timeoutMs),
      });
      const contentType = resp.headers.get('content-type') || '';
      const buf = Buffer.from(await resp.arrayBuffer());
      if (opts.saveTo) {
        const { rel, abs } = resolveSafePath(workspaceRoot, opts.saveTo, true);
        await fs.promises.mkdir(path.dirname(abs), { recursive: true });
        await fs.promises.writeFile(abs, buf);
        return { status: resp.status, ok: resp.ok, contentType, bytes: buf.length, savedTo: rel };
      }
      return {
        status: resp.status,
        ok: resp.ok,
        contentType,
        bytes: buf.length,
        text: buf.toString('utf8'),
      };
    },

    async html2pdf(input, outputPath, opts = {}) {
      const isUrl = typeof input === 'string' && /^https?:\/\//i.test(input.trim());
      const resolvedInput = isUrl ? input.trim() : resolveSafePath(workspaceRoot, input, false).abs;
      const resolvedOutput = resolveSafePath(workspaceRoot, outputPath, true);
      const result = await runHtml2Pdf(resolvedInput, resolvedOutput.abs, opts);
      return { ok: result.ok, output: resolvedOutput.rel, bytes: result.bytes };
    },
  };
}

function loadEsbuild() {
  const require = createRequire(import.meta.url);
  const candidates = [
    'esbuild',
    '/usr/local/lib/node_modules/esbuild',
    '/usr/lib/node_modules/esbuild',
    '/home/user/.npm-global/lib/node_modules/esbuild',
  ];
  for (const id of candidates) {
    try {
      return require(id);
    } catch {
      // try next
    }
  }
  return null;
}

function formatValue(value) {
  if (value === undefined) return '';
  if (typeof value === 'string') return value;
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

async function main() {
  const codeFile = process.argv[2];
  const workspaceRoot = path.resolve(process.argv[3] || process.cwd());
  if (!codeFile || !fs.existsSync(codeFile)) {
    console.error('Usage: node runner.mjs <codeFile> [workspaceRoot]');
    process.exit(1);
  }

  const userCode = fs.readFileSync(codeFile, 'utf8');
  const wrappedTs = `export default async function __epsilonPtcMain(tools: any): Promise<any> {\n${userCode}\n}\n`;
  const wrappedJs = `export default async function __epsilonPtcMain(tools) {\n${userCode}\n}\n`;

  const esbuild = loadEsbuild();
  let jsCode;
  if (esbuild) {
    const transformed = esbuild.transformSync(wrappedTs, {
      loader: 'ts',
      target: 'node20',
      format: 'esm',
      sourcefile: 'run_code.ts',
    });
    jsCode = transformed.code;
  } else {
    jsCode = wrappedJs;
  }

  const tmpModulePath = path.join(
    os.tmpdir(),
    `epsilon-ptc-${process.pid}-${crypto.randomBytes(6).toString('hex')}.mjs`,
  );
  fs.writeFileSync(tmpModulePath, jsCode, 'utf8');

  const logs = [];
  const origLog = console.log;
  const origWarn = console.warn;
  const origError = console.error;
  const pushLog = (prefix, args) => {
    const line = args.map((a) => (typeof a === 'string' ? a : formatValue(a))).join(' ');
    logs.push(prefix ? `${prefix} ${line}` : line);
  };
  console.log = (...args) => pushLog('', args);
  console.warn = (...args) => pushLog('[warn]', args);
  console.error = (...args) => pushLog('[err]', args);

  try {
    process.chdir(workspaceRoot);
    const mod = await import(pathToFileURL(tmpModulePath).href);
    const tools = createTools(workspaceRoot);
    const returnVal = await mod.default(tools);

    console.log = origLog;
    console.warn = origWarn;
    console.error = origError;

    const parts = [];
    if (logs.length > 0) {
      parts.push(logs.join('\n'));
    }
    const formattedReturn = formatValue(returnVal);
    if (formattedReturn) {
      parts.push(logs.length > 0 ? `[return]\n${formattedReturn}` : formattedReturn);
    }
    let finalOut = parts.join('\n\n') || '(ok, no output)';
    if (finalOut.length > MAX_RETURN_CHARS) {
      finalOut = `${finalOut.slice(0, MAX_RETURN_CHARS)}\n...[truncated ${finalOut.length - MAX_RETURN_CHARS} chars]`;
    }
    process.stdout.write(finalOut);
  } catch (err) {
    console.log = origLog;
    console.warn = origWarn;
    console.error = origError;

    if (logs.length > 0) {
      process.stderr.write(`${logs.join('\n')}\n---\n`);
    }
    const hint = !esbuild && err instanceof SyntaxError
      ? '\n[Hint] 当前容器未安装 esbuild，请使用标准 JavaScript 异步语法（移除 TypeScript 类型注解）重试。'
      : '';
    process.stderr.write(`${err && err.stack ? err.stack : String(err)}${hint}\n`);
    process.exit(1);
  } finally {
    try {
      fs.rmSync(tmpModulePath, { force: true });
    } catch {
      // ignore
    }
  }
}

main();
