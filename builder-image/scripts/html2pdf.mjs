#!/usr/bin/env node
/**
 * Epsilon 零依赖 HTML/URL -> 标准 PDF 导出器（基于 Node 20 内置模块 + Chrome CDP Page.printToPDF）。
 *
 * 特性：
 * - 零第三方 npm 依赖（内置极简 RFC 6455 localhost WebSocket 客户端，支持大体积 PDF 分片帧）；
 * - 优先复用 AgentRun 常驻 Chrome（127.0.0.1:9222），否则自动拉起本地无头 Chromium（带 --no-sandbox --disable-dev-shm-usage）；
 * - 独立创建与销毁临时 Target 页签，不干扰宿主机/常驻浏览器的其他标签；
 * - 打印前自动等待 document.fonts.ready 并将懒加载 img 设为 eager 等待加载完成；
 * - 默认开启 preferCSSPageSize=true 与 printBackground=true，原生尊重 @page { size: A4 } 与横竖混排规则。
 */
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';

const PAPER_SIZES_INCHES = {
  A4: { width: 8.27, height: 11.69 },
  LETTER: { width: 8.5, height: 11.0 },
};

const CHROMIUM_CANDIDATES = [
  process.env.AGENT_BROWSER_EXECUTABLE_PATH,
  process.env.CHROMIUM_PATH,
  '/usr/local/bin/chromium',
  '/usr/bin/chromium',
  '/usr/bin/chromium-browser',
  '/usr/local/chrome/chrome',
  '/usr/bin/google-chrome',
].filter(Boolean);

function parseLengthToInches(value, fallbackInches) {
  if (value == null || value === '') return fallbackInches;
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  const s = String(value).trim().toLowerCase();
  const match = s.match(/^([0-9]+(?:\.[0-9]+)?)\s*(mm|cm|in|px|pt)?$/);
  if (!match) return fallbackInches;
  const num = Number(match[1]);
  const unit = match[2] || 'mm';
  switch (unit) {
    case 'mm':
      return num / 25.4;
    case 'cm':
      return num / 2.54;
    case 'in':
      return num;
    case 'px':
      return num / 96;
    case 'pt':
      return num / 72;
    default:
      return fallbackInches;
  }
}

function httpGetJson(url, timeoutMs = 2000) {
  return new Promise((resolve, reject) => {
    const req = http.get(url, { timeout: timeoutMs }, (res) => {
      if (res.statusCode && res.statusCode >= 400) {
        res.resume();
        reject(new Error(`HTTP ${res.statusCode} for ${url}`));
        return;
      }
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        try {
          resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
        } catch (err) {
          reject(err);
        }
      });
    });
    req.on('timeout', () => {
      req.destroy(new Error(`Timeout fetching ${url}`));
    });
    req.on('error', reject);
  });
}

function findFreePort() {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      const port = typeof addr === 'object' && addr ? addr.port : 0;
      server.close(() => resolve(port));
    });
  });
}

function findChromiumBinary() {
  for (const candidate of CHROMIUM_CANDIDATES) {
    try {
      fs.accessSync(candidate, fs.constants.X_OK);
      return candidate;
    } catch {
      // continue
    }
  }
  return 'chromium';
}

function encodeWsFrame(opcode, payloadBuf) {
  const len = payloadBuf.length;
  let headerLen = 2 + 4;
  if (len >= 126 && len <= 65535) headerLen += 2;
  else if (len > 65535) headerLen += 8;

  const frame = Buffer.allocUnsafe(headerLen + len);
  frame[0] = 0x80 | (opcode & 0x0f);
  let offset = 2;
  if (len < 126) {
    frame[1] = 0x80 | len;
  } else if (len <= 65535) {
    frame[1] = 0x80 | 126;
    frame.writeUInt16BE(len, 2);
    offset = 4;
  } else {
    frame[1] = 0x80 | 127;
    frame.writeBigUInt64BE(BigInt(len), 2);
    offset = 10;
  }
  const mask = crypto.randomBytes(4);
  mask.copy(frame, offset);
  offset += 4;
  for (let i = 0; i < len; i++) {
    frame[offset + i] = payloadBuf[i] ^ mask[i & 3];
  }
  return frame;
}

/**
 * 极简 RFC 6455 客户端，仅用于连接本机 Chrome CDP WebSocket。
 */
export class CdpClient {
  constructor(socket, initialBuffer) {
    this.socket = socket;
    this.buffer = initialBuffer && initialBuffer.length > 0 ? initialBuffer : Buffer.alloc(0);
    this.fragOpcode = 0;
    this.fragChunks = [];
    this.nextId = 1;
    this.pending = new Map();
    this.eventListeners = new Map();
    this.closed = false;

    socket.on('data', (chunk) => this._onData(chunk));
    socket.on('close', () => this._rejectAll(new Error('CDP WebSocket closed')));
    socket.on('error', (err) => this._rejectAll(err));
    if (this.buffer.length > 0) {
      this._parseFrames();
    }
  }

  static connect(wsUrl, timeoutMs = 15000) {
    return new Promise((resolve, reject) => {
      const parsed = new URL(wsUrl);
      const host = parsed.hostname || '127.0.0.1';
      const port = Number(parsed.port || 80);
      const pathAndQuery = `${parsed.pathname}${parsed.search}`;
      const key = crypto.randomBytes(16).toString('base64');

      const socket = net.connect({ host, port });
      let headerBuf = Buffer.alloc(0);
      let settled = false;

      const timer = setTimeout(() => {
        if (!settled) {
          settled = true;
          socket.destroy();
          reject(new Error(`CDP WebSocket handshake timeout: ${wsUrl}`));
        }
      }, timeoutMs);

      const onError = (err) => {
        if (!settled) {
          settled = true;
          clearTimeout(timer);
          reject(err);
        }
      };

      const onData = (chunk) => {
        headerBuf = Buffer.concat([headerBuf, chunk]);
        const idx = headerBuf.indexOf('\r\n\r\n');
        if (idx === -1) return;
        const head = headerBuf.subarray(0, idx).toString('latin1');
        const rest = headerBuf.subarray(idx + 4);
        socket.off('data', onData);
        socket.off('error', onError);
        clearTimeout(timer);
        if (!head.startsWith('HTTP/1.1 101')) {
          settled = true;
          socket.destroy();
          reject(new Error(`CDP WebSocket upgrade failed: ${head.split('\r\n')[0]}`));
          return;
        }
        settled = true;
        resolve(new CdpClient(socket, rest));
      };

      socket.on('error', onError);
      socket.on('data', onData);
      socket.on('connect', () => {
        const req =
          `GET ${pathAndQuery} HTTP/1.1\r\n` +
          `Host: ${host}:${port}\r\n` +
          `Upgrade: websocket\r\n` +
          `Connection: Upgrade\r\n` +
          `Sec-WebSocket-Key: ${key}\r\n` +
          `Sec-WebSocket-Version: 13\r\n\r\n`;
        socket.write(req);
      });
    });
  }

  _onData(chunk) {
    this.buffer = this.buffer.length === 0 ? chunk : Buffer.concat([this.buffer, chunk]);
    this._parseFrames();
  }

  _parseFrames() {
    while (this.buffer.length >= 2) {
      const b0 = this.buffer[0];
      const b1 = this.buffer[1];
      const fin = (b0 & 0x80) !== 0;
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let payloadLen = b1 & 0x7f;
      let offset = 2;

      if (payloadLen === 126) {
        if (this.buffer.length < 4) return;
        payloadLen = this.buffer.readUInt16BE(2);
        offset = 4;
      } else if (payloadLen === 127) {
        if (this.buffer.length < 10) return;
        payloadLen = Number(this.buffer.readBigUInt64BE(2));
        offset = 10;
      }

      const maskLen = masked ? 4 : 0;
      if (this.buffer.length < offset + maskLen + payloadLen) return;

      let payload = this.buffer.subarray(offset + maskLen, offset + maskLen + payloadLen);
      if (masked) {
        const maskKey = this.buffer.subarray(offset, offset + 4);
        const copy = Buffer.allocUnsafe(payloadLen);
        for (let i = 0; i < payloadLen; i++) {
          copy[i] = payload[i] ^ maskKey[i & 3];
        }
        payload = copy;
      } else {
        payload = Buffer.from(payload);
      }
      this.buffer = this.buffer.subarray(offset + maskLen + payloadLen);

      if (opcode === 0x08) {
        this.close();
        return;
      }
      if (opcode === 0x09) {
        if (!this.closed) this.socket.write(encodeWsFrame(0x0a, payload));
        continue;
      }
      if (opcode === 0x0a) continue;

      if (opcode !== 0x00) {
        this.fragOpcode = opcode;
        this.fragChunks = [payload];
      } else {
        this.fragChunks.push(payload);
      }

      if (fin && this.fragOpcode === 0x01) {
        const text = Buffer.concat(this.fragChunks).toString('utf8');
        this.fragOpcode = 0;
        this.fragChunks = [];
        this._handleMessage(text);
      }
    }
  }

  _handleMessage(text) {
    let msg;
    try {
      msg = JSON.parse(text);
    } catch {
      return;
    }
    if (msg.id != null && this.pending.has(msg.id)) {
      const { resolve, reject, timer } = this.pending.get(msg.id);
      this.pending.delete(msg.id);
      clearTimeout(timer);
      if (msg.error) {
        reject(new Error(`CDP ${msg.error.code || ''}: ${msg.error.message || JSON.stringify(msg.error)}`));
      } else {
        resolve(msg.result || {});
      }
      return;
    }
    if (msg.method && this.eventListeners.has(msg.method)) {
      const listeners = this.eventListeners.get(msg.method);
      for (const fn of [...listeners]) {
        fn(msg.params || {});
      }
    }
  }

  _rejectAll(err) {
    this.closed = true;
    for (const { reject, timer } of this.pending.values()) {
      clearTimeout(timer);
      reject(err);
    }
    this.pending.clear();
  }

  call(method, params = {}, timeoutMs = 60000) {
    if (this.closed) return Promise.reject(new Error(`CDP already closed before ${method}`));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`CDP timeout (${timeoutMs}ms) on ${method}`));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      const payload = Buffer.from(JSON.stringify({ id, method, params }), 'utf8');
      this.socket.write(encodeWsFrame(0x01, payload));
    });
  }

  waitEvent(method, timeoutMs = 30000) {
    return new Promise((resolve, reject) => {
      let listeners = this.eventListeners.get(method);
      if (!listeners) {
        listeners = new Set();
        this.eventListeners.set(method, listeners);
      }
      const onEvent = (params) => {
        clearTimeout(timer);
        listeners.delete(onEvent);
        resolve(params);
      };
      const timer = setTimeout(() => {
        listeners.delete(onEvent);
        reject(new Error(`CDP event timeout (${timeoutMs}ms): ${method}`));
      }, timeoutMs);
      listeners.add(onEvent);
    });
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    try {
      this.socket.write(encodeWsFrame(0x08, Buffer.alloc(0)));
    } catch {
      // ignore
    }
    try {
      this.socket.end();
    } catch {
      // ignore
    }
  }
}

async function resolveOrLaunchBrowser(cdpOpt, timeoutMs) {
  if (cdpOpt) {
    const endpoint = String(cdpOpt).startsWith('http')
      ? String(cdpOpt).replace(/\/$/, '')
      : `http://127.0.0.1:${cdpOpt}`;
    const info = await httpGetJson(`${endpoint}/json/version`, 3000);
    return { port: new URL(endpoint).port || 9222, browserWsUrl: info.webSocketDebuggerUrl, proc: null, tmpProfile: null };
  }

  // 优先探测常驻 Chrome（AgentRun 默认 9222）
  try {
    const info = await httpGetJson('http://127.0.0.1:9222/json/version', 1500);
    if (info && info.webSocketDebuggerUrl) {
      return { port: 9222, browserWsUrl: info.webSocketDebuggerUrl, proc: null, tmpProfile: null };
    }
  } catch {
    // 回退到自启本地无头 Chromium
  }

  const port = await findFreePort();
  const tmpProfile = fs.mkdtempSync(path.join(os.tmpdir(), 'epsilon-h2p-'));
  const bin = findChromiumBinary();
  const proc = spawn(
    bin,
    [
      '--headless=new',
      '--no-sandbox',
      '--disable-dev-shm-usage',
      '--disable-gpu',
      '--disable-extensions',
      '--hide-scrollbars',
      '--no-first-run',
      '--no-default-browser-check',
      `--remote-debugging-port=${port}`,
      `--user-data-dir=${tmpProfile}`,
      'about:blank',
    ],
    { stdio: 'ignore' },
  );

  const deadline = Date.now() + Math.min(timeoutMs, 25000);
  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`Chromium exited early with code ${proc.exitCode}`);
    }
    try {
      const info = await httpGetJson(`http://127.0.0.1:${port}/json/version`, 1000);
      if (info && info.webSocketDebuggerUrl) {
        return { port, browserWsUrl: info.webSocketDebuggerUrl, proc, tmpProfile };
      }
    } catch {
      await new Promise((r) => setTimeout(r, 250));
    }
  }
  try {
    proc.kill('SIGKILL');
  } catch {
    // ignore
  }
  throw new Error(`Timed out waiting for Chromium CDP on port ${port}`);
}

/**
 * 将本地 HTML 文件或 HTTP(S) URL 导出为标准 PDF。
 */
export async function html2pdf(input, outputPath, opts = {}) {
  if (!input || !outputPath) {
    throw new Error('html2pdf requires input (HTML path or URL) and outputPath');
  }
  const timeoutMs = Math.max(15, Number(opts.timeoutSec || 120)) * 1000;
  const isUrl = /^https?:\/\//i.test(input);
  const absInput = isUrl ? input : path.resolve(input);
  if (!isUrl && !fs.existsSync(absInput)) {
    throw new Error(`Input HTML file does not exist: ${absInput}`);
  }
  const targetUrl = isUrl ? absInput : pathToFileURL(absInput).href;
  const absOutput = path.resolve(outputPath);

  const formatKey = String(opts.format || 'A4').toUpperCase();
  const basePaper = PAPER_SIZES_INCHES[formatKey] || PAPER_SIZES_INCHES.A4;
  const landscape = Boolean(opts.landscape);
  const marginIn = parseLengthToInches(opts.margin, 15 / 25.4);
  const waitMs = Math.max(0, Number(opts.waitMs ?? 300));

  const browser = await resolveOrLaunchBrowser(opts.cdp, timeoutMs);
  let browserClient = null;
  let pageClient = null;
  let targetId = null;

  try {
    browserClient = await CdpClient.connect(browser.browserWsUrl, 15000);
    const created = await browserClient.call('Target.createTarget', { url: 'about:blank' }, 15000);
    targetId = created.targetId;
    const pageWsUrl = `ws://127.0.0.1:${browser.port}/devtools/page/${targetId}`;

    pageClient = await CdpClient.connect(pageWsUrl, 15000);
    await pageClient.call('Page.enable', {}, 15000);
    await pageClient.call('Runtime.enable', {}, 15000);

    const loadPromise = pageClient.waitEvent('Page.loadEventFired', Math.min(timeoutMs, 60000));
    await pageClient.call('Page.navigate', { url: targetUrl }, 30000);
    try {
      await loadPromise;
    } catch {
      // 部分静态页面若极速完成加载或外链资源缓慢，继续走字体与图片就绪检查
    }

    // 强制触发懒加载图片并等待字体与图片完成
    await pageClient.call(
      'Runtime.evaluate',
      {
        awaitPromise: true,
        returnByValue: true,
        expression: `(async () => {
          try { if (document.fonts && document.fonts.ready) await Promise.race([document.fonts.ready, new Promise(r => setTimeout(r, 8000))]); } catch {}
          const imgs = Array.from(document.querySelectorAll('img'));
          for (const img of imgs) {
            try { img.loading = 'eager'; img.decoding = 'sync'; } catch {}
          }
          const pending = imgs.filter(img => !img.complete).map(img => new Promise(res => {
            img.addEventListener('load', res, { once: true });
            img.addEventListener('error', res, { once: true });
          }));
          if (pending.length > 0) {
            await Promise.race([Promise.all(pending), new Promise(r => setTimeout(r, 15000))]);
          }
          if (${waitMs} > 0) await new Promise(r => setTimeout(r, ${waitMs}));
          return { images: imgs.length };
        })()`,
      },
      30000,
    );

    const pdfResult = await pageClient.call(
      'Page.printToPDF',
      {
        landscape,
        printBackground: opts.printBackground !== false,
        preferCSSPageSize: opts.preferCSSPageSize !== false,
        displayHeaderFooter: false,
        paperWidth: basePaper.width,
        paperHeight: basePaper.height,
        marginTop: marginIn,
        marginBottom: marginIn,
        marginLeft: marginIn,
        marginRight: marginIn,
      },
      timeoutMs,
    );

    if (!pdfResult || !pdfResult.data) {
      throw new Error('Chrome Page.printToPDF returned empty data');
    }
    const pdfBuffer = Buffer.from(pdfResult.data, 'base64');
    fs.mkdirSync(path.dirname(absOutput), { recursive: true });
    fs.writeFileSync(absOutput, pdfBuffer);
    return { ok: true, output: outputPath, bytes: pdfBuffer.length };
  } finally {
    if (pageClient) pageClient.close();
    if (browserClient && targetId) {
      try {
        await browserClient.call('Target.closeTarget', { targetId }, 5000);
      } catch {
        // ignore
      }
    }
    if (browserClient) browserClient.close();
    if (browser.proc) {
      try {
        browser.proc.kill('SIGTERM');
      } catch {
        // ignore
      }
      setTimeout(() => {
        try {
          if (browser.proc.exitCode === null) browser.proc.kill('SIGKILL');
        } catch {
          // ignore
        }
      }, 1000).unref();
    }
    if (browser.tmpProfile) {
      try {
        fs.rmSync(browser.tmpProfile, { recursive: true, force: true });
      } catch {
        // ignore
      }
    }
  }
}

function parseCliArgs(argv) {
  const positional = [];
  const opts = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--landscape') opts.landscape = true;
    else if (a === '--no-background') opts.printBackground = false;
    else if (a === '--no-css-page-size') opts.preferCSSPageSize = false;
    else if (a === '--format' && argv[i + 1]) opts.format = argv[++i];
    else if (a === '--margin' && argv[i + 1]) opts.margin = argv[++i];
    else if (a === '--wait-ms' && argv[i + 1]) opts.waitMs = Number(argv[++i]);
    else if (a === '--timeout' && argv[i + 1]) opts.timeoutSec = Number(argv[++i]);
    else if (a === '--cdp' && argv[i + 1]) opts.cdp = argv[++i];
    else if (a === '-h' || a === '--help') opts.help = true;
    else positional.push(a);
  }
  return { positional, opts };
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const { positional, opts } = parseCliArgs(process.argv.slice(2));
  if (opts.help || positional.length < 2) {
    console.log(
      'Usage: html2pdf <input.html|https://url> <output.pdf> [--format A4|Letter] [--landscape] [--margin 15mm] [--wait-ms 300] [--timeout 120] [--cdp 9222]',
    );
    process.exit(opts.help ? 0 : 1);
  }
  html2pdf(positional[0], positional[1], opts)
    .then((res) => {
      console.log(JSON.stringify(res));
    })
    .catch((err) => {
      console.error(err && err.stack ? err.stack : String(err));
      process.exit(1);
    });
}
