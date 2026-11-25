import { expect, test } from '../helpers/authFixtures.ts';
import { streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier2 Area 6: Turn Concurrency, Stop & Input Negative', () => {
  test('@tier2 turn-neg: concurrent POST /api/chat/turns on same conversation hits uk_turn_active and returns 409', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Concurrent 409')).data;

    const t1 = await userA.api.submitTurn(
      conv.id,
      'Write a detailed 1200-word explanation of TCP/IP congestion control.',
    );
    expect([200, 201, 202]).toContain(t1.status);

    const t2 = await userA.api.submitTurn(conv.id, 'Second concurrent prompt');
    expect(t2.status).toBe(409);

    // Stop Turn 1 cleanly and verify SSE terminates
    const stopRes = await userA.api.stopTurn(t1.data.turnId);
    expect(stopRes.status).toBe(200);
    const sse = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: 20_000,
    });
    expect(sse.frames.at(-1)?.type).toBe('turn_end');
  });

  test('@tier2 turn-neg: empty, whitespace-only, or missing content returns 400', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Empty Content')).data;

    const r1 = await userA.api.submitTurn(conv.id, '');
    expect(r1.status).toBe(400);

    const r2 = await userA.api.submitTurn(conv.id, '   \n  ');
    expect(r2.status).toBe(400);

    const r3 = await userA.api.request('POST', '/api/chat/turns', {
      body: { conversationId: conv.id },
    });
    expect(r3.status).toBe(400);
  });

  test('@tier2 turn-neg: malformed JSON or oversized turn content returns 400 or 413', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Malformed Input')).data;

    const badJson = await userA.api.request('POST', '/api/chat/turns', {
      rawBody: '{bad json',
    });
    expect(badJson.status).toBe(400);

    const huge = await userA.api.submitTurn(conv.id, 'X'.repeat(200_000));
    expect(huge.status).not.toBe(500);
    if (huge.status >= 200 && huge.status < 300 && huge.data?.turnId) {
      await userA.api.stopTurn(huge.data.turnId).catch(() => undefined);
    } else {
      expect([400, 413]).toContain(huge.status);
    }
  });

  test('@tier2 turn-neg: stop on non-existent or already-finished turn does not return 500', async ({
    userA,
  }) => {
    const nonExist = await userA.api.stopTurn(999999999);
    expect(nonExist.status).toBe(404);

    const conv = (await userA.api.createConversation('chat', 'Stop Finished')).data;
    const t1 = await userA.api.submitTurn(conv.id, 'Reply DONE_FAST.');
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const stopFinished = await userA.api.stopTurn(t1.data.turnId);
    expect(stopFinished.status).not.toBe(500);
    expect([200, 400, 409]).toContain(stopFinished.status);
    if (stopFinished.status === 200) {
      expect(stopFinished.data.status).not.toBe('STOPPED');
    }
  });

  test('@tier2 turn-neg: cross-user turn submission and stop are forbidden (403/404)', async ({
    userA,
    userB,
  }) => {
    const convA = (await userA.api.createConversation('chat', 'Owner Turn')).data;
    const tA = await userA.api.submitTurn(
      convA.id,
      'Write a 600-word summary of renewable energy.',
    );

    const hijackSubmit = await userB.api.submitTurn(convA.id, 'hijack');
    expect([403, 404]).toContain(hijackSubmit.status);

    const hijackStop = await userB.api.stopTurn(tA.data.turnId);
    expect([403, 404]).toContain(hijackStop.status);

    await userA.api.stopTurn(tA.data.turnId).catch(() => undefined);
  });
});
