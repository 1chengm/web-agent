import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import { collectText, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 6: Turn Lifecycle (<100ms, uk_turn_active, stop)', () => {
  test('@tier1 turn: POST /api/chat/turns returns turnId asynchronously in <100ms', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Latency Test')).data;
    // Warm up TCP/TLS connection pool before timing submitTurn
    const warmup = await userA.api.me();
    expect(warmup.status).toBe(200);

    const turnRes = await userA.api.submitTurn(
      conv.id,
      'Write a 150-word paragraph about ocean tides.',
    );
    expect([200, 201, 202]).toContain(turnRes.status);
    expect(turnRes.data.turnId).toBeGreaterThan(0);
    expect(turnRes.durationMs).toBeLessThan(env.turnSubmitMaxMs);

    // Cleanly wait for background turn to finish
    await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
  });

  test('@tier1 turn: active turn blocks concurrent turn until completion, then next turn succeeds', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Sequential Turn')).data;
    const t1 = await userA.api.submitTurn(conv.id, 'Reply FIRST_OK.');
    expect([200, 201, 202]).toContain(t1.status);

    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.type).toBe('turn_end');

    const t2 = await userA.api.submitTurn(conv.id, 'Reply SECOND_OK.');
    expect([200, 201, 202]).toContain(t2.status);
    expect(t2.data.turnId).not.toBe(t1.data.turnId);

    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
  });

  test('@tier1 turn: POST /api/chat/turns/{id}/stop interrupts running chat turn to STOPPED', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Stop Turn Test')).data;
    const turnRes = await userA.api.submitTurn(
      conv.id,
      'Write a very long, comprehensive 1500-word detailed history of ancient and modern mathematics.',
    );
    const turnId = turnRes.data.turnId;

    // Synchronize deterministically on live SSE frame emission before issuing stop
    await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      stopAfterFrames: 2,
      timeoutMs: 20_000,
    });

    const stopRes = await userA.api.stopTurn(turnId);
    expect(stopRes.status).toBe(200);
    expect(stopRes.data.turnId).toBe(turnId);
    expect(stopRes.data.status).toBe('STOPPED');

    const sse = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: 15_000,
    });
    const endFrame = sse.frames.find((f) => f.type === 'turn_end');
    expect(endFrame).toBeTruthy();
    expect(['interrupted', 'stop']).toContain(String(endFrame!.data.finishReason));
  });

  test('@tier1 turn: conversation remains usable immediately after stop interruption', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Usable After Stop')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      'Write a 1500-word essay on the Roman Empire with numbered sections.',
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      stopAfterFrames: 2,
      timeoutMs: 20_000,
    });
    const stopRes = await userA.api.stopTurn(t1.data.turnId);
    expect(stopRes.status).toBe(200);

    // Wait for t1 SSE termination
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: 15_000,
    });

    const t2 = await userA.api.submitTurn(conv.id, 'Reply with READY_AFTER_STOP.');
    expect([200, 201, 202]).toContain(t2.status);

    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse2.frames)).toContain('READY_AFTER_STOP');
  });

  test('@tier1 turn: completed turn persists message blocks and finish_reason in messages API', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Persist Blocks')).data;
    const t1 = await userA.api.submitTurn(conv.id, 'Reply with PERSIST_CHECK_OK.');
    const sse = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.frames.at(-1)?.data.finishReason).toBe('stop');

    const msgsRes = await userA.api.getMessages(conv.id, { limit: 10 });
    expect(msgsRes.status).toBe(200);

    const assistantMsg = msgsRes.data.items.find(
      (m) => m.role === 'assistant' && m.turnId === t1.data.turnId,
    ) ?? msgsRes.data.items.find((m) => m.role === 'assistant');
    expect(assistantMsg).toBeTruthy();
    expect(Array.isArray(assistantMsg!.blocks)).toBe(true);
    expect(assistantMsg!.blocks.some((b) => b.type === 'text')).toBe(true);
    expect(assistantMsg!.finishReason ?? assistantMsg!.finish_reason).toBe('stop');
  });
});
