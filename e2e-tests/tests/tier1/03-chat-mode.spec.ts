import { expect, test } from '../helpers/authFixtures.ts';
import { normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env, parseContainerIds, runOptionalHook } from '../helpers/env.ts';
import {
  assertValidSseContract,
  collectText,
  findArtifactUpdates,
  streamTurnEvents,
} from '../helpers/sseClient.ts';

test.describe('@tier1 Area 3: chat Mode, AgentModeRegistry & Zero-Docker Guarantee', () => {
  test('@tier1 chat-mode: AgentModeRegistry creates chat conversation with mode=chat and no siteId', async ({
    userA,
  }) => {
    const res = await userA.api.createConversation('chat', 'Pure Chat');
    expect([200, 201]).toContain(res.status);
    expect(res.data.mode).toBe('chat');
    expect(res.data.sessionId).toMatch(/^chat-\d+$/);
    expect(res.data.siteId ?? null).toBeNull();
  });

  test('@tier1 chat-mode: pure chat turn completes with assistant text and finishReason=stop', async ({
    userA,
  }) => {
    const convRes = await userA.api.createConversation('chat', 'Echo Chat');
    expect([200, 201]).toContain(convRes.status);

    const turnRes = await userA.api.submitTurn(
      convRes.data.id,
      'Reply with the exact word PINEAPPLE42 and nothing harmful.',
    );
    expect([200, 201, 202]).toContain(turnRes.status);

    const sse = await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);
    assertValidSseContract(sse.frames, 'chat');

    const turnEnd = sse.frames.at(-1)!;
    expect(turnEnd.data.finishReason).toBe('stop');
    expect(collectText(sse.frames).toUpperCase()).toContain('PINEAPPLE42');
    expect(findArtifactUpdates(sse.frames)).toHaveLength(0);
  });

  test('@tier1 chat-mode: chat mode strips build tools and spawns zero Docker containers', async ({
    userA,
  }) => {
    test.skip(!env.dockerCheckCmd, 'DOCKER_CHECK_CMD unset');

    const baselineSites = normalizeArrayPayload((await userA.api.listSites()).data).length;
    const beforeHook = await runOptionalHook(env.dockerCheckCmd);
    const baselineContainers = new Set(parseContainerIds(beforeHook.stdout));

    const convRes = await userA.api.createConversation('chat', 'No Docker Chat');
    const turnRes = await userA.api.submitTurn(
      convRes.data.id,
      'Please build a Vue web app with a counter button.',
    );
    expect([200, 201, 202]).toContain(turnRes.status);

    const midHook = await runOptionalHook(env.dockerCheckCmd);
    for (const id of parseContainerIds(midHook.stdout)) {
      expect(baselineContainers.has(id)).toBe(true);
    }

    const sse = await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);
    expect(findArtifactUpdates(sse.frames)).toHaveLength(0);

    const afterHook = await runOptionalHook(env.dockerCheckCmd);
    for (const id of parseContainerIds(afterHook.stdout)) {
      expect(baselineContainers.has(id)).toBe(true);
    }

    const afterSites = normalizeArrayPayload((await userA.api.listSites()).data).length;
    expect(afterSites).toBe(baselineSites);
  });

  test('@tier1 chat-mode: multi-turn short-term AgentState retains context within same chat session', async ({
    userA,
  }) => {
    const convRes = await userA.api.createConversation('chat', 'Short Term Context');
    const convId = convRes.data.id;

    const turn1 = await userA.api.submitTurn(
      convId,
      'Remember this secret code for our current session: ZEBRA-7719.',
    );
    const sse1 = await streamTurnEvents({
      turnId: turn1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.type).toBe('turn_end');

    const turn2 = await userA.api.submitTurn(convId, 'What secret code did I just tell you?');
    const sse2 = await streamTurnEvents({
      turnId: turn2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse2.frames).toUpperCase()).toContain('ZEBRA-7719');

    const msgsRes = await userA.api.getMessages(convId, { limit: 10 });
    expect(msgsRes.status).toBe(200);
    expect(msgsRes.data.items.length).toBeGreaterThanOrEqual(4);
    for (const msg of msgsRes.data.items) {
      expect(Array.isArray(msg.blocks)).toBe(true);
      expect(msg.blocks.length).toBeGreaterThan(0);
    }
  });

  test('@tier1 chat-mode: chat conversation uses chat model slot in usage_detail', async ({
    userA,
  }) => {
    const convRes = await userA.api.createConversation('chat', 'Usage Slot Chat');
    const turnRes = await userA.api.submitTurn(convRes.data.id, 'Say hello in one sentence.');

    const sse = await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);

    const usageFrame = sse.frames.find((f) => f.type === 'usage');
    expect(usageFrame).toBeTruthy();
    expect(Number(usageFrame!.data.promptTokens)).toBeGreaterThan(0);
    expect(Number(usageFrame!.data.completionTokens)).toBeGreaterThan(0);
    expect(Number(usageFrame!.data.elapsedMs)).toBeGreaterThanOrEqual(0);

    const detail = usageFrame!.data.detail as Record<string, { prompt?: number }> | undefined;
    expect(detail).toBeTruthy();
    expect(typeof detail).toBe('object');
    expect(Number(detail!.chat?.prompt ?? 0)).toBeGreaterThan(0);
    expect(Number(detail!.builder?.prompt ?? 0)).toBe(0);
  });
});
