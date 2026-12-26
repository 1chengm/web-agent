import type {
  ArtifactBlock,
  ChainStep,
  MessageBlock,
  RenderGroup,
  RenderSegment,
  StatusBlock,
  SubAgentDelegationStep,
  ToolCallBlock,
  ToolResultBlock,
} from '@/types/message';
import type { EventSourceOrigin } from '@/types/sse';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function ensureTrailingSlash(url: string): string {
  if (!url) return url;
  const hashIdx = url.indexOf('#');
  const withoutHash = hashIdx >= 0 ? url.slice(0, hashIdx) : url;
  const hash = hashIdx >= 0 ? url.slice(hashIdx) : '';
  const queryIdx = withoutHash.indexOf('?');
  const pathPart = queryIdx >= 0 ? withoutHash.slice(0, queryIdx) : withoutHash;
  const queryPart = queryIdx >= 0 ? withoutHash.slice(queryIdx) : '';
  const normalizedPath = pathPart.endsWith('/') ? pathPart : `${pathPart}/`;
  return `${normalizedPath}${queryPart}${hash}`;
}

export function parseSiteIdFromUrl(url?: string | null): number | null {
  if (!url) return null;
  const match = url.match(/\/(?:sites-preview|sites)\/\d+\/(\d+)(?:\/|$)/);
  return match ? Number(match[1]) : null;
}

export function parseVersionFromUrl(url?: string | null): number | null {
  if (!url) return null;
  const match = url.match(/\/sites-preview\/\d+\/\d+\/v(\d+)(?:\/|$)/);
  return match ? Number(match[1]) : null;
}

export function parseUserIdFromUrl(url?: string | null): number | null {
  if (!url) return null;
  const match = url.match(/\/(?:sites-preview|sites)\/(\d+)\/\d+(?:\/|$)/);
  return match ? Number(match[1]) : null;
}

export function buildPreviewUrl(
  userId: number | null | undefined,
  siteId: number | null | undefined,
  version: number | null | undefined,
): string | null {
  if (userId == null || siteId == null || version == null) return null;
  return `/sites-preview/${userId}/${siteId}/v${version}/`;
}

export function buildPublishUrl(
  userId: number | null | undefined,
  siteId: number | null | undefined,
): string | null {
  if (userId == null || siteId == null) return null;
  return `/sites/${userId}/${siteId}/`;
}

function normalizeSource(source: unknown): EventSourceOrigin {
  return typeof source === 'string' && source.trim().length > 0 ? source : 'main';
}

function normalizeArtifactBlock(obj: Record<string, unknown>): ArtifactBlock {
  const meta = isRecord(obj.meta) ? obj.meta : undefined;
  const previewUrl =
    typeof obj.previewUrl === 'string' && obj.previewUrl.length > 0
      ? ensureTrailingSlash(obj.previewUrl)
      : null;

  const siteId =
    obj.siteId != null
      ? Number(obj.siteId)
      : meta?.siteId != null
        ? Number(meta.siteId)
        : parseSiteIdFromUrl(previewUrl);

  const version =
    obj.version != null
      ? Number(obj.version)
      : meta?.version != null
        ? Number(meta.version)
        : parseVersionFromUrl(previewUrl);

  return {
    type: 'artifact',
    artifactId: Number(obj.artifactId ?? obj.id ?? 0),
    kind: typeof obj.kind === 'string' ? obj.kind : 'web_app',
    status:
      typeof obj.status === 'string'
        ? (obj.status.toLowerCase() as ArtifactBlock['status'])
        : 'ready',
    title: typeof obj.title === 'string' ? obj.title : null,
    siteId,
    version,
    previewUrl,
    downloadUrl: typeof obj.downloadUrl === 'string' ? obj.downloadUrl : null,
    meta,
  };
}

export function normalizeMessageBlocks(
  rawBlocks: unknown,
  textPreview?: string | null,
): MessageBlock[] {
  if (!Array.isArray(rawBlocks) || rawBlocks.length === 0) {
    return textPreview && textPreview.length > 0
      ? [{ type: 'text', source: 'main', text: textPreview }]
      : [];
  }

  const result: MessageBlock[] = [];

  for (const item of rawBlocks) {
    if (!isRecord(item)) continue;
    const rawType = typeof item.type === 'string' ? item.type : '';
    const source = normalizeSource(item.source);

    if (rawType === 'text' || rawType === 'text_delta') {
      const text = typeof item.text === 'string' ? item.text : '';
      const last = result[result.length - 1];
      if (last && last.type === 'text' && normalizeSource(last.source) === source) {
        last.text += text;
      } else {
        result.push({ type: 'text', source, text });
      }
      continue;
    }

    if (rawType === 'thinking' || rawType === 'thinking_delta') {
      const text = typeof item.text === 'string' ? item.text : '';
      const last = result[result.length - 1];
      if (last && last.type === 'thinking' && normalizeSource(last.source) === source) {
        last.text += text;
      } else {
        result.push({ type: 'thinking', source, text });
      }
      continue;
    }

    if (rawType === 'status') {
      const text = typeof item.text === 'string' ? item.text : '';
      result.push({ type: 'status', source, text });
      continue;
    }

    if (rawType === 'tool_call' || rawType === 'tool_start') {
      result.push({
        type: 'tool_call',
        source,
        callId: typeof item.callId === 'string' ? item.callId : `call-${result.length}`,
        name: typeof item.name === 'string' ? item.name : 'tool',
        args: isRecord(item.args) ? item.args : undefined,
        status:
          typeof item.status === 'string'
            ? item.status
            : rawType === 'tool_start'
              ? 'running'
              : 'success',
        summary: typeof item.summary === 'string' ? item.summary : undefined,
        tail: typeof item.tail === 'string' ? item.tail : undefined,
        exitCode: item.exitCode != null ? Number(item.exitCode) : undefined,
        costMs: item.costMs != null ? Number(item.costMs) : undefined,
      });
      continue;
    }

    if (rawType === 'tool_result') {
      const callId = typeof item.callId === 'string' ? item.callId : '';
      const toolResult: ToolResultBlock = {
        type: 'tool_result',
        source,
        callId,
        status: typeof item.status === 'string' ? item.status : 'success',
        summary: typeof item.summary === 'string' ? item.summary : undefined,
        tail: typeof item.tail === 'string' ? item.tail : undefined,
        exitCode: item.exitCode != null ? Number(item.exitCode) : undefined,
        costMs: item.costMs != null ? Number(item.costMs) : undefined,
      };

      let target: ToolCallBlock | undefined;
      if (callId) {
        for (let i = result.length - 1; i >= 0; i -= 1) {
          const prev = result[i];
          if (prev.type === 'tool_call' && prev.callId === callId) {
            target = prev;
            break;
          }
        }
      }

      if (!target) {
        for (let i = result.length - 1; i >= 0; i -= 1) {
          const prev = result[i];
          if (
            prev.type === 'tool_call' &&
            prev.status === 'running' &&
            normalizeSource(prev.source) === source
          ) {
            target = prev;
            break;
          }
        }
      }

      if (target) {
        target.status = toolResult.status;
        if (toolResult.summary !== undefined) target.summary = toolResult.summary;
        if (toolResult.tail !== undefined) target.tail = toolResult.tail;
        if (toolResult.exitCode !== undefined) target.exitCode = toolResult.exitCode;
        if (toolResult.costMs !== undefined) target.costMs = toolResult.costMs;
      } else {
        result.push({
          type: 'tool_call',
          source,
          callId: callId || `result-${result.length}`,
          name: 'tool_result',
          status: toolResult.status,
          summary: toolResult.summary,
          tail: toolResult.tail,
          exitCode: toolResult.exitCode,
          costMs: toolResult.costMs,
        });
      }
      continue;
    }

    if (rawType === 'artifact' || rawType === 'artifact_update') {
      result.push(normalizeArtifactBlock(item));
      continue;
    }

    if (rawType === 'selection' && Array.isArray(item.items)) {
      const validItems = item.items
        .filter(
          (entry): entry is Record<string, unknown> =>
            isRecord(entry) && (entry.kind === 'web_element' || entry.kind === 'ppt_block'),
        )
        .map((entry) => ({
          ...entry,
          textSnippet: typeof entry.textSnippet === 'string' ? entry.textSnippet : '',
          htmlSnippet: typeof entry.htmlSnippet === 'string' ? entry.htmlSnippet : '',
          selector: typeof entry.selector === 'string' ? entry.selector : '',
          tagName: typeof entry.tagName === 'string' ? entry.tagName : 'element',
        }));
      if (validItems.length > 0) {
        result.push({
          type: 'selection',
          items: validItems as unknown as import('@/types/selection').VisualSelectionTarget[],
        });
      }
      continue;
    }

    if (rawType === 'attachment' && Array.isArray(item.items)) {
      const validAttachments = item.items
        .filter((entry): entry is Record<string, unknown> => isRecord(entry))
        .map((entry) => ({
          artifactId: Number(entry.artifactId ?? entry.id ?? 0),
          filename: typeof entry.filename === 'string' && entry.filename.trim()
            ? entry.filename.trim()
            : '参考文档',
          contentType: typeof entry.contentType === 'string' ? entry.contentType : '',
          sizeBytes: typeof entry.sizeBytes === 'number' ? entry.sizeBytes : 0,
        }))
        .filter((att) => att.artifactId > 0 || att.filename.length > 0);
      if (validAttachments.length > 0) {
        result.push({
          type: 'attachment',
          items: validAttachments,
        });
      }
      continue;
    }

    if (rawType === 'sender') {
      const label = typeof item.label === 'string' ? item.label.trim() : '';
      if (label.length > 0) {
        result.push({
          type: 'sender',
          label,
          channel: typeof item.channel === 'string' && item.channel.trim() ? item.channel.trim() : undefined,
        });
      }
    }
  }

  return result;
}

export function groupBlocksForRender(blocks: MessageBlock[]): RenderGroup[] {
  const groups: RenderGroup[] = [];

  for (let i = 0; i < blocks.length; i += 1) {
    const block = blocks[i];

    if (block.type === 'thinking') {
      const source = normalizeSource(block.source);
      const last = groups[groups.length - 1];
      if (last && last.kind === 'thinking' && last.source === source) {
        last.text += block.text;
      } else {
        groups.push({
          kind: 'thinking',
          key: `thinking-${i}`,
          source,
          text: block.text,
        });
      }
      continue;
    }

    if (block.type === 'text') {
      const source = normalizeSource(block.source);
      const last = groups[groups.length - 1];
      if (last && last.kind === 'text' && last.source === source) {
        last.text += block.text;
      } else {
        groups.push({
          kind: 'text',
          key: `text-${i}`,
          source,
          text: block.text,
        });
      }
      continue;
    }

    if (block.type === 'artifact') {
      groups.push({
        kind: 'artifact',
        key: `artifact-${block.artifactId}-${block.version ?? i}`,
        block,
      });
      continue;
    }

    if (block.type === 'status' || block.type === 'tool_call') {
      const source = normalizeSource(block.source);
      const last = groups[groups.length - 1];
      if (last && last.kind === 'activity_group' && last.source === source) {
        last.items.push(block as StatusBlock | ToolCallBlock);
      } else {
        groups.push({
          kind: 'activity_group',
          key: `activity-${source}-${i}`,
          source,
          items: [block as StatusBlock | ToolCallBlock],
        });
      }
    }
  }

  return groups;
}

export type ToolIconKind =
  | 'subagent'
  | 'files'
  | 'edit'
  | 'read'
  | 'terminal'
  | 'search'
  | 'memory'
  | 'wrench';

export interface ToolDisplayInfo {
  label: string;
  target?: string;
  files: string[];
  icon: ToolIconKind;
  isSubAgentActivator: boolean;
  subAgentSource?: EventSourceOrigin;
  subAgentDisplayName?: string;
  instruction?: string;
  readableContent?: string;
}

/**
 * Determine whether a main-agent tool call activates a specialized sub-agent.
 */
export function resolveSubAgentFromTool(
  name: string,
): { source: EventSourceOrigin; displayName: string } | null {
  const normalized = name.trim().toLowerCase();
  if (
    normalized === 'build_and_preview_site' ||
    normalized.startsWith('build_and_preview') ||
    normalized.includes('web_builder')
  ) {
    return { source: 'web-builder', displayName: 'Web 构建 Sub-Agent' };
  }
  if (normalized.startsWith('activate_') || normalized.startsWith('delegate_')) {
    const suffix = normalized.replace(/^(activate|delegate)_/, '').replace(/_/g, '-');
    return { source: suffix || 'sub-agent', displayName: `${suffix || '专用'} Sub-Agent` };
  }
  return null;
}

export function getSubAgentDisplayName(source: EventSourceOrigin): string {
  if (source === 'web-builder') return 'Web 构建 Sub-Agent';
  if (source === 'ppt-maker') return 'PPT 制作引擎';
  if (source === 'main') return '主 Agent';
  return `${source} Sub-Agent`;
}

function readStringArg(args: Record<string, unknown> | undefined, keys: string[]): string {
  if (!args) return '';
  for (const key of keys) {
    const val = args[key];
    if (typeof val === 'string' && val.trim().length > 0) {
      return val.trim();
    }
  }
  return '';
}

function truncateText(text: string, maxLen: number): string {
  const singleLine = text.replace(/\s+/g, ' ').trim();
  if (singleLine.length <= maxLen) return singleLine;
  return `${singleLine.slice(0, maxLen - 1)}…`;
}

function stripQuotes(text: string): string {
  const trimmed = text.trim();
  if (
    trimmed.length >= 2 &&
    ((trimmed.startsWith('"') && trimmed.endsWith('"')) ||
      (trimmed.startsWith("'") && trimmed.endsWith("'")))
  ) {
    return trimmed.slice(1, -1).trim();
  }
  return trimmed;
}

/**
 * Return clean, deduplicated summary and tail for a tool call so identical strings
 * are never rendered twice.
 */
export function normalizeToolOutput(block: ToolCallBlock): {
  summary: string | null;
  tail: string | null;
} {
  const rawSummary = block.summary ? stripQuotes(block.summary) : '';
  const rawTail = block.tail ? stripQuotes(block.tail) : '';

  if (!rawSummary && !rawTail) {
    return { summary: null, tail: null };
  }
  if (rawSummary && rawTail && rawSummary === rawTail) {
    return { summary: rawSummary, tail: null };
  }
  return {
    summary: rawSummary || null,
    tail: rawTail || null,
  };
}

/**
 * Produce human-friendly Chinese labels, file chips, and icon hints for tool calls.
 */
export function describeToolCall(block: ToolCallBlock): ToolDisplayInfo {
  const name = block.name || 'tool';
  const lower = name.toLowerCase();
  const args = block.args;

  const subAgent = resolveSubAgentFromTool(name);
  if (subAgent) {
    const title = readStringArg(args, ['title', 'siteTitle', 'name']);
    const instruction = readStringArg(args, ['instruction', 'prompt', 'task', 'requirement']);
    return {
      label: `调用 ${subAgent.displayName}`,
      target: title || (instruction ? truncateText(instruction, 46) : undefined),
      files: [],
      icon: 'subagent',
      isSubAgentActivator: true,
      subAgentSource: subAgent.source,
      subAgentDisplayName: subAgent.displayName,
      instruction: instruction || undefined,
    };
  }

  if (lower === 'write_files' || lower === 'batch_write_files') {
    const rawFiles = Array.isArray(args?.files) ? args.files : [];
    const files: string[] = [];
    for (const entry of rawFiles) {
      if (isRecord(entry) && typeof entry.path === 'string' && entry.path.trim()) {
        files.push(entry.path.trim());
      }
    }
    const runBuild = args?.run_build === true || args?.runBuild === true;
    const count = files.length;
    const label =
      count > 0
        ? `批量写入 ${count} 个文件${runBuild ? '并执行构建' : ''}`
        : `批量写入文件${runBuild ? '并执行构建' : ''}`;
    return {
      label,
      files,
      icon: 'files',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'write_file' || lower === 'create_file') {
    const filePath = readStringArg(args, ['path', 'file_path', 'filePath']);
    const runBuild = args?.run_build === true || args?.runBuild === true;
    return {
      label: runBuild ? '写入文件并构建' : '写入文件',
      target: filePath || undefined,
      files: filePath ? [filePath] : [],
      icon: 'files',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'edit_file' || lower === 'insert_text_file' || lower === 'patch_file') {
    const filePath = readStringArg(args, ['path', 'file_path', 'filePath']);
    return {
      label: '编辑文件',
      target: filePath || undefined,
      files: filePath ? [filePath] : [],
      icon: 'edit',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'read_file' || lower === 'view_text_file') {
    const filePath = readStringArg(args, ['path', 'file_path', 'filePath']);
    return {
      label: '读取文件',
      target: filePath || undefined,
      files: filePath ? [filePath] : [],
      icon: 'read',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'list_files' || lower === 'list_directory' || lower === 'glob_files') {
    const dir = readStringArg(args, ['path', 'dir', 'directory', 'pattern']);
    return {
      label: '查看工作区目录',
      target: dir || undefined,
      files: [],
      icon: 'search',
      isSubAgentActivator: false,
    };
  }

  if (lower.includes('grep') || lower.includes('search_file') || lower.includes('find_')) {
    const query = readStringArg(args, ['pattern', 'query', 'keyword', 'text']);
    return {
      label: '检索工作区代码',
      target: query ? truncateText(query, 40) : undefined,
      files: [],
      icon: 'search',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'run_code') {
    const code = readStringArg(args, ['code']);
    const firstLine = code
      ? code
          .split(/\r?\n/)
          .map((l) => l.trim())
          .find((l) => l.length > 0 && !l.startsWith('//'))
      : '';
    return {
      label: '运行编排脚本',
      target: firstLine ? truncateText(firstLine, 56) : undefined,
      files: [],
      icon: 'terminal',
      isSubAgentActivator: false,
    };
  }

  if (
    lower === 'execute' ||
    lower === 'execute_shell_command' ||
    lower === 'run_shell' ||
    lower === 'bash'
  ) {
    const cmd = readStringArg(args, ['command', 'cmd', 'script']);
    return {
      label: '执行终端命令',
      target: cmd ? truncateText(cmd, 56) : undefined,
      files: [],
      icon: 'terminal',
      isSubAgentActivator: false,
    };
  }

  if (lower.includes('memory')) {
    const rawContent = readStringArg(args, ['content', 'summary', 'query', 'keyword']);
    const cleaned = rawContent.replace(/^-\s*/, '');
    const isWrite = lower.includes('save') || lower.includes('record') || lower.includes('write');
    return {
      label: isWrite ? '更新长期记忆' : '检索长期记忆',
      target: cleaned ? truncateText(cleaned, 38) : undefined,
      files: [],
      icon: 'memory',
      isSubAgentActivator: false,
      readableContent: cleaned || undefined,
    };
  }

  if (lower === 'web_fetch') {
    const url = readStringArg(args, ['url', 'href', 'link']);
    return {
      label: '抓取网页内容',
      target: url ? truncateText(url, 56) : undefined,
      files: [],
      icon: 'search',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'web_search') {
    const q = readStringArg(args, ['query', 'q', 'keyword']);
    return {
      label: '联网搜索',
      target: q ? truncateText(q, 48) : undefined,
      files: [],
      icon: 'search',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'generate_ppt_outline') {
    const topic = readStringArg(args, ['topic', 'title', 'prompt']);
    return {
      label: '规划 PPT 结构大纲',
      target: topic ? truncateText(topic, 40) : undefined,
      files: [],
      icon: 'files',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'generate_ppt_deck') {
    return {
      label: '并发生成全部幻灯片并导出',
      target: undefined,
      files: [],
      icon: 'files',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'edit_ppt_slide') {
    const page = args?.pageIndex != null ? `第 ${args.pageIndex} 页` : undefined;
    return {
      label: '改写指定幻灯片页面',
      target: page,
      files: [],
      icon: 'edit',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'switch_ppt_theme') {
    const theme = readStringArg(args, ['themeId', 'theme']);
    return {
      label: '切换 PPT 视觉主题',
      target: theme || undefined,
      files: [],
      icon: 'edit',
      isSubAgentActivator: false,
    };
  }

  if (lower === 'render_interactive_widget') {
    const title = readStringArg(args, ['title']);
    return {
      label: '生成交互式组件',
      target: title ? truncateText(title, 44) : undefined,
      files: [],
      icon: 'wrench',
      isSubAgentActivator: false,
    };
  }

  return {
    label: `调用工具 ${name}`,
    target: undefined,
    files: [],
    icon: 'wrench',
    isSubAgentActivator: false,
  };
}

function appendToChildList(
  list: ChainStep[],
  block: MessageBlock,
  source: EventSourceOrigin,
  index: number,
): void {
  if (block.type === 'thinking') {
    const trimmed = block.text;
    if (!trimmed) return;
    const last = list[list.length - 1];
    if (last && last.kind === 'thinking' && last.source === source) {
      last.text += trimmed;
    } else {
      list.push({
        kind: 'thinking',
        key: `thinking-${source}-${index}`,
        source,
        text: trimmed,
      });
    }
    return;
  }

  if (block.type === 'status') {
    const text = block.text.trim();
    if (!text) return;
    const last = list[list.length - 1];
    if (last && last.kind === 'status' && last.source === source && last.text === text) {
      return;
    }
    list.push({
      kind: 'status',
      key: `status-${source}-${index}`,
      source,
      text,
    });
    return;
  }

  if (block.type === 'tool_call') {
    list.push({
      kind: 'tool_call',
      key: `tool-${block.callId || index}-${index}`,
      block,
    });
  }
}

function computeChainMetrics(steps: ChainStep[]): {
  totalCostMs: number;
  toolCount: number;
  subAgentCount: number;
  hasRunning: boolean;
  hasError: boolean;
} {
  let totalCostMs = 0;
  let toolCount = 0;
  let subAgentCount = 0;
  let hasRunning = false;
  let hasError = false;

  for (const step of steps) {
    if (step.kind === 'tool_call') {
      toolCount += 1;
      if (step.block.costMs != null) totalCostMs += step.block.costMs;
      if (step.block.status === 'running') hasRunning = true;
      if (step.block.status === 'error' || step.block.status === 'timeout') hasError = true;
    } else if (step.kind === 'sub_agent') {
      subAgentCount += 1;
      if (step.activator) {
        toolCount += 1;
        if (step.activator.costMs != null) {
          totalCostMs += step.activator.costMs;
        }
        if (step.activator.status === 'running') hasRunning = true;
        if (step.activator.status === 'error' || step.activator.status === 'timeout') {
          hasError = true;
        }
      }
      const childMetrics = computeChainMetrics(step.children);
      toolCount += childMetrics.toolCount;
      if (!step.activator?.costMs) {
        totalCostMs += childMetrics.totalCostMs;
      }
      if (childMetrics.hasRunning) hasRunning = true;
      if (childMetrics.hasError) hasError = true;
    }
  }

  return { totalCostMs, toolCount, subAgentCount, hasRunning, hasError };
}

/**
 * Group message blocks into DeepSeek-style unified execution chains, nesting
 * sub-agent (`web-builder`, etc.) steps inside the main agent's activation tool call.
 *
 * Artifacts emitted mid-turn are hoisted cleanly after the turn's text/chain so
 * post-build tools (such as `memory_record`) stay inside the same unified chain
 * rather than splitting the timeline into fragmented sections.
 */
export function buildRenderSegments(blocks: MessageBlock[]): RenderSegment[] {
  const segments: RenderSegment[] = [];
  const trailingArtifacts: Array<{ key: string; block: ArtifactBlock }> = [];
  let currentChainSteps: ChainStep[] | null = null;
  let currentChainStartIdx = 0;
  let activeSubAgent: SubAgentDelegationStep | null = null;

  const flushChain = () => {
    if (!currentChainSteps || currentChainSteps.length === 0) {
      currentChainSteps = null;
      activeSubAgent = null;
      return;
    }
    const metrics = computeChainMetrics(currentChainSteps);
    segments.push({
      kind: 'execution_chain',
      key: `chain-${currentChainStartIdx}`,
      steps: currentChainSteps,
      ...metrics,
    });
    currentChainSteps = null;
    activeSubAgent = null;
  };

  const ensureChain = (idx: number): ChainStep[] => {
    if (!currentChainSteps) {
      currentChainSteps = [];
      currentChainStartIdx = idx;
    }
    return currentChainSteps;
  };

  for (let i = 0; i < blocks.length; i += 1) {
    const block = blocks[i];
    const source = normalizeSource('source' in block ? block.source : 'main');

    if (block.type === 'artifact') {
      if (block.kind === 'inline_widget') {
        flushChain();
        const existingSegIdx = segments.findIndex(
          (s) => s.kind === 'inline_widget' && s.block.artifactId === block.artifactId,
        );
        const widgetSeg: RenderSegment = {
          kind: 'inline_widget',
          key: `widget-${block.artifactId}-${i}`,
          block,
        };
        if (existingSegIdx >= 0) {
          segments[existingSegIdx] = widgetSeg;
        } else {
          segments.push(widgetSeg);
        }
        continue;
      }

      // Collect artifacts and render cleanly after the chain & final summary text
      const existingIdx = trailingArtifacts.findIndex(
        (a) => a.block.artifactId === block.artifactId && a.block.version === block.version,
      );
      const entry = {
        key: `artifact-${block.artifactId}-${block.version ?? i}`,
        block,
      };
      if (existingIdx >= 0) {
        trailingArtifacts[existingIdx] = entry;
      } else {
        trailingArtifacts.push(entry);
      }
      continue;
    }

    if (block.type === 'text') {
      if (!block.text) continue;
      flushChain();
      const last = segments[segments.length - 1];
      if (last && last.kind === 'text' && last.source === source) {
        last.text += block.text;
      } else {
        segments.push({
          kind: 'text',
          key: `text-${i}`,
          source,
          text: block.text,
        });
      }
      continue;
    }

    if (block.type === 'thinking' || block.type === 'status' || block.type === 'tool_call') {
      const steps = ensureChain(i);

      // Main-agent tool call that activates a sub-agent (e.g. build_and_preview_site)
      if (source === 'main' && block.type === 'tool_call') {
        const subAgentMeta = resolveSubAgentFromTool(block.name);
        if (subAgentMeta) {
          const delegation: SubAgentDelegationStep = {
            kind: 'sub_agent',
            key: `sub-agent-${subAgentMeta.source}-${block.callId || i}`,
            source: subAgentMeta.source,
            activator: block,
            children: [],
          };
          steps.push(delegation);
          activeSubAgent = delegation;
          continue;
        }
      }

      // Non-main sub-agent events nest inside matching active sub-agent delegation
      if (source !== 'main') {
        if (!activeSubAgent || activeSubAgent.source !== source) {
          const existing = steps[steps.length - 1];
          if (existing && existing.kind === 'sub_agent' && existing.source === source) {
            activeSubAgent = existing;
          } else {
            const implicitDelegation: SubAgentDelegationStep = {
              kind: 'sub_agent',
              key: `sub-agent-${source}-${i}`,
              source,
              children: [],
            };
            steps.push(implicitDelegation);
            activeSubAgent = implicitDelegation;
          }
        }
        appendToChildList(activeSubAgent.children, block, source, i);
        continue;
      }

      // Main-agent thinking / status / normal tool call
      if (activeSubAgent && activeSubAgent.activator?.status !== 'running') {
        activeSubAgent = null;
      }
      appendToChildList(steps, block, source, i);
    }
  }

  flushChain();

  for (const art of trailingArtifacts) {
    segments.push({
      kind: 'artifact',
      key: art.key,
      block: art.block,
    });
  }

  return segments;
}
