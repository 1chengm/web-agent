<script setup lang="ts">
import { computed } from 'vue';
import type { PptChartData, PptTheme } from '@/types/ppt';

const props = defineProps<{
  chart: PptChartData;
  theme: PptTheme;
}>();

const VIEW_W = 420;
const VIEW_H = 250;

const palette = computed(() =>
  props.theme.chartColors.length > 0
    ? props.theme.chartColors
    : ['#183153', '#0D6E76', '#EAB028', '#B53E24', '#4B6B8A'],
);

const categories = computed(() =>
  props.chart.categories.length > 0
    ? props.chart.categories
    : (props.chart.series[0]?.values ?? []).map((_, idx) => `项 ${idx + 1}`),
);

const seriesList = computed(() =>
  props.chart.series.length > 0 ? props.chart.series : [{ name: '数值', values: [] }],
);

const maxVal = computed(() => {
  let max = 0;
  for (const s of seriesList.value) {
    for (const v of s.values) {
      if (Number.isFinite(v) && v > max) max = v;
    }
  }
  return max > 0 ? max : 100;
});

function seriesColor(idx: number, custom?: string): string {
  if (custom) return custom;
  return palette.value[idx % palette.value.length];
}

function formatNum(val: number): string {
  if (!Number.isFinite(val)) return '0';
  if (Math.abs(val) >= 10000) return `${(val / 10000).toFixed(1)}w`;
  if (Number.isInteger(val)) return String(val);
  return val.toFixed(1);
}

// Column chart geometry
const colPlot = { left: 46, right: 16, top: 24, bottom: 42 };
const colPlotW = VIEW_W - colPlot.left - colPlot.right;
const colPlotH = VIEW_H - colPlot.top - colPlot.bottom;

const columnBars = computed(() => {
  const catCount = Math.max(1, categories.value.length);
  const serCount = Math.max(1, seriesList.value.length);
  const groupW = colPlotW / catCount;
  const barGap = 4;
  const usableGroupW = groupW * 0.72;
  const barW = Math.max(8, (usableGroupW - barGap * (serCount - 1)) / serCount);
  const items: Array<{
    key: string;
    x: number;
    y: number;
    w: number;
    h: number;
    color: string;
    value: number;
  }> = [];

  for (let c = 0; c < catCount; c += 1) {
    const groupStart = colPlot.left + c * groupW + (groupW - usableGroupW) / 2;
    for (let s = 0; s < serCount; s += 1) {
      const val = Math.max(0, seriesList.value[s]?.values[c] ?? 0);
      const h = (val / maxVal.value) * colPlotH;
      const x = groupStart + s * (barW + barGap);
      const y = colPlot.top + (colPlotH - h);
      items.push({
        key: `col-${c}-${s}`,
        x,
        y,
        w: barW,
        h: Math.max(2, h),
        color: seriesColor(s, seriesList.value[s]?.color),
        value: val,
      });
    }
  }
  return items;
});

// Horizontal bar chart geometry
const barPlot = { left: 96, right: 44, top: 20, bottom: 20 };
const barPlotW = VIEW_W - barPlot.left - barPlot.right;
const barPlotH = VIEW_H - barPlot.top - barPlot.bottom;

const horizontalBars = computed(() => {
  const catCount = Math.max(1, categories.value.length);
  const rowH = barPlotH / catCount;
  const barH = Math.min(22, rowH * 0.56);
  const firstSeries = seriesList.value[0]?.values ?? [];

  return categories.value.map((label, idx) => {
    const val = Math.max(0, firstSeries[idx] ?? 0);
    const w = Math.max(4, (val / maxVal.value) * barPlotW);
    const y = barPlot.top + idx * rowH + (rowH - barH) / 2;
    return {
      key: `bar-${idx}`,
      label,
      val,
      x: barPlot.left,
      y,
      w,
      h: barH,
      labelY: y + barH / 2 + 4,
      color: seriesColor(idx),
    };
  });
});

// Line chart geometry
const lineSeriesData = computed(() => {
  const catCount = Math.max(1, categories.value.length);
  const stepX = catCount > 1 ? colPlotW / (catCount - 1) : 0;

  return seriesList.value.map((s, sIdx) => {
    const points = categories.value.map((_, cIdx) => {
      const val = Math.max(0, s.values[cIdx] ?? 0);
      const x = catCount > 1 ? colPlot.left + cIdx * stepX : colPlot.left + colPlotW / 2;
      const y = colPlot.top + colPlotH - (val / maxVal.value) * colPlotH;
      return { x, y, val };
    });
    const polyline = points.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ');
    const areaPath =
      points.length > 1
        ? `M ${points[0].x.toFixed(1)} ${(colPlot.top + colPlotH).toFixed(1)} ` +
          points.map((p) => `L ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ') +
          ` L ${points[points.length - 1].x.toFixed(1)} ${(colPlot.top + colPlotH).toFixed(1)} Z`
        : '';
    return {
      key: `line-${sIdx}`,
      name: s.name ?? `系列 ${sIdx + 1}`,
      color: seriesColor(sIdx, s.color),
      points,
      polyline,
      areaPath,
    };
  });
});

// Pie / Donut chart geometry
const pieSlices = computed(() => {
  const values = seriesList.value[0]?.values ?? [];
  const total = values.reduce((acc, v) => acc + Math.max(0, v), 0) || 1;
  const cx = 135;
  const cy = 128;
  const outerR = 82;
  const innerR = 44;

  let currentAngle = -Math.PI / 2;
  return categories.value.map((label, idx) => {
    const val = Math.max(0, values[idx] ?? 0);
    const ratio = val / total;
    const sweep = Math.min(Math.PI * 1.999, ratio * Math.PI * 2);
    const startAngle = currentAngle;
    const endAngle = currentAngle + sweep;
    currentAngle = endAngle;

    const x1 = cx + outerR * Math.cos(startAngle);
    const y1 = cy + outerR * Math.sin(startAngle);
    const x2 = cx + outerR * Math.cos(endAngle);
    const y2 = cy + outerR * Math.sin(endAngle);
    const ix1 = cx + innerR * Math.cos(endAngle);
    const iy1 = cy + innerR * Math.sin(endAngle);
    const ix2 = cx + innerR * Math.cos(startAngle);
    const iy2 = cy + innerR * Math.sin(startAngle);
    const largeArc = sweep > Math.PI ? 1 : 0;

    const path = [
      `M ${x1.toFixed(2)} ${y1.toFixed(2)}`,
      `A ${outerR} ${outerR} 0 ${largeArc} 1 ${x2.toFixed(2)} ${y2.toFixed(2)}`,
      `L ${ix1.toFixed(2)} ${iy1.toFixed(2)}`,
      `A ${innerR} ${innerR} 0 ${largeArc} 0 ${ix2.toFixed(2)} ${iy2.toFixed(2)}`,
      'Z',
    ].join(' ');

    return {
      key: `pie-${idx}`,
      label,
      val,
      pct: Math.round(ratio * 100),
      color: seriesColor(idx),
      path,
    };
  });
});

const yTicks = computed(() => [0, 0.25, 0.5, 0.75, 1].map((t) => ({
  ratio: t,
  value: formatNum(maxVal.value * t),
  y: colPlot.top + colPlotH - t * colPlotH,
})));
</script>

<template>
  <div
    data-testid="ppt-chart-svg"
    :data-chart-type="chart.chartType"
    class="flex h-full w-full flex-col"
  >
    <div
      v-if="chart.title"
      class="mb-1 flex items-baseline justify-between gap-2 text-[13px] font-semibold"
      :style="{ color: theme.textColor }"
    >
      <span class="truncate">{{ chart.title }}</span>
      <span v-if="chart.unit" class="shrink-0 text-[10px] font-normal" :style="{ color: theme.mutedColor }">
        单位：{{ chart.unit }}
      </span>
    </div>

    <svg
      :viewBox="`0 0 ${VIEW_W} ${VIEW_H}`"
      class="min-h-0 w-full flex-1 overflow-visible"
      role="img"
      :aria-label="chart.title || `${chart.chartType} 图表`"
    >
      <!-- COLUMN CHART -->
      <template v-if="chart.chartType === 'column'">
        <g v-for="tick in yTicks" :key="`y-${tick.ratio}`">
          <line
            :x1="colPlot.left"
            :x2="VIEW_W - colPlot.right"
            :y1="tick.y"
            :y2="tick.y"
            :stroke="theme.borderColor"
            stroke-width="0.8"
            stroke-dasharray="3 3"
          />
          <text
            :x="colPlot.left - 8"
            :y="tick.y + 3.5"
            text-anchor="end"
            font-size="10"
            :fill="theme.mutedColor"
          >
            {{ tick.value }}
          </text>
        </g>

        <g v-for="bar in columnBars" :key="bar.key">
          <rect
            :x="bar.x"
            :y="bar.y"
            :width="bar.w"
            :height="bar.h"
            rx="3"
            :fill="bar.color"
          />
          <text
            :x="bar.x + bar.w / 2"
            :y="bar.y - 5"
            text-anchor="middle"
            font-size="9.5"
            font-weight="600"
            :fill="theme.textSoftColor"
          >
            {{ formatNum(bar.value) }}
          </text>
        </g>

        <text
          v-for="(cat, idx) in categories"
          :key="`x-${idx}`"
          :x="colPlot.left + (idx + 0.5) * (colPlotW / Math.max(1, categories.length))"
          :y="VIEW_H - 16"
          text-anchor="middle"
          font-size="10.5"
          :fill="theme.textSoftColor"
        >
          {{ cat.length > 8 ? `${cat.slice(0, 7)}…` : cat }}
        </text>
      </template>

      <!-- HORIZONTAL BAR CHART -->
      <template v-else-if="chart.chartType === 'bar'">
        <g v-for="row in horizontalBars" :key="row.key">
          <text
            :x="barPlot.left - 10"
            :y="row.labelY"
            text-anchor="end"
            font-size="10.5"
            :fill="theme.textSoftColor"
          >
            {{ row.label.length > 9 ? `${row.label.slice(0, 8)}…` : row.label }}
          </text>
          <rect
            :x="row.x"
            :y="row.y"
            :width="barPlotW"
            :height="row.h"
            rx="4"
            :fill="theme.borderColor"
            fill-opacity="0.35"
          />
          <rect
            :x="row.x"
            :y="row.y"
            :width="row.w"
            :height="row.h"
            rx="4"
            :fill="row.color"
          />
          <text
            :x="row.x + row.w + 6"
            :y="row.labelY"
            text-anchor="start"
            font-size="10"
            font-weight="600"
            :fill="theme.textColor"
          >
            {{ formatNum(row.val) }}
          </text>
        </g>
      </template>

      <!-- LINE CHART -->
      <template v-else-if="chart.chartType === 'line'">
        <g v-for="tick in yTicks" :key="`ly-${tick.ratio}`">
          <line
            :x1="colPlot.left"
            :x2="VIEW_W - colPlot.right"
            :y1="tick.y"
            :y2="tick.y"
            :stroke="theme.borderColor"
            stroke-width="0.8"
            stroke-dasharray="3 3"
          />
          <text
            :x="colPlot.left - 8"
            :y="tick.y + 3.5"
            text-anchor="end"
            font-size="10"
            :fill="theme.mutedColor"
          >
            {{ tick.value }}
          </text>
        </g>

        <g v-for="ser in lineSeriesData" :key="ser.key">
          <path
            v-if="ser.areaPath"
            :d="ser.areaPath"
            :fill="ser.color"
            fill-opacity="0.1"
          />
          <polyline
            v-if="ser.polyline"
            :points="ser.polyline"
            fill="none"
            :stroke="ser.color"
            stroke-width="2.5"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
          <g v-for="(pt, pIdx) in ser.points" :key="`${ser.key}-pt-${pIdx}`">
            <circle
              :cx="pt.x"
              :cy="pt.y"
              r="4"
              :fill="theme.surfaceColor"
              :stroke="ser.color"
              stroke-width="2.2"
            />
            <text
              :x="pt.x"
              :y="pt.y - 8"
              text-anchor="middle"
              font-size="9.5"
              font-weight="600"
              :fill="theme.textSoftColor"
            >
              {{ formatNum(pt.val) }}
            </text>
          </g>
        </g>

        <text
          v-for="(cat, idx) in categories"
          :key="`lx-${idx}`"
          :x="
            categories.length > 1
              ? colPlot.left + idx * (colPlotW / (categories.length - 1))
              : colPlot.left + colPlotW / 2
          "
          :y="VIEW_H - 16"
          text-anchor="middle"
          font-size="10.5"
          :fill="theme.textSoftColor"
        >
          {{ cat.length > 8 ? `${cat.slice(0, 7)}…` : cat }}
        </text>
      </template>

      <!-- PIE / DONUT CHART -->
      <template v-else>
        <g v-for="slice in pieSlices" :key="slice.key">
          <path
            :d="slice.path"
            :fill="slice.color"
            :stroke="theme.surfaceColor"
            stroke-width="1.5"
          />
        </g>

        <g transform="translate(245, 42)">
          <g
            v-for="(slice, idx) in pieSlices"
            :key="`leg-${slice.key}`"
            :transform="`translate(0, ${idx * 24})`"
          >
            <rect x="0" y="2" width="10" height="10" rx="2.5" :fill="slice.color" />
            <text x="16" y="11" font-size="11" :fill="theme.textColor">
              {{ slice.label.length > 8 ? `${slice.label.slice(0, 7)}…` : slice.label }}
            </text>
            <text x="155" y="11" text-anchor="end" font-size="10.5" font-weight="600" :fill="theme.mutedColor">
              {{ slice.pct }}%
            </text>
          </g>
        </g>
      </template>
    </svg>

    <!-- Multi-series legend for column/line -->
    <div
      v-if="(chart.chartType === 'column' || chart.chartType === 'line') && seriesList.length > 1"
      class="mt-1 flex flex-wrap items-center justify-center gap-3 text-[10px]"
      :style="{ color: theme.mutedColor }"
    >
      <span
        v-for="(ser, idx) in seriesList"
        :key="`sleg-${idx}`"
        class="inline-flex items-center gap-1"
      >
        <span
          class="inline-block h-2 w-2 rounded-xs"
          :style="{ backgroundColor: seriesColor(idx, ser.color) }"
        />
        <span>{{ ser.name || `系列 ${idx + 1}` }}</span>
      </span>
    </div>
  </div>
</template>
