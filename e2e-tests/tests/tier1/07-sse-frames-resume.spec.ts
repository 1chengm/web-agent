import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';
import {
  assertMonotonicSeqs,
  assertValidSseContract,
  findArtifactUpdates,
  streamTurnEvents,
} from '../helpers/sseClient.ts';

test.describe('@tier1 Area 7: 9 Standard SSE Frames & Last-Event-ID Resume', () => {
  test('@tier1 sse: chat turn emits valid turn_start, text_delta, usage, turn_end with monotonic seq IDs', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'SSE Basic')).data;
    const turn = await userA.api.submitTurn(conv.id, 'Reply with SSE_CONTRACT_OK.');

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);
    expect(sse.headers.get('content-type') ?? '').toContain('text/event-stream');
    expect(sse.headers.get('content-encoding') ?? '').not.toContain('gzip');

    assertValidSseContract(sse.frames, 'chat');
    const types = sse.frames.map((f) => f.type);
    expect(types).toContain('turn_start');
    expect(types).toContain('text_delta');
    expect(types).toContain('usage');
    expect(types).toContain('turn_end');

    const start = sse.frames[0];
    expect(start.data.turnId).toBe(turn.data.turnId);
    expect(start.data.conversationId).toBe(conv.id);
    expect(start.data.mode).toBe('chat');

    const end = sse.frames.at(-1)!;
    expect(end.data.finishReason).toBe('stop');
    expect(Number(end.data.messageId)).toBeGreaterThan(0);
  });

  test('@tier1 sse: web_app build emits status, tool_start, tool_result, artifact_update, usage with source=web-builder', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'SSE Build Frames')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      'Build a simple single-page digital clock web app.',
    );

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(sse.status).toBe(200);
    assertValidSseContract(sse.frames, 'web_app');

    const builderTools = sse.frames.filter(
      (f) => (f.type === 'tool_start' || f.type === 'tool_result') && f.source === 'web-builder',
    );
    expect(builderTools.length).toBeGreaterThanOrEqual(2);
    for (const toolFrame of builderTools) {
      expect(typeof toolFrame.data.callId).toBe('string');
    }

    const readyArtifacts = findArtifactUpdates(sse.frames, 'ready');
    expect(readyArtifacts.length).toBeGreaterThanOrEqual(1);
    const art = readyArtifacts.at(-1)!;
    expect(art.data.kind).toBe('web_app');
    expect(art.data.version).toBe(1);
    expect(String(art.data.previewUrl)).toMatch(/\/sites-preview\/\d+\/\d+\/v1\//);
    expect((art.data.meta as Record<string, unknown>)?.canPublish).toBe(true);

    const usageFrame = sse.frames.find((f) => f.type === 'usage');
    expect(usageFrame).toBeTruthy();
    const detail = usageFrame!.data.detail as Record<string, unknown> | undefined;
    expect(detail?.chat).toBeTruthy();
    expect(detail?.builder).toBeTruthy();
  });

  test('@tier1 sse: Last-Event-ID header replays missed frames and continues live stream without duplicates', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'SSE Last-Event-ID')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      'Count from 1 to 80 separated by commas with a short sentence on each number.',
    );
    const turnId = turn.data.turnId;

    const first = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      stopAfterFrames: 3,
      timeoutMs: 30_000,
    });
    expect(first.status).toBe(200);
    expect(first.frames.length).toBeGreaterThanOrEqual(2);
    assertMonotonicSeqs(first.frames, 0);

    const resumeId = first.frames[1].seq;
    const second = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: resumeId,
      timeoutMs: 60_000,
    });
    expect(second.status).toBe(200);
    expect(second.frames.length).toBeGreaterThan(0);
    assertMonotonicSeqs(second.frames, resumeId);
    expect(second.frames.at(-1)?.type).toBe('turn_end');

    // Verify contiguous sequence IDs when merging up to resumeId + second stream
    const merged = [...first.frames.slice(0, 2), ...second.frames];
    assertMonotonicSeqs(merged, 0);
    for (let i = 1; i < merged.length; i += 1) {
      expect(merged[i].seq).toBe(merged[i - 1].seq + 1);
    }
  });

  test('@tier1 sse: ?after={seq} query parameter replays full completed turn frames', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'SSE After Replay')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      'Write a 4-sentence short story about a lighthouse.',
    );
    const turnId = turn.data.turnId;

    const full = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(full.frames.length).toBeGreaterThanOrEqual(4);
    assertMonotonicSeqs(full.frames, 0);

    const replay = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      after: 1,
      timeoutMs: 15_000,
    });
    expect(replay.status).toBe(200);
    expect(replay.frames.length).toBe(full.frames.length - 1);
    assertMonotonicSeqs(replay.frames, 1);
    expect(replay.frames[0].seq).toBe(2);
    expect(replay.frames.at(-1)?.type).toBe('turn_end');
  });

  test('@tier1 sse: EventSource replay with Last-Event-ID=0 returns entire turn from frame 1', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'SSE Replay From Zero')).data;
    const turn = await userA.api.submitTurn(conv.id, 'Reply with REPLAY_ZERO_OK.');
    const turnId = turn.data.turnId;

    const initial = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(initial.frames.at(-1)?.type).toBe('turn_end');

    const replay = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: 0,
      timeoutMs: 15_000,
    });
    expect(replay.status).toBe(200);
    expect(replay.frames[0].seq).toBe(1);
    expect(replay.frames[0].type).toBe('turn_start');
    expect(replay.frames.at(-1)?.type).toBe('turn_end');
  });

  test('@tier1 sse: Nginx SSE proxy disables buffering headers', async ({ userA }) => {
    const conv = (await userA.api.createConversation('chat', 'SSE Headers')).data;
    const turn = await userA.api.submitTurn(conv.id, 'Reply with HEADER_OK.');

    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.status).toBe(200);
    expect(sse.headers.get('content-type') ?? '').toContain('text/event-stream');
    expect((sse.headers.get('x-accel-buffering') ?? '').toLowerCase()).toBe('no');
    expect((sse.headers.get('content-encoding') ?? '').toLowerCase()).not.toContain('gzip');
  });
});
