import { expect, test } from '../helpers/authFixtures.ts';
import { env, parseContainerIds, runOptionalHook } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Mode Isolation & Multi-Slot Usage', () => {
  test('@tier3 T3-17: usage_detail multi-model slot attribution across fork (memory) and web_app build (chat + builder)', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const chatConv = (await userA.api.createConversation('chat', 'Usage Slot Source')).data;
    const t1 = await userA.api.submitTurn(
      chatConv.id,
      'Let us plan a bookstore website called FolioNook-55.',
    );
    const sseChat = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    const chatUsage = sseChat.frames.find((f) => f.type === 'usage');
    expect(chatUsage).toBeTruthy();
    const chatDetail = chatUsage!.data.detail as Record<string, { prompt?: number }> | undefined;
    expect(Number(chatDetail?.builder?.prompt ?? 0)).toBe(0);

    const forkRes = await userA.api.forkConversation(chatConv.id, 'web_app');
    expect([200, 201]).toContain(forkRes.status);

    const buildTurn = await userA.api.submitTurn(
      forkRes.data.id,
      'Build the FolioNook-55 bookstore website now.',
    );
    const sseBuild = await streamTurnEvents({
      turnId: buildTurn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sseBuild.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const buildUsage = sseBuild.frames.find((f) => f.type === 'usage');
    expect(buildUsage).toBeTruthy();
    expect(Number(buildUsage!.data.promptTokens)).toBeGreaterThan(0);
    expect(Number(buildUsage!.data.completionTokens)).toBeGreaterThan(0);
    expect(Number(buildUsage!.data.elapsedMs)).toBeGreaterThan(0);

    const buildDetail = buildUsage!.data.detail as
      | Record<string, { prompt?: number; completion?: number }>
      | undefined;
    expect(buildDetail?.chat).toBeTruthy();
    expect(buildDetail?.builder).toBeTruthy();
    expect(Number(buildDetail?.builder?.prompt ?? 0)).toBeGreaterThan(0);
  });

  test('@tier3 T3-18: chat mode zero-Docker guarantee interleaved with web_app Docker build in same user session', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const chatConv = (await userA.api.createConversation('chat', 'Interleaved Chat')).data;

    let baselineContainers = new Set<string>();
    if (env.dockerCheckCmd) {
      baselineContainers = new Set(
        parseContainerIds((await runOptionalHook(env.dockerCheckCmd)).stdout),
      );
    }

    const tChat1 = await userA.api.submitTurn(
      chatConv.id,
      'Write a Vue counter component in markdown code block only.',
    );
    const sseChat1 = await streamTurnEvents({
      turnId: tChat1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(findArtifactUpdates(sseChat1.frames)).toHaveLength(0);
    expect(sseChat1.frames.filter((f) => f.source === 'web-builder')).toHaveLength(0);

    if (env.dockerCheckCmd) {
      const midContainers = parseContainerIds(
        (await runOptionalHook(env.dockerCheckCmd)).stdout,
      );
      for (const id of midContainers) {
        expect(baselineContainers.has(id)).toBe(true);
      }
    }

    const appConv = (await userA.api.createConversation('web_app', 'Interleaved App')).data;
    const tApp = await userA.api.submitTurn(
      appConv.id,
      "Build a simple Vue page titled 'InterleavedSite-1'.",
    );
    const sseApp = await streamTurnEvents({
      turnId: tApp.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sseApp.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    // Return to chat conv and confirm it still runs purely without Docker or builder frames
    if (env.dockerCheckCmd) {
      baselineContainers = new Set(
        parseContainerIds((await runOptionalHook(env.dockerCheckCmd)).stdout),
      );
    }

    const tChat2 = await userA.api.submitTurn(
      chatConv.id,
      'Give me 2 tips to make that Vue counter accessible.',
    );
    const sseChat2 = await streamTurnEvents({
      turnId: tChat2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(findArtifactUpdates(sseChat2.frames)).toHaveLength(0);
    expect(sseChat2.frames.filter((f) => f.source === 'web-builder')).toHaveLength(0);

    if (env.dockerCheckCmd) {
      const endContainers = parseContainerIds(
        (await runOptionalHook(env.dockerCheckCmd)).stdout,
      );
      for (const id of endContainers) {
        expect(baselineContainers.has(id)).toBe(true);
      }
    }
  });
});
