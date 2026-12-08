<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import {
  Bot,
  CheckCircle2,
  ChevronDown,
  Database,
  FileCode2,
  FilePenLine,
  FileText,
  Loader2,
  Search,
  Sparkles,
  Terminal,
  Wrench,
  XCircle,
} from 'lucide-vue-next';
import type {
  ChainStep,
  RenderSegment,
  SubAgentDelegationStep,
  ToolCallBlock,
} from '@/types/message';
import {
  describeToolCall,
  getSubAgentDisplayName,
  normalizeToolOutput,
  type ToolDisplayInfo,
  type ToolIconKind,
} from '@/utils/blocks';

type ExecutionChainSegment = Extract<RenderSegment, { kind: 'execution_chain' }>;

const props = defineProps<{
  segment: ExecutionChainSegment;
  streaming?: boolean;
  elapsedMs?: number | null;
  liveStatusText?: string | null;
}>();

const liveSeconds = ref(0);
let timerId: ReturnType<typeof setInterval> | null = null;
const startedAt = ref<number | null>(null);

function startTimer(): void {
  if (timerId !== null) return;
  startedAt.value = Date.now();
  liveSeconds.value = 0;
  timerId = setInterval(() => {
    if (startedAt.value != null) {
      liveSeconds.value = Math.max(1, Math.floor((Date.now() - startedAt.value) / 1000));
    }
  }, 1000);
}

function stopTimer(): void {
  if (timerId !== null) {
    clearInterval(timerId);
    timerId = null;
  }
}

watch(
  () => props.streaming,
  (isStreaming) => {
    if (isStreaming) {
      startTimer();
    } else {
      stopTimer();
    }
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  stopTimer();
});

const isActive = computed(() => Boolean(props.streaming) || props.segment.hasRunning);

const defaultOpen = computed(
  () =>
    Boolean(props.streaming) ||
    props.segment.hasRunning ||
    props.segment.subAgentCount > 0 ||
    props.segment.toolCount > 0,
);

function formatReadableDuration(ms: number): string {
  const totalSecs = ms >= 1000 ? Math.round(ms / 1000) : Number((ms / 1000).toFixed(1));
  if (totalSecs >= 60) {
    const mins = Math.floor(totalSecs / 60);
    const rem = totalSecs % 60;
    return rem > 0 ? `${mins} 分 ${rem} 秒` : `${mins} 分`;
  }
  return `${totalSecs} 秒`;
}

const headerTitle = computed(() => {
  if (isActive.value) {
    if (props.liveStatusText) {
      return liveSeconds.value > 0
        ? `${props.liveStatusText}（${liveSeconds.value}s）`
        : props.liveStatusText;
    }
    return liveSeconds.value > 0 ? `思考与执行中（${liveSeconds.value}s）` : '思考与执行中…';
  }

  const effectiveMs =
    props.elapsedMs != null && props.elapsedMs > 0
      ? props.elapsedMs
      : props.segment.totalCostMs > 0
        ? props.segment.totalCostMs
        : null;

  if (effectiveMs != null) {
    return `已思考（用时 ${formatReadableDuration(effectiveMs)}）`;
  }

  return props.segment.toolCount > 0 || props.segment.subAgentCount > 0
    ? '已完成思考与调用'
    : '已思考';
});

const headerMetaSuffix = computed(() => {
  if (props.segment.subAgentCount > 0 && props.segment.toolCount > 1) {
    return `主 Agent · 含 ${props.segment.subAgentCount} 个 Sub-Agent`;
  }
  if (props.segment.subAgentCount > 0) {
    return '主 Agent · 委派 Sub-Agent';
  }
  if (props.segment.toolCount > 0) {
    return `${props.segment.toolCount} 次工具调用`;
  }
  return '';
});

function splitParagraphs(text: string): string[] {
  return text
    .split(/\n{2,}/)
    .map((p) => p.trim())
    .filter((p) => p.length > 0);
}

function iconComponent(kind: ToolIconKind) {
  switch (kind) {
    case 'subagent':
      return Bot;
    case 'files':
      return FileCode2;
    case 'edit':
      return FilePenLine;
    case 'read':
      return FileText;
    case 'terminal':
      return Terminal;
    case 'search':
      return Search;
    case 'memory':
      return Database;
    default:
      return Wrench;
  }
}

function formatShortDuration(costMs?: number): string | null {
  if (costMs == null || Number.isNaN(costMs)) return null;
  if (costMs < 1000) return `${costMs}ms`;
  const secs = costMs / 1000;
  if (secs >= 60) {
    const mins = Math.floor(secs / 60);
    const rem = Math.round(secs % 60);
    return rem > 0 ? `${mins}m${rem}s` : `${mins}m`;
  }
  return `${secs.toFixed(1)}s`;
}

function formatFileBasename(filePath: string): string {
  const parts = filePath.split('/');
  return parts[parts.length - 1] || filePath;
}

function hasToolDetails(block: ToolCallBlock): boolean {
  const out = normalizeToolOutput(block);
  return Boolean(
    (block.args && Object.keys(block.args).length > 0) ||
      out.summary ||
      out.tail ||
      block.exitCode != null,
  );
}

function formatArgsPreview(args?: Record<string, unknown>): string {
  if (!args) return '';
  try {
    const cloned: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(args)) {
      if (k === 'files' && Array.isArray(v)) {
        cloned[k] = v.map((item) => {
          if (item && typeof item === 'object' && 'path' in item) {
            const rec = item as Record<string, unknown>;
            const contentLen = typeof rec.content === 'string' ? rec.content.length : 0;
            return { path: rec.path, chars: contentLen };
          }
          return item;
        });
      } else if (typeof v === 'string' && v.length > 600) {
        cloned[k] = `${v.slice(0, 600)}… (${v.length} chars)`;
      } else {
        cloned[k] = v;
      }
    }
    return JSON.stringify(cloned, null, 2);
  } catch {
    return String(args);
  }
}

function getSubAgentStatus(step: SubAgentDelegationStep): 'running' | 'error' | 'success' {
  if (step.activator?.status === 'running') return 'running';
  if (step.activator?.status === 'error' || step.activator?.status === 'timeout') return 'error';
  for (const child of step.children) {
    if (child.kind === 'tool_call') {
      if (child.block.status === 'running') return 'running';
      if (child.block.status === 'error' || child.block.status === 'timeout') return 'error';
    }
  }
  return 'success';
}

function getSubAgentInfo(step: SubAgentDelegationStep): {
  displayName: string;
  target?: string;
  instruction?: string;
  duration: string | null;
  toolStepsCount: number;
  statusCount: number;
} {
  const activatorInfo: ToolDisplayInfo | null = step.activator
    ? describeToolCall(step.activator)
    : null;

  let childCostMs = 0;
  let toolStepsCount = 0;
  let statusCount = 0;
  for (const child of step.children) {
    if (child.kind === 'tool_call') {
      toolStepsCount += 1;
      if (child.block.costMs != null) childCostMs += child.block.costMs;
    } else if (child.kind === 'status') {
      statusCount += 1;
    }
  }

  const durationMs =
    step.activator?.costMs != null
      ? step.activator.costMs
      : childCostMs > 0
        ? childCostMs
        : undefined;

  return {
    displayName: activatorInfo?.subAgentDisplayName || getSubAgentDisplayName(step.source),
    target: activatorInfo?.target,
    instruction: activatorInfo?.instruction,
    duration: formatShortDuration(durationMs),
    toolStepsCount,
    statusCount,
  };
}

function isStepError(status?: string): boolean {
  return status === 'error' || status === 'timeout';
}

function stepToolInfo(step: Extract<ChainStep, { kind: 'tool_call' }>): ToolDisplayInfo {
  return describeToolCall(step.block);
}

function isMemoryTool(block: ToolCallBlock): boolean {
  return (block.name || '').toLowerCase().includes('memory');
}
</script>

<template>
  <details
    :open="defaultOpen"
    data-testid="execution-chain"
    class="wa-details group/chain mb-1 min-w-0 max-w-full"
  >
    <!-- Furrow-Harmonized Reasoning & Execution Chain Header -->
    <summary
      class="inline-flex max-w-full select-none items-center gap-2 rounded-md px-1.5 py-1 text-[13px] font-medium transition-colors hover:bg-black/[0.04] dark:hover:bg-white/[0.05]"
      style="color: var(--wa-text-secondary)"
    >
      <Loader2
        v-if="isActive"
        class="h-4 w-4 shrink-0 animate-spin"
        style="color: var(--wa-brand)"
        aria-hidden="true"
      />
      <Sparkles
        v-else
        class="h-3.5 w-3.5 shrink-0"
        style="color: var(--wa-text-muted)"
        aria-hidden="true"
      />

      <span class="wa-num truncate" style="color: var(--wa-text-primary)">
        {{ headerTitle }}
      </span>

      <span
        v-if="headerMetaSuffix"
        class="hidden truncate text-[11.5px] font-normal sm:inline"
        style="color: var(--wa-text-muted)"
      >
        · {{ headerMetaSuffix }}
      </span>

      <ChevronDown
        class="wa-chevron h-3.5 w-3.5 shrink-0 opacity-65"
        aria-hidden="true"
      />
    </summary>

    <!-- Vertical Main-Agent Reasoning & Tool Timeline -->
    <div
      class="mt-2 ml-2 sm:ml-2.5 min-w-0 max-w-full space-y-2.5 border-l-2 pl-3 sm:pl-4 pb-1"
      style="border-color: var(--wa-rail)"
    >
      <template v-for="step in segment.steps" :key="step.key">
        <!-- 1. Main Agent Thinking Paragraphs -->
        <div
          v-if="step.kind === 'thinking'"
          class="space-y-1.5 text-[13px] leading-[1.7]"
          style="color: var(--wa-text-secondary)"
        >
          <div
            v-for="(para, pIdx) in splitParagraphs(step.text)"
            :key="pIdx"
            class="flex items-start gap-2"
          >
            <span
              class="mt-2.5 h-1.5 w-1.5 shrink-0 rounded-full opacity-50"
              style="background-color: var(--wa-text-muted)"
              aria-hidden="true"
            />
            <p class="min-w-0 flex-1 whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{{ para }}</p>
          </div>
        </div>

        <!-- 2. Main Agent Status Milestone -->
        <div
          v-else-if="step.kind === 'status'"
          class="flex min-w-0 items-center gap-2 text-xs"
          style="color: var(--wa-text-muted)"
        >
          <span
            class="h-1.5 w-1.5 shrink-0 rounded-full"
            style="background-color: var(--wa-brand)"
            aria-hidden="true"
          />
          <span class="min-w-0 break-words [overflow-wrap:anywhere]">{{ step.text }}</span>
        </div>

        <!-- 3. Main Agent Lightweight Inline Tool Call (e.g. Memory / Search) -->
        <div
          v-else-if="step.kind === 'tool_call'"
          :data-testid="`tool-step-${step.block.name}`"
          class="min-w-0 text-[12.5px]"
        >
          <details v-if="hasToolDetails(step.block)" class="wa-details">
            <summary
              class="flex min-w-0 items-center justify-between gap-2 rounded-lg px-1.5 py-1 transition hover:bg-black/[0.035] dark:hover:bg-white/[0.04]"
            >
              <div class="flex min-w-0 flex-1 items-center gap-2">
                <Loader2
                  v-if="step.block.status === 'running'"
                  class="h-3.5 w-3.5 shrink-0 animate-spin"
                  style="color: var(--wa-brand)"
                  aria-hidden="true"
                />
                <XCircle
                  v-else-if="isStepError(step.block.status)"
                  class="h-3.5 w-3.5 shrink-0 text-red-500"
                  aria-hidden="true"
                />
                <component
                  :is="iconComponent(stepToolInfo(step).icon)"
                  v-else
                  class="h-3.5 w-3.5 shrink-0"
                  style="color: var(--wa-text-muted)"
                  aria-hidden="true"
                />

                <span class="shrink-0 font-medium" style="color: var(--wa-text-secondary)">
                  {{ stepToolInfo(step).label }}
                </span>

                <span
                  v-if="stepToolInfo(step).target"
                  class="min-w-0 truncate text-xs"
                  style="color: var(--wa-text-muted)"
                >
                  {{ stepToolInfo(step).target }}
                </span>
              </div>

              <div class="flex shrink-0 items-center gap-1.5 text-[11px]" style="color: var(--wa-text-muted)">
                <span v-if="formatShortDuration(step.block.costMs)" class="font-mono">
                  {{ formatShortDuration(step.block.costMs) }}
                </span>
                <ChevronDown class="wa-chevron h-3.5 w-3.5 opacity-60" aria-hidden="true" />
              </div>
            </summary>

            <!-- Soft, Harmonized Detail Panel (NO harsh black box!) -->
            <div
              class="mt-1.5 ml-5 space-y-1.5 rounded-xl border px-3 py-2.5 text-xs wa-subtle"
            >
              <!-- Friendly prose layout for memory tools -->
              <template v-if="isMemoryTool(step.block) && stepToolInfo(step).readableContent">
                <p class="whitespace-pre-wrap break-words leading-relaxed" style="color: var(--wa-text-primary)">
                  {{ stepToolInfo(step).readableContent }}
                </p>
                <div
                  v-if="normalizeToolOutput(step.block).summary"
                  class="flex items-center gap-1.5 pt-0.5 text-[11px]"
                  :class="isStepError(step.block.status) ? 'text-red-500' : ''"
                  :style="!isStepError(step.block.status) ? 'color: var(--wa-text-muted)' : undefined"
                >
                  <CheckCircle2
                    v-if="!isStepError(step.block.status)"
                    class="h-3 w-3 shrink-0 text-emerald-500"
                    aria-hidden="true"
                  />
                  <span>{{ normalizeToolOutput(step.block).summary }}</span>
                </div>
              </template>

              <!-- Standard structured view for other main-agent tools -->
              <template v-else>
                <div
                  v-if="normalizeToolOutput(step.block).summary"
                  class="break-words text-[11.5px] font-medium"
                  :class="isStepError(step.block.status) ? 'text-red-500' : 'text-emerald-600 dark:text-emerald-400'"
                >
                  {{ normalizeToolOutput(step.block).summary }}
                </div>
                <pre
                  v-if="step.block.args && Object.keys(step.block.args).length > 0"
                  class="max-h-36 overflow-auto rounded-lg border px-2.5 py-2 font-mono text-[11px] leading-relaxed wa-surface"
                  style="color: var(--wa-text-secondary)"
                >{{ formatArgsPreview(step.block.args) }}</pre>
                <pre
                  v-if="normalizeToolOutput(step.block).tail"
                  class="max-h-36 overflow-auto rounded-lg border px-2.5 py-2 font-mono text-[11px] leading-relaxed wa-surface"
                  style="color: var(--wa-text-secondary)"
                >{{ normalizeToolOutput(step.block).tail }}</pre>
              </template>
            </div>
          </details>

          <div v-else class="flex items-center gap-2 px-1.5 py-1">
            <Loader2
              v-if="step.block.status === 'running'"
              class="h-3.5 w-3.5 shrink-0 animate-spin"
              style="color: var(--wa-brand)"
              aria-hidden="true"
            />
            <XCircle
              v-else-if="isStepError(step.block.status)"
              class="h-3.5 w-3.5 shrink-0 text-red-500"
              aria-hidden="true"
            />
            <component
              :is="iconComponent(stepToolInfo(step).icon)"
              v-else
              class="h-3.5 w-3.5 shrink-0"
              style="color: var(--wa-text-muted)"
              aria-hidden="true"
            />
            <span class="font-medium" style="color: var(--wa-text-secondary)">
              {{ stepToolInfo(step).label }}
            </span>
          </div>
        </div>

        <!-- 4. Sub-Agent Invocation Branch (Main Agent delegates to Sub-Agent e.g. web-builder) -->
        <div
          v-else-if="step.kind === 'sub_agent'"
          :data-testid="`activity-group-${step.source}`"
          class="min-w-0 max-w-full overflow-hidden rounded-xl border px-3 py-2 transition"
          :style="
            getSubAgentStatus(step) === 'running'
              ? 'background-color: var(--wa-bg-sidebar); border-color: color-mix(in oklab, var(--wa-brand) 35%, transparent)'
              : 'background-color: var(--wa-bg-sidebar); border-color: var(--wa-border)'
          "
        >
          <details
            :open="Boolean(streaming) || getSubAgentStatus(step) === 'running'"
            class="wa-details"
          >
            <summary
              class="flex min-w-0 flex-wrap items-center justify-between gap-2 py-0.5 text-xs"
            >
              <div class="flex min-w-0 flex-1 flex-wrap items-center gap-1.5">
                <Loader2
                  v-if="getSubAgentStatus(step) === 'running'"
                  class="h-3.5 w-3.5 shrink-0 animate-spin"
                  style="color: var(--wa-brand)"
                  aria-hidden="true"
                />
                <XCircle
                  v-else-if="getSubAgentStatus(step) === 'error'"
                  class="h-3.5 w-3.5 shrink-0 text-red-500"
                  aria-hidden="true"
                />
                <CheckCircle2
                  v-else
                  class="h-3.5 w-3.5 shrink-0 text-emerald-500"
                  aria-hidden="true"
                />

                <Bot
                  class="h-3.5 w-3.5 shrink-0"
                  style="color: var(--wa-brand)"
                  aria-hidden="true"
                />

                <span class="font-medium" style="color: var(--wa-text-primary)">
                  调用 Sub-Agent
                </span>

                <span
                  class="rounded-md px-1.5 py-0.5 font-mono text-[10.5px] font-medium"
                  style="background-color: var(--wa-emerald-soft); color: var(--wa-emerald-text)"
                >
                  {{ step.source }}
                </span>

                <span
                  v-if="getSubAgentInfo(step).target"
                  class="min-w-0 truncate text-[11.5px]"
                  style="color: var(--wa-text-muted)"
                >
                  · {{ getSubAgentInfo(step).target }}
                </span>
              </div>

              <div class="flex shrink-0 items-center gap-2 text-[11px]" style="color: var(--wa-text-muted)">
                <span v-if="getSubAgentInfo(step).toolStepsCount > 0" class="font-mono">
                  {{ getSubAgentInfo(step).toolStepsCount }} 步
                </span>
                <span v-if="getSubAgentInfo(step).duration" class="font-mono">
                  {{ getSubAgentInfo(step).duration }}
                </span>
                <ChevronDown class="wa-chevron h-3.5 w-3.5 opacity-65" aria-hidden="true" />
              </div>
            </summary>

            <!-- Nested Sub-Agent Internal Timeline -->
            <div
              class="mt-2 ml-1 sm:ml-1.5 min-w-0 max-w-full space-y-2 border-l-2 pl-2.5 sm:pl-3.5 pt-0.5 pb-0.5"
              style="border-color: var(--wa-rail)"
            >
              <!-- Optional Delegated Prompt (collapsed by default) -->
              <details
                v-if="getSubAgentInfo(step).instruction"
                class="wa-details text-[11.5px]"
              >
                <summary
                  class="inline-flex items-center gap-1.5 rounded-md px-1 py-0.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.05]"
                  style="color: var(--wa-text-muted)"
                >
                  <span>委派指令</span>
                  <ChevronDown class="wa-chevron h-3 w-3 opacity-70" aria-hidden="true" />
                </summary>
                <p
                  class="mt-1.5 rounded-lg border px-2.5 py-2 whitespace-pre-wrap break-words text-[11.5px] leading-relaxed wa-surface"
                  style="color: var(--wa-text-secondary)"
                >
                  {{ getSubAgentInfo(step).instruction }}
                </p>
              </details>

              <!-- Sub-Agent Children Steps -->
              <template v-for="child in step.children" :key="child.key">
                <!-- Sub-Agent Status Milestone -->
                <div
                  v-if="child.kind === 'status'"
                  class="flex items-center gap-2 text-[11.5px]"
                  style="color: var(--wa-text-muted)"
                >
                  <span class="h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-500/75" aria-hidden="true" />
                  <span>{{ child.text }}</span>
                </div>

                <!-- Sub-Agent Thinking (collapsed by default so raw CoT doesn't flood chat) -->
                <details
                  v-else-if="child.kind === 'thinking'"
                  :open="Boolean(streaming)"
                  class="wa-details text-[11.5px]"
                >
                  <summary
                    class="inline-flex items-center gap-1.5 rounded-md px-1 py-0.5 transition hover:bg-black/[0.04] dark:hover:bg-white/[0.05]"
                    style="color: var(--wa-text-muted)"
                  >
                    <span>Sub-Agent 思考过程</span>
                    <ChevronDown class="wa-chevron h-3 w-3 opacity-70" aria-hidden="true" />
                  </summary>
                  <div
                    class="mt-1 space-y-1.5 rounded-lg px-2.5 py-2 text-[11.5px] leading-relaxed wa-surface"
                    style="color: var(--wa-text-muted)"
                  >
                    <p
                      v-for="(para, pIdx) in splitParagraphs(child.text)"
                      :key="pIdx"
                      class="whitespace-pre-wrap break-words"
                    >
                      {{ para }}
                    </p>
                  </div>
                </details>

                <!-- Sub-Agent Lightweight Inline Tool Call -->
                <div
                  v-else-if="child.kind === 'tool_call'"
                  :data-testid="`subagent-tool-${child.block.name}`"
                  class="min-w-0 text-xs"
                >
                  <details class="wa-details">
                    <summary
                      class="flex min-w-0 flex-wrap items-center justify-between gap-2 rounded-lg px-1.5 py-1 transition hover:bg-black/[0.035] dark:hover:bg-white/[0.04]"
                    >
                      <div class="flex min-w-0 flex-wrap items-center gap-1.5">
                        <Loader2
                          v-if="child.block.status === 'running'"
                          class="h-3.5 w-3.5 shrink-0 animate-spin"
                          style="color: var(--wa-brand)"
                          aria-hidden="true"
                        />
                        <XCircle
                          v-else-if="isStepError(child.block.status)"
                          class="h-3.5 w-3.5 shrink-0 text-red-500"
                          aria-hidden="true"
                        />
                        <CheckCircle2
                          v-else
                          class="h-3.5 w-3.5 shrink-0 text-emerald-500"
                          aria-hidden="true"
                        />

                        <component
                          :is="iconComponent(stepToolInfo(child).icon)"
                          class="h-3.5 w-3.5 shrink-0 opacity-70"
                          style="color: var(--wa-text-secondary)"
                          aria-hidden="true"
                        />

                        <span class="font-medium" style="color: var(--wa-text-primary)">
                          {{ stepToolInfo(child).label }}
                        </span>

                        <span
                          v-if="stepToolInfo(child).target && stepToolInfo(child).files.length <= 1"
                          class="max-w-[220px] truncate rounded px-1.5 py-0.5 font-mono text-[11px] wa-surface"
                          style="color: var(--wa-text-secondary)"
                        >
                          {{ stepToolInfo(child).target }}
                        </span>

                        <template v-if="stepToolInfo(child).files.length > 1">
                          <span
                            v-for="file in stepToolInfo(child).files.slice(0, 4)"
                            :key="file"
                            :title="file"
                            class="rounded px-1.5 py-0.5 font-mono text-[10.5px] wa-surface"
                            style="color: var(--wa-text-secondary)"
                          >
                            {{ formatFileBasename(file) }}
                          </span>
                          <span
                            v-if="stepToolInfo(child).files.length > 4"
                            class="rounded px-1.5 py-0.5 font-mono text-[10.5px] wa-surface"
                            style="color: var(--wa-text-muted)"
                          >
                            +{{ stepToolInfo(child).files.length - 4 }}
                          </span>
                        </template>
                      </div>

                      <div class="flex shrink-0 items-center gap-1.5 text-[11px]" style="color: var(--wa-text-muted)">
                        <span
                          v-if="formatShortDuration(child.block.costMs)"
                          class="font-mono"
                        >
                          {{ formatShortDuration(child.block.costMs) }}
                        </span>
                        <ChevronDown
                          v-if="hasToolDetails(child.block)"
                          class="wa-chevron h-3.5 w-3.5 opacity-60"
                          aria-hidden="true"
                        />
                      </div>
                    </summary>

                    <!-- Soft Detail Drawer (deduplicated summary/tail, light-harmonized surface) -->
                    <div
                      v-if="hasToolDetails(child.block)"
                      class="mt-1 ml-5 space-y-2 rounded-xl border px-2.5 py-2 text-[11px] wa-surface"
                    >
                      <div class="flex flex-wrap items-center justify-between gap-2">
                        <span
                          v-if="normalizeToolOutput(child.block).summary"
                          class="break-words font-medium"
                          :class="
                            isStepError(child.block.status)
                              ? 'text-red-500'
                              : 'text-emerald-600 dark:text-emerald-400'
                          "
                        >
                          {{ normalizeToolOutput(child.block).summary }}
                        </span>
                        <span class="font-mono text-[10px]" style="color: var(--wa-text-muted)">
                          {{ child.block.name }}<template v-if="child.block.exitCode != null"> · exit {{ child.block.exitCode }}</template>
                        </span>
                      </div>

                      <div
                        v-if="stepToolInfo(child).files.length > 1"
                        class="flex flex-wrap gap-1"
                      >
                        <span
                          v-for="file in stepToolInfo(child).files"
                          :key="file"
                          class="rounded px-1.5 py-0.5 font-mono text-[10px] wa-subtle"
                          style="color: var(--wa-text-secondary)"
                        >
                          {{ file }}
                        </span>
                      </div>

                      <pre
                        v-if="child.block.args && Object.keys(child.block.args).length > 0"
                        class="max-h-36 overflow-auto rounded-lg px-2.5 py-2 font-mono text-[11px] leading-relaxed wa-subtle"
                        style="color: var(--wa-text-secondary)"
                      >{{ formatArgsPreview(child.block.args) }}</pre>

                      <pre
                        v-if="normalizeToolOutput(child.block).tail"
                        class="max-h-40 overflow-auto rounded-lg px-2.5 py-2 font-mono text-[11px] leading-relaxed wa-subtle"
                        style="color: var(--wa-text-secondary)"
                      >{{ normalizeToolOutput(child.block).tail }}</pre>
                    </div>
                  </details>
                </div>
              </template>

              <!-- Only show activator summary if error or no nested child steps -->
              <div
                v-if="
                  step.activator?.summary &&
                  (isStepError(step.activator.status) || step.children.length === 0)
                "
                class="break-words rounded-lg px-2 py-1 text-[11px] wa-surface"
                :class="
                  isStepError(step.activator.status)
                    ? 'font-medium text-red-500'
                    : 'text-emerald-700 dark:text-emerald-300'
                "
              >
                {{ normalizeToolOutput(step.activator).summary }}
              </div>
            </div>
          </details>
        </div>
      </template>
    </div>
  </details>
</template>
