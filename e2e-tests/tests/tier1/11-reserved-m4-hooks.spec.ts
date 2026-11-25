import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import { findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 11: Reserved M4 Route Stubs & Hooks', () => {
  test('@tier1 m4-hooks: POST /api/chat/turns accepts empty attachmentIds array without error', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Empty AttachmentIds')).data;
    const turn = await userA.api.submitTurn(conv.id, 'Reply OK', []);
    expect([200, 201, 202]).toContain(turn.status);
    expect(turn.data.turnId).toBeGreaterThan(0);

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.frames.at(-1)?.data.finishReason).toBe('stop');
  });

  test('@tier1 m4-hooks: POST /api/chat/turns accepts omitted attachmentIds identically', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Omitted AttachmentIds')).data;
    const turn = await userA.api.submitTurn(conv.id, 'Reply OK2');
    expect([200, 201, 202]).toContain(turn.status);
    expect(turn.data.turnId).toBeGreaterThan(0);

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.frames.at(-1)?.data.finishReason).toBe('stop');
  });

  test('@tier1 m4-hooks: GET /api/artifacts/{id}/content returns 501 Not Implemented for authenticated owner', async ({
    userA,
  }) => {
    const res = await userA.api.getArtifactContent(1);
    expect(res.status).toBe(501);
  });

  test('@tier1 m4-hooks: GET /api/artifacts/{id}/download returns 501 Not Implemented for authenticated owner', async ({
    userA,
  }) => {
    const res = await userA.api.downloadArtifact(1);
    expect(res.status).toBe(501);
  });

  test('@tier1 m4-hooks: site and turn schemas return reserved fields (usage_detail, meta) cleanly', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Reserved Meta Fields')).data;
    const turn = await userA.api.submitTurn(conv.id, "Build a simple Vue page 'MetaSchema-1'.");
    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const usageFrame = sse.frames.find((f) => f.type === 'usage');
    expect(usageFrame).toBeTruthy();
    expect(typeof usageFrame!.data.detail).toBe('object');
    expect(usageFrame!.data.detail).not.toBeNull();

    const detail = await userA.api.getConversation(conv.id);
    expect(detail.status).toBe(200);
    expect(detail.data.latestArtifact).toBeTruthy();
    expect(typeof detail.data.latestArtifact!.meta).toBe('object');
    expect(detail.data.latestArtifact!.meta).not.toBeNull();
  });
});
