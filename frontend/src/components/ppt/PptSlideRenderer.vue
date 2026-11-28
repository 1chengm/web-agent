<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { Image as ImageIcon } from 'lucide-vue-next';
import type { PptBlock, PptSlide, PptTheme, RectPt } from '@/types/ppt';
import {
  SLIDE_HEIGHT_PT,
  SLIDE_WIDTH_PT,
  solveFallbackLayout,
  solveFlexLayout,
} from '@/utils/pptFlexSolver';
import PptChartSvg from './PptChartSvg.vue';

const props = withDefaults(
  defineProps<{
    slide: PptSlide;
    theme: PptTheme;
    totalSlides?: number;
    compact?: boolean;
  }>(),
  {
    totalSlides: 0,
    compact: false,
  },
);

const hostRef = ref<HTMLElement | null>(null);
const scale = ref(props.compact ? 0.2 : 0.72);
let resizeObserver: ResizeObserver | null = null;

function updateScale(): void {
  const el = hostRef.value;
  if (!el) return;
  const width = el.clientWidth;
  if (width > 0) {
    scale.value = width / SLIDE_WIDTH_PT;
  }
}

onMounted(() => {
  updateScale();
  if (typeof ResizeObserver !== 'undefined' && hostRef.value) {
    resizeObserver = new ResizeObserver(() => updateScale());
    resizeObserver.observe(hostRef.value);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  resizeObserver = null;
});

const layoutRects = computed<Record<string, RectPt>>(() => {
  const solved = solveFlexLayout(props.slide.layoutTree);
  if (Object.keys(solved).length > 0) {
    return solved;
  }
  return solveFallbackLayout(props.slide.blocks.map((b) => b.id));
});

const renderedBlocks = computed<Array<{ block: PptBlock; rect: RectPt }>>(() => {
  const rects = layoutRects.value;
  const missingIds = props.slide.blocks
    .filter((b) => !rects[b.id])
    .map((b) => b.id);
  const fallbackRects = missingIds.length > 0 ? solveFallbackLayout(missingIds) : {};

  return props.slide.blocks.map((block) => ({
    block,
    rect: rects[block.id] ?? fallbackRects[block.id] ?? { x: 48, y: 104, width: 864, height: 396 },
  }));
});

function blockBoxStyle(rect: RectPt, block: PptBlock): Record<string, string> {
  const isAccent = block.emphasis === 'accent';
  return {
    left: `${rect.x}px`,
    top: `${rect.y}px`,
    width: `${rect.width}px`,
    height: `${rect.height}px`,
    backgroundColor: isAccent ? props.theme.accentSoftColor : props.theme.surfaceColor,
    borderColor: isAccent ? props.theme.accentColor : props.theme.borderColor,
    borderRadius: `${props.theme.borderRadiusPt ?? 8}px`,
    color: props.theme.textColor,
  };
}
</script>

<template>
  <div
    ref="hostRef"
    data-testid="ppt-slide-renderer"
    class="relative w-full overflow-hidden select-none"
    style="aspect-ratio: 16 / 9"
  >
    <div
      class="absolute top-0 left-0 overflow-hidden"
      :style="{
        width: `${SLIDE_WIDTH_PT}px`,
        height: `${SLIDE_HEIGHT_PT}px`,
        transform: `scale(${scale})`,
        transformOrigin: 'top left',
        backgroundColor: theme.bgColor,
        color: theme.textColor,
        fontFamily: theme.bodyFont,
      }"
    >
      <!-- Top Editorial Accent Band -->
      <div
        class="absolute top-0 left-0 h-[5px]"
        :style="{ width: '160px', backgroundColor: theme.accentColor }"
      />

      <!-- Subtle Ambient Geometric Glow -->
      <div
        class="pointer-events-none absolute -top-24 -right-24 h-72 w-72 rounded-full opacity-35"
        :style="{
          background: `radial-gradient(circle, ${theme.accentSoftColor} 0%, transparent 72%)`,
        }"
      />

      <!-- Slide Header Area (y: 0..92pt, above SAFE_CONTENT_BOX y=104) -->
      <header
        class="absolute flex items-end justify-between border-b pb-3"
        :style="{
          left: '48px',
          top: '24px',
          width: '864px',
          height: '64px',
          borderColor: theme.borderColor,
        }"
      >
        <div class="min-w-0 pr-4">
          <h2
            class="truncate text-[26px] leading-tight font-semibold tracking-tight"
            :style="{ fontFamily: theme.titleFont, color: theme.textColor }"
          >
            {{ slide.title }}
          </h2>
          <p
            v-if="slide.subtitle"
            class="mt-0.5 truncate text-[12px]"
            :style="{ color: theme.mutedColor }"
          >
            {{ slide.subtitle }}
          </p>
        </div>

        <span
          class="shrink-0 font-mono text-[12px] font-medium"
          :style="{ color: theme.mutedColor }"
        >
          {{ String(slide.pageIndex).padStart(2, '0')
          }}{{ totalSlides > 0 ? ` / ${String(totalSlides).padStart(2, '0')}` : '' }}
        </span>
      </header>

      <!-- Pending Slide Skeleton -->
      <div
        v-if="slide.status === 'PENDING' && slide.blocks.length === 0"
        class="absolute flex flex-col items-center justify-center gap-3 rounded-xl border border-dashed"
        :style="{
          left: '48px',
          top: '104px',
          width: '864px',
          height: '396px',
          borderColor: theme.borderColor,
          backgroundColor: theme.surfaceColor,
        }"
      >
        <div
          class="h-4 w-48 animate-pulse rounded"
          :style="{ backgroundColor: theme.borderColor }"
        />
        <div
          class="h-3 w-72 animate-pulse rounded"
          :style="{ backgroundColor: theme.borderColor }"
        />
        <span class="text-[13px]" :style="{ color: theme.mutedColor }">
          正在生成第 {{ slide.pageIndex }} 页内容…
        </span>
      </div>

      <!-- Solved Flex Semantic Blocks -->
      <div
        v-for="{ block, rect } in renderedBlocks"
        :key="block.id"
        :data-wa-block-id="block.id"
        :data-wa-page-index="slide.pageIndex"
        :data-block-type="block.type"
        class="absolute flex flex-col overflow-hidden border p-4"
        :style="blockBoxStyle(rect, block)"
      >
        <!-- Optional Block Title -->
        <div
          v-if="block.title && block.type !== 'chart'"
          class="mb-2 shrink-0 truncate text-[16px] font-semibold"
          :style="{ fontFamily: theme.titleFont, color: theme.textColor }"
        >
          {{ block.title }}
        </div>

        <!-- BULLETS / TIMELINE -->
        <ul
          v-if="(block.type === 'bullets' || block.type === 'timeline') && block.items?.length"
          class="flex min-h-0 flex-1 flex-col justify-start gap-2.5 overflow-hidden text-[14.5px] leading-relaxed"
          :style="{ color: theme.textSoftColor }"
        >
          <li
            v-for="(item, idx) in block.items"
            :key="`${block.id}-item-${idx}`"
            class="flex items-start gap-2.5"
          >
            <span
              class="mt-1.5 inline-flex shrink-0 items-center justify-center text-[10px] font-bold"
              :class="block.type === 'timeline' ? 'h-4.5 w-4.5 rounded-full text-white' : 'h-2 w-2 rounded-full'"
              :style="{ backgroundColor: theme.accentColor }"
            >
              <template v-if="block.type === 'timeline'">{{ idx + 1 }}</template>
            </span>
            <span class="min-w-0 break-words">{{ item }}</span>
          </li>
        </ul>

        <!-- KPI -->
        <div
          v-else-if="block.type === 'kpi'"
          class="flex min-h-0 flex-1 items-center justify-around gap-4"
        >
          <template v-if="block.kpis && block.kpis.length > 0">
            <div
              v-for="(kpi, kIdx) in block.kpis"
              :key="`${block.id}-kpi-${kIdx}`"
              class="flex min-w-0 flex-1 flex-col items-center justify-center text-center"
            >
              <div
                class="text-[38px] leading-none font-bold tracking-tight"
                :style="{ fontFamily: theme.titleFont, color: theme.accentColor }"
              >
                {{ kpi.value }}
              </div>
              <div class="mt-2 text-[14px] font-semibold" :style="{ color: theme.textColor }">
                {{ kpi.label }}
              </div>
              <div v-if="kpi.note" class="mt-1 text-[11.5px]" :style="{ color: theme.mutedColor }">
                {{ kpi.note }}
              </div>
            </div>
          </template>
          <div v-else class="flex flex-col items-center justify-center text-center">
            <div
              class="text-[44px] leading-none font-bold tracking-tight"
              :style="{ fontFamily: theme.titleFont, color: theme.accentColor }"
            >
              {{ block.kpiValue || block.text || '--' }}
            </div>
            <div v-if="block.kpiLabel" class="mt-2 text-[14px] font-semibold" :style="{ color: theme.textColor }">
              {{ block.kpiLabel }}
            </div>
            <div v-if="block.kpiNote" class="mt-1 text-[12px]" :style="{ color: theme.mutedColor }">
              {{ block.kpiNote }}
            </div>
          </div>
        </div>

        <!-- TABLE -->
        <div
          v-else-if="block.type === 'table' && (block.headers?.length || block.rows?.length)"
          class="min-h-0 flex-1 overflow-hidden"
        >
          <table class="w-full border-collapse text-left text-[12.5px]">
            <thead v-if="block.headers?.length">
              <tr :style="{ backgroundColor: theme.accentSoftColor }">
                <th
                  v-for="(hdr, hIdx) in block.headers"
                  :key="`${block.id}-h-${hIdx}`"
                  class="border px-2.5 py-2 font-semibold"
                  :style="{ borderColor: theme.borderColor, color: theme.textColor }"
                >
                  {{ hdr }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, rIdx) in block.rows ?? []" :key="`${block.id}-r-${rIdx}`">
                <td
                  v-for="(cell, cIdx) in row"
                  :key="`${block.id}-c-${rIdx}-${cIdx}`"
                  class="border px-2.5 py-1.5"
                  :style="{ borderColor: theme.borderColor, color: theme.textSoftColor }"
                >
                  {{ cell }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <!-- CHART -->
        <PptChartSvg
          v-else-if="block.type === 'chart' && block.chart"
          :chart="block.chart"
          :theme="theme"
        />

        <!-- IMAGE / VECTOR PLACEHOLDER -->
        <div
          v-else-if="block.type === 'image'"
          class="flex min-h-0 flex-1 flex-col items-center justify-center rounded-lg border border-dashed p-4 text-center"
          :style="{
            borderColor: theme.accentColor,
            backgroundColor: theme.accentSoftColor,
          }"
        >
          <img
            v-if="block.imageUrl"
            :src="block.imageUrl"
            :alt="block.caption || block.imagePrompt || '幻灯片配图'"
            class="h-full w-full rounded object-cover"
          />
          <template v-else>
            <ImageIcon class="mb-2 h-8 w-8 opacity-75" :style="{ color: theme.accentColor }" />
            <p class="max-w-[85%] text-[13px] font-medium" :style="{ color: theme.textColor }">
              {{ block.caption || '视觉配图示意' }}
            </p>
            <p
              v-if="block.imagePrompt"
              class="mt-1 line-clamp-3 max-w-[85%] text-[11.5px]"
              :style="{ color: theme.mutedColor }"
            >
              {{ block.imagePrompt }}
            </p>
          </template>
        </div>

        <!-- QUOTE / CALLOUT -->
        <blockquote
          v-else-if="block.type === 'quote' || block.type === 'callout'"
          class="flex min-h-0 flex-1 flex-col justify-center border-l-4 pl-4"
          :class="block.type === 'quote' ? 'italic' : ''"
          :style="{ borderColor: theme.accentColor, color: theme.textColor }"
        >
          <p class="text-[17px] leading-relaxed" :style="{ fontFamily: theme.titleFont }">
            {{ block.type === 'quote' ? `“${block.text ?? ''}”` : block.text }}
          </p>
          <footer v-if="block.caption" class="mt-2 text-[12px] not-italic" :style="{ color: theme.mutedColor }">
            — {{ block.caption }}
          </footer>
        </blockquote>

        <!-- DEFAULT TEXT -->
        <div
          v-else
          class="min-h-0 flex-1 overflow-hidden text-[15px] leading-relaxed whitespace-pre-wrap break-words"
          :style="{
            color: theme.textSoftColor,
            textAlign: block.align ?? 'left',
            fontSize: block.fontSizePt ? `${block.fontSizePt}px` : undefined,
          }"
        >
          {{ block.text || (block.items ? block.items.join('\n') : '') }}
        </div>
      </div>

      <!-- Subtle Footer Line -->
      <footer
        class="absolute flex items-center justify-between text-[10px]"
        :style="{
          left: '48px',
          bottom: '12px',
          width: '864px',
          color: theme.mutedColor,
        }"
      >
        <span>Epsilon Presentation Studio</span>
        <span v-if="slide.status === 'FALLBACK'">已启用安全精简版式</span>
      </footer>
    </div>
  </div>
</template>
