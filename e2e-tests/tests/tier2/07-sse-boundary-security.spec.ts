import { expect, test } from '../helpers/authFixtures.ts';
import { streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier2 Area 7: SSE Boundary & Security', () => {
  test('@tier2 sse-sec: unauthenticated SSE connection returns 401', async () => {
    const sse = await streamTurnEvents({
      turnId: 1,
      timeoutMs: 10_000,
    });
    expect(sse.status).toBe(401);
    expect(sse.frames).toHaveLength(0);
  });

  test('@tier2 sse-sec: cross-user SSE subscription returns 403 or 404', async ({
    userA,
    userB,
  }) => {
    const convA = (await userA.api.createConversation('chat', 'Private SSE')).data;
    const tA = await userA.api.submitTurn(convA.id, 'Reply SECRET_STREAM.');

    const hijack = await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userB.api.cookieHeader,
      timeoutMs: 10_000,
    });
    expect([403, 404]).toContain(hijack.status);
    expect(hijack.frames).toHaveLength(0);

    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
  });

  test('@tier2 sse-sec: non-existent turnId returns 404 on events stream', async ({
    userA,
  }) => {
    const sse = await streamTurnEvents({
      turnId: 999999999,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: 10_000,
    });
    expect(sse.status).toBe(404);
  });

  test('@tier2 sse-bound: Last-Event-ID >= last_seq on finished turn replays 0 frames and closes cleanly', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Tail Cursor')).data;
    const t = await userA.api.submitTurn(conv.id, 'Reply TAIL_OK.');
    const full = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    const lastSeq = full.frames.at(-1)!.seq;

    const atEnd = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: lastSeq,
      timeoutMs: 8_000,
    });
    expect(atEnd.status).toBe(200);
    expect(atEnd.frames).toHaveLength(0);

    const beyondEnd = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: lastSeq + 100,
      timeoutMs: 8_000,
    });
    expect(beyondEnd.status).toBe(200);
    expect(beyondEnd.frames).toHaveLength(0);
  });

  test('@tier2 sse-bound: malformed Last-Event-ID or negative ?after= does not crash SSE stream', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Malformed Cursor')).data;
    const t = await userA.api.submitTurn(conv.id, 'Reply CURSOR_SAFE.');
    await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const badHeader = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: 'not-an-int',
      timeoutMs: 10_000,
    });
    expect(badHeader.status).not.toBe(500);
    expect([200, 400]).toContain(badHeader.status);

    const negAfter = await streamTurnEvents({
      turnId: t.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      after: -5,
      timeoutMs: 10_000,
    });
    expect(negAfter.status).not.toBe(500);
    expect([200, 400]).toContain(negAfter.status);
  });
});
