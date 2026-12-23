import { createPinia, setActivePinia } from 'pinia';
import { mount } from '@vue/test-utils';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nextTick } from 'vue';
import * as userApi from '@/api/user';
import ChatStream from '@/components/ChatStream.vue';
import ProfileDialog from '@/components/ProfileDialog.vue';
import SessionStatsDock from '@/components/SessionStatsDock.vue';
import UserUsagePanel from '@/components/UserUsagePanel.vue';
import { useAuthStore } from '@/stores/auth';
import { useConversationStore } from '@/stores/conversation';
import { useTurnStore } from '@/stores/turn';
import type { SessionTelemetry, UserDailyUsage } from '@/types/conversation';
import type { UsagePayload } from '@/types/sse';
import {
  computeCacheHitPercent,
  computeContextMetrics,
  computeTps,
  formatCompactTokens,
  formatDurationZh,
  formatExactTokens,
  mergeLiveTelemetry,
} from '@/utils/telemetry';

describe('Telemetry formatters & DSH 3-screenshot golden cases', () => {
  it('matches DSH screenshot exact numbers, percentages, durations, and 3-segment widths', () => {
    // DSH Screenshot 2: 95,075 + 2,411,392 + 23,620 = 2,530,087 (2.5M tok, 96% hit)
    const uncached = 95_075;
    const cacheRead = 2_411_392;
    const output = 23_620;
    const total = uncached + cacheRead + output;

    expect(total).toBe(2_530_087);
    expect(formatCompactTokens(total)).toBe('2.5M');
    expect(formatExactTokens(total)).toBe('2,530,087 tok');
    expect(computeCacheHitPercent(cacheRead, uncached + cacheRead)).toBe(96);

    // DSH Screenshot 1: ~90.4K / 1M -> 9%, system ~8.7K, tools ~9.9K, messages ~71.7K
    expect(formatCompactTokens(90_400)).toBe('90.4K');
    expect(formatCompactTokens(1_000_000)).toBe('1M');
    expect(formatCompactTokens(8_700)).toBe('8.7K');
    expect(formatCompactTokens(9_900)).toBe('9.9K');
    expect(formatCompactTokens(71_700)).toBe('71.7K');
    expect(formatCompactTokens(628)).toBe('628');

    const ctx = computeContextMetrics({
      usedTokens: 90_400,
      contextWindow: 1_000_000,
      breakdown: { systemTokens: 8_700, toolsTokens: 9_900, messageTokens: 71_700 },
    });
    expect(ctx).not.toBeNull();
    expect(ctx!.percent).toBe(9);
    expect(ctx!.segments).toHaveLength(3);
    const totalWidth = ctx!.segments.reduce((acc, s) => acc + s.widthPercent, 0);
    expect(totalWidth).toBeCloseTo(9.04, 2);

    // Filters zero-width segments to avoid CSS hairline artifacts
    const partialCtx = computeContextMetrics({
      usedTokens: 50_000,
      contextWindow: 100_000,
      breakdown: { systemTokens: 10_000, toolsTokens: 0, messageTokens: 40_000 },
    });
    expect(partialCtx!.segments.map((s) => s.key)).toEqual(['system', 'messages']);

    // DSH Screenshot 3 durations & TPS
    expect(formatDurationZh(587_000)).toBe('9 分 47 秒');
    expect(formatDurationZh(15_600)).toBe('15.6 秒');
    expect(formatDurationZh(7_200)).toBe('7.2 秒');
    expect(formatDurationZh(450)).toBe('450 ms');
    expect(computeTps(23_620, 291_605)).toBe(81);
  });

  it('merges live streaming usage onto session baseline without double counting on turn_end', () => {
    const baseline: SessionTelemetry = {
      turns: 2,
      steps: 10,
      llmMs: 120_000,
      toolMs: 10_000,
      ttftMs: 20_000,
      ttftSteps: 10,
      decodeMs: 100_000,
      decodeTokens: 8_000,
      totalTokens: 1_000_000,
      uncachedInputTokens: 40_000,
      cacheReadTokens: 950_000,
      cacheWriteTokens: 0,
      outputTokens: 10_000,
      reasoningTokens: 1_000,
      context: {
        usedTokens: 50_000,
        contextWindow: 1_000_000,
        breakdown: { systemTokens: 8_000, toolsTokens: 9_000, messageTokens: 33_000 },
      },
    };
    const streaming: UsagePayload = {
      promptTokens: 60_000,
      completionTokens: 2_000,
      cachedTokens: 55_000,
      cacheCreationTokens: 0,
      reasoningTokens: 500,
      elapsedMs: 6_000,
      turnStats: {
        steps: 2,
        llmMs: 4_000,
        toolMs: 1_500,
        ttftMs: 1_000,
        ttftSteps: 2,
        decodeMs: 3_000,
        decodeTokens: 2_000,
      },
      context: {
        usedTokens: 90_400,
        contextWindow: 1_000_000,
        breakdown: { systemTokens: 8_700, toolsTokens: 9_900, messageTokens: 71_700 },
      },
    };

    const merged = mergeLiveTelemetry(baseline, streaming)!;
    expect(merged.turns).toBe(3);
    expect(merged.steps).toBe(12);
    expect(merged.totalTokens).toBe(1_062_000);
    expect(merged.uncachedInputTokens).toBe(45_000);
    expect(merged.cacheReadTokens).toBe(1_005_000);
    expect(merged.outputTokens).toBe(12_000);
    expect(merged.context?.usedTokens).toBe(90_400);
  });
});

describe('SessionStatsDock component (3 pills + 3 mutually exclusive popovers)', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  it('shows default hint when empty and renders DSH 3 pills & popovers with mutual exclusion', async () => {
    const convStore = useConversationStore();
    const wrapper = mount(SessionStatsDock);

    expect(wrapper.find('[data-testid="composer-default-hint"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="session-stats-dock"]').exists()).toBe(false);

    convStore.sessionTelemetry = {
      turns: 2,
      steps: 45,
      llmMs: 587_000,
      toolMs: 15_600,
      ttftMs: 324_000,
      ttftSteps: 45,
      decodeMs: 291_605,
      decodeTokens: 23_620,
      totalTokens: 2_530_087,
      uncachedInputTokens: 95_075,
      cacheReadTokens: 2_411_392,
      cacheWriteTokens: 0,
      outputTokens: 23_620,
      reasoningTokens: 0,
      context: {
        usedTokens: 90_400,
        contextWindow: 1_000_000,
        breakdown: { systemTokens: 8_700, toolsTokens: 9_900, messageTokens: 71_700 },
      },
    };
    await nextTick();

    expect(wrapper.find('[data-testid="session-stats-dock"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="stats-pill-activity"]').text()).toContain('2 轮 45 步');
    expect(wrapper.find('[data-testid="stats-pill-activity"]').text()).toContain('81 tok/s');
    expect(wrapper.find('[data-testid="stats-pill-usage"]').text()).toContain('2.5M tok');
    expect(wrapper.find('[data-testid="stats-pill-usage"]').text()).toContain('缓存命中 96%');
    expect(wrapper.find('[data-testid="stats-pill-context"]').text()).toContain('9%');

    // Open Activity popover
    await wrapper.find('[data-testid="stats-pill-activity"]').trigger('click');
    expect(wrapper.find('[data-testid="stats-popover-activity"]').attributes('data-open')).toBe('true');
    expect(wrapper.find('[data-testid="stats-activity-row-llm"]').text()).toContain('9 分 47 秒');
    expect(wrapper.find('[data-testid="stats-activity-row-tool"]').text()).toContain('15.6 秒');
    expect(wrapper.find('[data-testid="stats-activity-row-ttft"]').text()).toContain('7.2 秒');
    expect(wrapper.find('[data-testid="stats-activity-row-tps"]').text()).toContain('81 tok/s');

    // Switch to Usage popover (mutually exclusive)
    await wrapper.find('[data-testid="stats-pill-usage"]').trigger('click');
    expect(wrapper.find('[data-testid="stats-popover-activity"]').attributes('data-open')).toBe('false');
    expect(wrapper.find('[data-testid="stats-popover-usage"]').attributes('data-open')).toBe('true');
    expect(wrapper.find('[data-testid="stats-usage-total"]').text()).toBe('2,530,087 tok');
    expect(wrapper.find('[data-testid="stats-usage-cache-hit"]').text()).toContain('96%');
    expect(wrapper.find('[data-testid="stats-usage-uncached"]').text()).toContain('95,075 tok');
    expect(wrapper.find('[data-testid="stats-usage-cache-read"]').text()).toContain('2,411,392 tok');
    expect(wrapper.find('[data-testid="stats-usage-cache-write"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="stats-usage-output"]').text()).toContain('23,620 tok');

    // Switch to Context popover (strictly 3 breakdown rows)
    await wrapper.find('[data-testid="stats-pill-context"]').trigger('click');
    expect(wrapper.find('[data-testid="stats-popover-usage"]').attributes('data-open')).toBe('false');
    expect(wrapper.find('[data-testid="stats-popover-context"]').attributes('data-open')).toBe('true');
    expect(wrapper.find('[data-testid="stats-context-percent-title"]').text()).toBe('上下文已用 9%');
    expect(wrapper.find('[data-testid="stats-context-ratio"]').text()).toContain('~90.4K / 1M');
    expect(wrapper.find('[data-testid="stats-context-row-system"]').text()).toContain('~8.7K');
    expect(wrapper.find('[data-testid="stats-context-row-tools"]').text()).toContain('~9.9K');
    expect(wrapper.find('[data-testid="stats-context-row-messages"]').text()).toContain('~71.7K');

    // Show cacheWrite row only when > 0
    convStore.sessionTelemetry.cacheWriteTokens = 1_234;
    await nextTick();
    expect(wrapper.find('[data-testid="stats-usage-cache-write"]').text()).toContain('1,234 tok');

    // TurnStore turn_end merges streamingUsage into conversationStore seamlessly
    const turnStore = useTurnStore();
    turnStore.activeConversationId = 1;
    turnStore.activeTurnId = 99;
    turnStore.streamingBlocks = [{ type: 'text', source: 'main', text: 'done' }];
    turnStore.handleFrame({
      id: '1',
      seq: 1,
      type: 'usage',
      data: {
        promptTokens: 10_000,
        completionTokens: 500,
        cachedTokens: 8_000,
        cacheCreationTokens: 0,
        reasoningTokens: 100,
        elapsedMs: 2_000,
        turnStats: {
          steps: 1,
          llmMs: 1_800,
          toolMs: 0,
          ttftMs: 400,
          ttftSteps: 1,
          decodeMs: 1_400,
          decodeTokens: 500,
        },
        context: {
          usedTokens: 10_000,
          contextWindow: 1_000_000,
          breakdown: { systemTokens: 2_000, toolsTokens: 2_000, messageTokens: 6_000 },
        },
      },
    });
    turnStore.handleFrame({
      id: '2',
      seq: 2,
      type: 'turn_end',
      data: { messageId: 501, finishReason: 'stop' },
    });
    await nextTick();
    expect(turnStore.streamingUsage).toBeNull();
    expect(convStore.sessionTelemetry?.turns).toBe(3);
    expect(convStore.sessionTelemetry?.steps).toBe(46);
    expect(convStore.sessionTelemetry?.totalTokens).toBe(2_540_587);
  });
});

describe('ChatStream per-turn clickable usage popover', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  it('assigns unique anchors per message, opens detailed usage breakdown, and closes on scroll', async () => {
    const convStore = useConversationStore();
    convStore.messages = [
      {
        id: 101,
        conversationId: 1,
        turnId: 11,
        role: 'assistant',
        blocks: [{ type: 'text', source: 'main', text: '第一条回复' }],
        finishReason: 'stop',
        usage: {
          promptTokens: 10_000,
          completionTokens: 800,
          cachedTokens: 8_500,
          cacheCreationTokens: 500,
          reasoningTokens: 200,
          elapsedMs: 3_200,
          stepCount: 2,
        },
        createdAt: '2026-12-23T08:00:00Z',
      },
      {
        id: 102,
        conversationId: 1,
        turnId: 12,
        role: 'assistant',
        blocks: [{ type: 'text', source: 'main', text: '第二条回复' }],
        finishReason: 'stop',
        usage: {
          promptTokens: 20_000,
          completionTokens: 1_000,
          cachedTokens: 19_000,
          cacheCreationTokens: 0,
          reasoningTokens: 0,
          elapsedMs: 1_500,
          stepCount: 1,
        },
        createdAt: '2026-12-23T08:01:00Z',
      },
    ];

    const wrapper = mount(ChatStream);
    const triggers = wrapper.findAll('[data-testid="turn-usage-trigger"]');
    const popovers = wrapper.findAll('[data-testid="turn-usage-popover"]');
    expect(triggers).toHaveLength(2);
    expect(triggers[0].attributes('aria-controls')).toBe('turn-usage-popover-msg-101');
    expect(triggers[1].attributes('aria-controls')).toBe('turn-usage-popover-msg-102');
    expect(triggers[0].text()).toContain('用量 10.8K tok');
    expect(triggers[1].text()).toContain('用量 21K tok');

    await triggers[0].trigger('click');
    expect(popovers[0].attributes('data-open')).toBe('true');
    expect(popovers[0].find('[data-testid="turn-usage-total"]').text()).toBe('10,800 tok');
    expect(popovers[0].find('[data-testid="turn-usage-cache-hit"]').text()).toContain('85%');
    expect(popovers[0].find('[data-testid="turn-usage-uncached"]').text()).toContain('1,000 tok');
    expect(popovers[0].find('[data-testid="turn-usage-cache-read"]').text()).toContain('8,500 tok');
    expect(popovers[0].find('[data-testid="turn-usage-cache-write"]').text()).toContain('500 tok');
    expect(popovers[0].find('[data-testid="turn-usage-output"]').text()).toContain('800 tok');
    expect(popovers[0].find('[data-testid="turn-usage-reasoning"]').text()).toContain('200 tok');

    // Scrolling the stream container auto-closes open per-turn popovers
    await wrapper.find('[data-testid="chat-stream"]').trigger('scroll');
    await nextTick();
    expect(popovers[0].attributes('data-open')).toBe('false');
  });
});

describe('UserUsagePanel & ProfileDialog usage tab', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('lazy-loads daily usage on tab switch, switches 7/14/30d ranges, and renders empty state', async () => {
    const sample14d: UserDailyUsage = {
      days: 14,
      today: {
        totalTokens: 120_000,
        uncachedInputTokens: 10_000,
        cacheReadTokens: 105_000,
        cacheWriteTokens: 0,
        outputTokens: 5_000,
        reasoningTokens: 1_000,
        turnCount: 3,
        stepCount: 9,
      },
      summary: {
        totalTokens: 2_530_087,
        uncachedInputTokens: 95_075,
        cacheReadTokens: 2_411_392,
        cacheWriteTokens: 0,
        outputTokens: 23_620,
        reasoningTokens: 3_000,
        turnCount: 15,
        stepCount: 45,
      },
      daily: [
        {
          date: '2026-12-22',
          totalTokens: 2_410_087,
          uncachedInputTokens: 85_075,
          cacheReadTokens: 2_306_392,
          cacheWriteTokens: 0,
          outputTokens: 18_620,
          reasoningTokens: 2_000,
          turnCount: 12,
          stepCount: 36,
        },
        {
          date: '2026-12-23',
          totalTokens: 120_000,
          uncachedInputTokens: 10_000,
          cacheReadTokens: 105_000,
          cacheWriteTokens: 0,
          outputTokens: 5_000,
          reasoningTokens: 1_000,
          turnCount: 3,
          stepCount: 9,
        },
      ],
    };
    const empty7d: UserDailyUsage = {
      days: 7,
      today: {
        totalTokens: 0,
        uncachedInputTokens: 0,
        cacheReadTokens: 0,
        cacheWriteTokens: 0,
        outputTokens: 0,
        reasoningTokens: 0,
        turnCount: 0,
        stepCount: 0,
      },
      summary: {
        totalTokens: 0,
        uncachedInputTokens: 0,
        cacheReadTokens: 0,
        cacheWriteTokens: 0,
        outputTokens: 0,
        reasoningTokens: 0,
        turnCount: 0,
        stepCount: 0,
      },
      daily: [
        {
          date: '2026-12-23',
          totalTokens: 0,
          uncachedInputTokens: 0,
          cacheReadTokens: 0,
          cacheWriteTokens: 0,
          outputTokens: 0,
          reasoningTokens: 0,
          turnCount: 0,
          stepCount: 0,
        },
      ],
    };

    const spy = vi
      .spyOn(userApi, 'fetchUserDailyUsage')
      .mockResolvedValueOnce(sample14d)
      .mockResolvedValueOnce(empty7d);

    const authStore = useAuthStore();
    authStore.user = {
      id: 1,
      nickname: '测试用户',
      email: 'test@example.com',
      avatarUrl: null,
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    };

    const dialog = mount(ProfileDialog, {
      props: { open: true, initialTab: 'profile' },
      global: { stubs: { Teleport: true } },
    });

    // Not loaded yet while on profile tab
    expect(spy).not.toHaveBeenCalled();

    // Switch to 4th tab '用量统计'
    await dialog.find('[data-testid="profile-tab-usage"]').trigger('click');
    await nextTick();
    await vi.waitFor(() => expect(spy).toHaveBeenCalledWith(14));
    await nextTick();

    expect(dialog.find('[data-testid="usage-card-today"]').text()).toContain('120K tok');
    expect(dialog.find('[data-testid="usage-card-total"]').text()).toContain('2.5M tok');
    expect(dialog.find('[data-testid="usage-card-cache"]').text()).toContain('96%');
    expect(dialog.find('[data-testid="usage-card-activity"]').text()).toContain('15 轮');
    expect(dialog.find('[data-testid="usage-daily-chart"]').exists()).toBe(true);
    expect(dialog.find('[data-testid="usage-daily-row-2026-12-23"]').exists()).toBe(true);

    // Switch to 7-day empty response
    await dialog.find('[data-testid="usage-range-7"]').trigger('click');
    await vi.waitFor(() => expect(spy).toHaveBeenCalledWith(7));
    await nextTick();

    expect(dialog.find('[data-testid="usage-empty-state"]').exists()).toBe(true);
    expect(dialog.find('[data-testid="usage-empty-state"]').text()).toContain('近 7 天暂无用量记录');

    // Direct UserUsagePanel mount check
    const panel = mount(UserUsagePanel, { props: { active: false } });
    expect(panel.find('[data-testid="user-usage-panel"]').exists()).toBe(true);
  });
});
