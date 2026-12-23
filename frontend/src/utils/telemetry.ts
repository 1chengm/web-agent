import type {
  DailyUsagePoint,
  SessionTelemetry,
  UsageBucket,
  UserDailyUsage,
} from '@/types/conversation';
import type {
  ContextBreakdown,
  ContextUsage,
  TurnStatsPayload,
  UsagePayload,
} from '@/types/sse';

export interface TokenBuckets {
  promptTokens: number;
  uncachedInputTokens: number;
  cacheReadTokens: number;
  cacheWriteTokens: number;
  outputTokens: number;
  reasoningTokens: number;
  billedInputTokens: number;
  totalTokens: number;
  cacheHitPercent: number | null;
}

export interface ContextSegment {
  key: 'system' | 'tools' | 'messages';
  label: string;
  color: string;
  tokens: number;
  widthPercent: number;
}

export interface ContextMetrics {
  usedTokens: number;
  contextWindow: number;
  percent: number;
  barPercent: number;
  systemTokens: number;
  toolsTokens: number;
  messageTokens: number;
  segments: ContextSegment[];
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function toSafeNonNegInt(value: unknown): number {
  const num = Number(value);
  if (!Number.isFinite(num) || num <= 0) return 0;
  return Math.round(num);
}

/**
 * 紧凑 Token 格式化（1:1 对标 DeepSeek Harness）：
 * `< 1,000` 原整数，`1K~99.9K` 1 位小数（去 `.0`），`100K~999K` 取整，`>= 1M` 1 位小数（去 `.0`）。
 */
export function formatCompactTokens(value: number): string {
  const safe = toSafeNonNegInt(value);
  if (safe >= 1_000_000) {
    return `${(safe / 1_000_000).toFixed(1).replace(/\.0$/, '')}M`;
  }
  if (safe >= 100_000) {
    return `${Math.round(safe / 1_000)}K`;
  }
  if (safe >= 1_000) {
    return `${(safe / 1_000).toFixed(1).replace(/\.0$/, '')}K`;
  }
  return String(safe);
}

/**
 * 精确千分位 Token 格式化（如 `2,530,087 tok`）。
 */
export function formatExactTokens(value: number): string {
  return `${toSafeNonNegInt(value).toLocaleString('en-US')} tok`;
}

/**
 * 中文时长格式化（1:1 对标 DSH：`xxx ms` / `15.6 秒` / `9 分 47 秒` / `1 小时 2 分`）。
 */
export function formatDurationZh(ms: number): string {
  const safe = toSafeNonNegInt(ms);
  if (safe < 1_000) {
    return `${safe} ms`;
  }
  if (safe < 60_000) {
    return `${(safe / 1_000).toFixed(1)} 秒`;
  }
  if (safe < 3_600_000) {
    let mins = Math.floor(safe / 60_000);
    let secs = Math.round((safe % 60_000) / 1_000);
    if (secs >= 60) {
      mins += 1;
      secs = 0;
    }
    if (mins >= 60) {
      return `${Math.floor(mins / 60)} 小时 ${mins % 60} 分`;
    }
    return `${mins} 分 ${secs} 秒`;
  }
  let hours = Math.floor(safe / 3_600_000);
  let mins = Math.round((safe % 3_600_000) / 60_000);
  if (mins >= 60) {
    hours += 1;
    mins = 0;
  }
  return `${hours} 小时 ${mins} 分`;
}

/**
 * 计算缓存命中率（0~100 整数；无计费输入返回 `null`）。
 */
export function computeCacheHitPercent(
  cacheReadTokens: number,
  billedInputTokens: number,
): number | null {
  const billed = toSafeNonNegInt(billedInputTokens);
  if (billed <= 0) return null;
  const read = Math.min(billed, toSafeNonNegInt(cacheReadTokens));
  return Math.min(100, Math.max(0, Math.round((read * 100) / billed)));
}

/**
 * 计算平均首字延迟（TTFT，毫秒；无有效步返回 `null`）。
 */
export function computeAvgTtftMs(ttftMs: number, ttftSteps: number): number | null {
  const steps = toSafeNonNegInt(ttftSteps);
  if (steps <= 0) return null;
  return toSafeNonNegInt(ttftMs) / steps;
}

/**
 * 计算输出解码速度（TPS，四舍五入整数；无有效解码采样返回 `null`）。
 */
export function computeTps(decodeTokens: number, decodeMs: number): number | null {
  const tokens = toSafeNonNegInt(decodeTokens);
  const ms = toSafeNonNegInt(decodeMs);
  if (tokens <= 0 || ms <= 0) return null;
  return Math.round(tokens / (ms / 1_000));
}

/**
 * 按 AgentScope 子集语义拆分单轮用量四桶（防缓存/思考重复计费）。
 */
export function extractTurnTokenBuckets(usage: UsagePayload): TokenBuckets {
  const promptTokens = toSafeNonNegInt(usage.promptTokens);
  const outputTokens = toSafeNonNegInt(usage.completionTokens);
  const cacheReadTokens = Math.min(promptTokens, toSafeNonNegInt(usage.cachedTokens));
  const cacheWriteTokens = Math.min(
    Math.max(0, promptTokens - cacheReadTokens),
    toSafeNonNegInt(usage.cacheCreationTokens),
  );
  const uncachedInputTokens = Math.max(0, promptTokens - cacheReadTokens - cacheWriteTokens);
  const reasoningTokens = Math.min(outputTokens, toSafeNonNegInt(usage.reasoningTokens));
  const billedInputTokens = uncachedInputTokens + cacheReadTokens + cacheWriteTokens;
  const totalTokens = billedInputTokens + outputTokens;
  return {
    promptTokens,
    uncachedInputTokens,
    cacheReadTokens,
    cacheWriteTokens,
    outputTokens,
    reasoningTokens,
    billedInputTokens,
    totalTokens,
    cacheHitPercent: computeCacheHitPercent(cacheReadTokens, billedInputTokens),
  };
}

/**
 * 计算上下文占用百分比与 3 色堆叠段（严格锚定模型实测 `usedTokens / contextWindow`，过滤零宽段防发丝伪影）。
 */
export function computeContextMetrics(
  context: ContextUsage | null | undefined,
): ContextMetrics | null {
  if (!context) return null;
  const usedTokens = toSafeNonNegInt(context.usedTokens);
  const contextWindow = toSafeNonNegInt(context.contextWindow);
  if (usedTokens <= 0 || contextWindow <= 0) return null;

  const rawPercent = Math.min(100, Math.max(0, (usedTokens * 100) / contextWindow));
  const percent = Math.min(100, Math.max(0, Math.round(rawPercent)));
  const barPercent = rawPercent;

  const hasBreakdown = context.breakdown != null;
  const systemTokens = hasBreakdown ? toSafeNonNegInt(context.breakdown?.systemTokens) : 0;
  const toolsTokens = hasBreakdown ? toSafeNonNegInt(context.breakdown?.toolsTokens) : 0;
  const messageTokens = hasBreakdown
    ? toSafeNonNegInt(context.breakdown?.messageTokens)
    : usedTokens;
  const breakdownSum = systemTokens + toolsTokens + messageTokens;

  const rawSegments: Array<{
    key: 'system' | 'tools' | 'messages';
    label: string;
    color: string;
    tokens: number;
  }> = [
    { key: 'system', label: '系统提示词', color: '#9ca3af', tokens: systemTokens },
    { key: 'tools', label: '工具定义', color: '#a855f7', tokens: toolsTokens },
    { key: 'messages', label: '对话消息', color: '#3b82f6', tokens: messageTokens },
  ];

  const segments: ContextSegment[] =
    breakdownSum > 0
      ? rawSegments
          .map((item) => ({
            ...item,
            widthPercent: (barPercent * item.tokens) / breakdownSum,
          }))
          .filter((item) => item.widthPercent > 0)
      : barPercent > 0
        ? [
            {
              key: 'messages',
              label: '对话消息',
              color: '#3b82f6',
              tokens: usedTokens,
              widthPercent: barPercent,
            },
          ]
        : [];

  return {
    usedTokens,
    contextWindow,
    percent,
    barPercent,
    systemTokens,
    toolsTokens,
    messageTokens: breakdownSum > 0 ? messageTokens : usedTokens,
    segments,
  };
}

/**
 * 将已定稿会话遥测基线与当前活跃轮次的流式增量无闪烁合并。
 */
export function mergeLiveTelemetry(
  baseline: SessionTelemetry | null,
  streamingUsage: UsagePayload | null,
): SessionTelemetry | null {
  if (!streamingUsage) {
    return baseline;
  }

  const buckets = extractTurnTokenBuckets(streamingUsage);
  const stats = streamingUsage.turnStats;
  const activeSteps = toSafeNonNegInt(stats?.steps ?? streamingUsage.stepCount);
  const activeLlmMs = toSafeNonNegInt(stats?.llmMs ?? streamingUsage.llmMs);
  const activeToolMs = toSafeNonNegInt(stats?.toolMs ?? streamingUsage.toolMs);
  const activeTtftMs = toSafeNonNegInt(stats?.ttftMs);
  const activeTtftSteps = toSafeNonNegInt(stats?.ttftSteps);
  const activeDecodeMs = toSafeNonNegInt(stats?.decodeMs);
  const activeDecodeTokens = toSafeNonNegInt(stats?.decodeTokens);

  const hasActiveTurnActivity =
    activeSteps > 0 || buckets.totalTokens > 0 || activeLlmMs > 0 || activeToolMs > 0;
  const activeContext =
    streamingUsage.context &&
    toSafeNonNegInt(streamingUsage.context.usedTokens) > 0 &&
    toSafeNonNegInt(streamingUsage.context.contextWindow) > 0
      ? streamingUsage.context
      : null;

  if (!hasActiveTurnActivity && !activeContext) {
    return baseline;
  }

  return {
    turns: (baseline?.turns ?? 0) + (hasActiveTurnActivity ? 1 : 0),
    steps: (baseline?.steps ?? 0) + activeSteps,
    llmMs: (baseline?.llmMs ?? 0) + activeLlmMs,
    toolMs: (baseline?.toolMs ?? 0) + activeToolMs,
    ttftMs: (baseline?.ttftMs ?? 0) + activeTtftMs,
    ttftSteps: (baseline?.ttftSteps ?? 0) + activeTtftSteps,
    decodeMs: (baseline?.decodeMs ?? 0) + activeDecodeMs,
    decodeTokens: (baseline?.decodeTokens ?? 0) + activeDecodeTokens,
    totalTokens: (baseline?.totalTokens ?? 0) + buckets.totalTokens,
    uncachedInputTokens: (baseline?.uncachedInputTokens ?? 0) + buckets.uncachedInputTokens,
    cacheReadTokens: (baseline?.cacheReadTokens ?? 0) + buckets.cacheReadTokens,
    cacheWriteTokens: (baseline?.cacheWriteTokens ?? 0) + buckets.cacheWriteTokens,
    outputTokens: (baseline?.outputTokens ?? 0) + buckets.outputTokens,
    reasoningTokens: (baseline?.reasoningTokens ?? 0) + buckets.reasoningTokens,
    context: activeContext ?? baseline?.context ?? null,
  };
}

export function normalizeContextBreakdown(raw: unknown): ContextBreakdown | null {
  if (!isRecord(raw)) return null;
  const systemTokens = toSafeNonNegInt(raw.systemTokens);
  const toolsTokens = toSafeNonNegInt(raw.toolsTokens);
  const messageTokens = toSafeNonNegInt(raw.messageTokens);
  if (systemTokens === 0 && toolsTokens === 0 && messageTokens === 0) {
    return null;
  }
  return { systemTokens, toolsTokens, messageTokens };
}

export function normalizeContextUsage(raw: unknown): ContextUsage | null {
  if (!isRecord(raw)) return null;
  const usedTokens = toSafeNonNegInt(raw.usedTokens);
  const contextWindow = toSafeNonNegInt(raw.contextWindow);
  if (usedTokens <= 0 || contextWindow <= 0) return null;
  return {
    usedTokens,
    contextWindow,
    breakdown: normalizeContextBreakdown(raw.breakdown),
  };
}

export function normalizeTurnStats(raw: unknown): TurnStatsPayload | null {
  if (!isRecord(raw)) return null;
  return {
    steps: toSafeNonNegInt(raw.steps),
    llmMs: toSafeNonNegInt(raw.llmMs),
    toolMs: toSafeNonNegInt(raw.toolMs),
    ttftMs: toSafeNonNegInt(raw.ttftMs),
    ttftSteps: toSafeNonNegInt(raw.ttftSteps),
    decodeMs: toSafeNonNegInt(raw.decodeMs),
    decodeTokens: toSafeNonNegInt(raw.decodeTokens),
  };
}

export function normalizeUsagePayload(raw: unknown): UsagePayload | null {
  if (!isRecord(raw)) return null;
  const promptTokens = toSafeNonNegInt(raw.promptTokens);
  const completionTokens = toSafeNonNegInt(raw.completionTokens);
  const elapsedMs = toSafeNonNegInt(raw.elapsedMs);
  const stepCount = toSafeNonNegInt(raw.stepCount);
  const turnStats = normalizeTurnStats(raw.turnStats);
  const context = normalizeContextUsage(raw.context);
  if (
    promptTokens === 0 &&
    completionTokens === 0 &&
    elapsedMs === 0 &&
    stepCount === 0 &&
    turnStats === null &&
    context === null
  ) {
    return null;
  }
  return {
    promptTokens,
    completionTokens,
    cachedTokens: toSafeNonNegInt(raw.cachedTokens),
    cacheCreationTokens: toSafeNonNegInt(raw.cacheCreationTokens),
    reasoningTokens: toSafeNonNegInt(raw.reasoningTokens),
    elapsedMs,
    stepCount: stepCount > 0 ? stepCount : turnStats?.steps,
    llmMs: toSafeNonNegInt(raw.llmMs) || turnStats?.llmMs,
    toolMs: toSafeNonNegInt(raw.toolMs) || turnStats?.toolMs,
    turnStats,
    context,
  };
}

export function normalizeSessionTelemetry(raw: unknown): SessionTelemetry | null {
  if (!isRecord(raw)) return null;
  const turns = toSafeNonNegInt(raw.turns);
  const steps = toSafeNonNegInt(raw.steps);
  const totalTokens = toSafeNonNegInt(raw.totalTokens);
  const context = normalizeContextUsage(raw.context);
  if (turns === 0 && steps === 0 && totalTokens === 0 && context === null) {
    return null;
  }
  return {
    turns,
    steps,
    llmMs: toSafeNonNegInt(raw.llmMs),
    toolMs: toSafeNonNegInt(raw.toolMs),
    ttftMs: toSafeNonNegInt(raw.ttftMs),
    ttftSteps: toSafeNonNegInt(raw.ttftSteps),
    decodeMs: toSafeNonNegInt(raw.decodeMs),
    decodeTokens: toSafeNonNegInt(raw.decodeTokens),
    totalTokens,
    uncachedInputTokens: toSafeNonNegInt(raw.uncachedInputTokens),
    cacheReadTokens: toSafeNonNegInt(raw.cacheReadTokens),
    cacheWriteTokens: toSafeNonNegInt(raw.cacheWriteTokens),
    outputTokens: toSafeNonNegInt(raw.outputTokens),
    reasoningTokens: toSafeNonNegInt(raw.reasoningTokens),
    context,
  };
}

function normalizeUsageBucket(raw: unknown): UsageBucket {
  const obj = isRecord(raw) ? raw : {};
  return {
    totalTokens: toSafeNonNegInt(obj.totalTokens),
    uncachedInputTokens: toSafeNonNegInt(obj.uncachedInputTokens),
    cacheReadTokens: toSafeNonNegInt(obj.cacheReadTokens),
    cacheWriteTokens: toSafeNonNegInt(obj.cacheWriteTokens),
    outputTokens: toSafeNonNegInt(obj.outputTokens),
    reasoningTokens: toSafeNonNegInt(obj.reasoningTokens),
    turnCount: toSafeNonNegInt(obj.turnCount),
    stepCount: toSafeNonNegInt(obj.stepCount),
  };
}

export function normalizeUserDailyUsage(raw: unknown): UserDailyUsage {
  const obj = isRecord(raw) ? raw : {};
  const rawDaily = Array.isArray(obj.daily) ? obj.daily : [];
  const daily: DailyUsagePoint[] = rawDaily
    .filter(isRecord)
    .map((item) => ({
      date: typeof item.date === 'string' ? item.date : '',
      ...normalizeUsageBucket(item),
    }))
    .filter((item) => item.date.length > 0);
  return {
    days: toSafeNonNegInt(obj.days) || daily.length || 14,
    today: normalizeUsageBucket(obj.today),
    summary: normalizeUsageBucket(obj.summary),
    daily,
  };
}
