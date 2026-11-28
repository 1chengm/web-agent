<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, reactive } from 'vue';
import { Check, Copy } from 'lucide-vue-next';
import { buildCopyAnnouncement, copyTextToClipboard } from '@/utils/clipboard';
import { parseMarkdownBlocks, type InlineToken } from '@/utils/markdown';

const props = defineProps<{
  text: string;
  prefixBadge?: string | null;
  prefixBadgeClass?: string;
}>();

const blocks = computed(() => parseMarkdownBlocks(props.text));
const copyState = reactive<Record<number, 'copied' | 'failed' | undefined>>({});
const copyAnnouncement = reactive<Record<number, string>>({});
const timers = new Map<number, ReturnType<typeof setTimeout>>();

onBeforeUnmount(() => {
  for (const timer of timers.values()) {
    clearTimeout(timer);
  }
  timers.clear();
});

async function copyBlock(idx: number, code: string): Promise<void> {
  const existing = timers.get(idx);
  if (existing) clearTimeout(existing);

  const ok = await copyTextToClipboard(code);
  copyState[idx] = ok ? 'copied' : 'failed';
  copyAnnouncement[idx] = '';
  await nextTick();
  copyAnnouncement[idx] = buildCopyAnnouncement(ok);

  timers.set(
    idx,
    setTimeout(() => {
      delete copyState[idx];
      copyAnnouncement[idx] = '';
      timers.delete(idx);
    }, 2000),
  );
}

function headingClass(level: 1 | 2 | 3 | 4): string {
  switch (level) {
    case 1:
      return 'text-[17px] font-bold tracking-tight';
    case 2:
      return 'text-[15.5px] font-semibold tracking-tight';
    case 3:
      return 'text-[14.5px] font-semibold';
    default:
      return 'text-xs font-semibold uppercase tracking-wider';
  }
}

function hasTokens(tokens: InlineToken[]): boolean {
  return tokens.length > 0;
}
</script>

<template>
  <div class="min-w-0 max-w-full space-y-3 text-[14.5px] leading-[1.75] break-words [overflow-wrap:anywhere]" style="color: var(--wa-text-primary)">
    <span
      v-if="prefixBadge"
      class="mr-1.5 inline-block rounded px-1.5 py-0.5 font-mono text-[10px] font-medium"
      :class="prefixBadgeClass"
    >
      {{ prefixBadge }}
    </span>

    <template v-for="(node, idx) in blocks" :key="idx">
      <!-- Heading (rendered as h3/h4 so page h1/h2 outline stays intact) -->
      <component
        :is="node.level <= 2 ? 'h3' : 'h4'"
        v-if="node.type === 'heading'"
        :class="headingClass(node.level)"
        class="pt-1.5"
      >
        <template v-for="(tok, tIdx) in node.tokens" :key="tIdx">
          <code
            v-if="tok.type === 'code'"
            class="rounded-md px-1.5 py-0.5 font-mono text-[12.5px] break-words [overflow-wrap:anywhere] wa-subtle"
          >{{ tok.text }}</code>
          <strong v-else-if="tok.type === 'strong'" class="font-semibold">{{ tok.text }}</strong>
          <em v-else-if="tok.type === 'em'" class="italic">{{ tok.text }}</em>
          <a
            v-else-if="tok.type === 'link'"
            :href="tok.href"
            target="_blank"
            rel="noopener noreferrer"
            class="font-medium underline underline-offset-2 hover:opacity-80"
            style="color: var(--wa-brand-text)"
          >{{ tok.label }}</a>
          <template v-else>{{ tok.text }}</template>
        </template>
      </component>

      <!-- Fenced Code Block -->
      <div
        v-else-if="node.type === 'code_block'"
        class="max-w-full overflow-hidden rounded-2xl border border-slate-800/90 wa-code-surface"
      >
        <div class="flex items-center justify-between border-b border-slate-800/90 bg-slate-900/90 px-3.5 py-2 text-[11px] text-slate-400">
          <span class="font-mono uppercase">{{ node.lang }}</span>
          <span class="inline-flex items-center gap-1.5">
            <button
              type="button"
              :aria-label="copyState[idx] === 'copied' ? `已复制 ${node.lang} 代码` : `复制 ${node.lang} 代码片段`"
              :data-copied="copyState[idx] === 'copied' ? '' : undefined"
              :data-failed="copyState[idx] === 'failed' ? '' : undefined"
              class="inline-flex min-h-6 min-w-6 items-center gap-1 rounded-md px-2 py-0.5 text-[11px] text-slate-300 transition hover:bg-slate-800 hover:text-white"
              @click="copyBlock(idx, node.code)"
            >
              <Check v-if="copyState[idx] === 'copied'" class="h-3 w-3 text-emerald-400" aria-hidden="true" />
              <Copy v-else class="h-3 w-3" aria-hidden="true" />
              <span>{{ copyState[idx] === 'copied' ? '已复制' : copyState[idx] === 'failed' ? '复制失败' : '复制' }}</span>
            </button>
            <span role="status" class="visually-hidden">{{ copyAnnouncement[idx] }}</span>
          </span>
        </div>
        <pre class="overflow-x-auto p-3.5 font-mono text-[12.5px] leading-relaxed text-slate-100"><code>{{ node.code }}</code></pre>
      </div>

      <!-- Blockquote -->
      <blockquote
        v-else-if="node.type === 'blockquote'"
        class="rounded-r-xl border-l-3 py-1.5 pl-3.5 whitespace-pre-wrap wa-subtle"
        style="border-color: var(--wa-brand); color: var(--wa-text-secondary)"
      >
        <template v-for="(tok, tIdx) in node.tokens" :key="tIdx">
          <code
            v-if="tok.type === 'code'"
            class="rounded px-1 py-0.5 font-mono text-xs wa-surface"
          >{{ tok.text }}</code>
          <strong v-else-if="tok.type === 'strong'" class="font-semibold">{{ tok.text }}</strong>
          <em v-else-if="tok.type === 'em'" class="italic">{{ tok.text }}</em>
          <a
            v-else-if="tok.type === 'link'"
            :href="tok.href"
            target="_blank"
            rel="noopener noreferrer"
            class="underline"
            style="color: var(--wa-brand-text)"
          >{{ tok.label }}</a>
          <template v-else>{{ tok.text }}</template>
        </template>
      </blockquote>

      <!-- Unordered List -->
      <ul
        v-else-if="node.type === 'ul'"
        role="list"
        class="list-disc space-y-1.5 pl-5"
      >
        <li v-for="(item, iIdx) in node.items" :key="iIdx">
          <template v-for="(tok, tIdx) in item" :key="tIdx">
            <code
              v-if="tok.type === 'code'"
              class="rounded-md px-1.5 py-0.5 font-mono text-[12.5px] wa-subtle"
            >{{ tok.text }}</code>
            <strong v-else-if="tok.type === 'strong'" class="font-semibold">{{ tok.text }}</strong>
            <em v-else-if="tok.type === 'em'" class="italic">{{ tok.text }}</em>
            <a
              v-else-if="tok.type === 'link'"
              :href="tok.href"
              target="_blank"
              rel="noopener noreferrer"
              class="font-medium underline underline-offset-2"
              style="color: var(--wa-brand-text)"
            >{{ tok.label }}</a>
            <template v-else>{{ tok.text }}</template>
          </template>
        </li>
      </ul>

      <!-- Ordered List -->
      <ol
        v-else-if="node.type === 'ol'"
        role="list"
        class="list-decimal space-y-1.5 pl-5"
      >
        <li v-for="(item, iIdx) in node.items" :key="iIdx">
          <template v-for="(tok, tIdx) in item" :key="tIdx">
            <code
              v-if="tok.type === 'code'"
              class="rounded-md px-1.5 py-0.5 font-mono text-[12.5px] wa-subtle"
            >{{ tok.text }}</code>
            <strong v-else-if="tok.type === 'strong'" class="font-semibold">{{ tok.text }}</strong>
            <em v-else-if="tok.type === 'em'" class="italic">{{ tok.text }}</em>
            <a
              v-else-if="tok.type === 'link'"
              :href="tok.href"
              target="_blank"
              rel="noopener noreferrer"
              class="font-medium underline underline-offset-2"
              style="color: var(--wa-brand-text)"
            >{{ tok.label }}</a>
            <template v-else>{{ tok.text }}</template>
          </template>
        </li>
      </ol>

      <!-- Divider -->
      <hr v-else-if="node.type === 'hr'" class="my-2 border-t" style="border-color: var(--wa-border)" />

      <!-- Paragraph -->
      <p
        v-else-if="node.type === 'paragraph' && hasTokens(node.tokens)"
        class="whitespace-pre-wrap"
      >
        <template v-for="(tok, tIdx) in node.tokens" :key="tIdx">
          <code
            v-if="tok.type === 'code'"
            class="rounded-md px-1.5 py-0.5 font-mono text-[12.5px] break-words [overflow-wrap:anywhere] wa-subtle"
          >{{ tok.text }}</code>
          <strong v-else-if="tok.type === 'strong'" class="font-semibold">{{ tok.text }}</strong>
          <em v-else-if="tok.type === 'em'" class="italic">{{ tok.text }}</em>
          <a
            v-else-if="tok.type === 'link'"
            :href="tok.href"
            target="_blank"
            rel="noopener noreferrer"
            class="font-medium underline underline-offset-2 hover:opacity-80"
            style="color: var(--wa-brand-text)"
          >{{ tok.label }}</a>
          <template v-else>{{ tok.text }}</template>
        </template>
      </p>
    </template>
  </div>
</template>
