import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import {
  assertMonotonicSeqs,
  findArtifactUpdates,
  streamTurnEvents,
} from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Turn & SSE Recovery', () => {
  test('@tier3 T3-12: SSE reconnect mid-turn via Last-Event-ID replays missed frames with monotonic seqs and zero loss', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'MidTurn Reconnect')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      'List 60 distinct astronomical objects with one short sentence describing each.',
    );
    const turnId = turn.data.turnId;

    const part1 = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      stopAfterFrames: 3,
      timeoutMs: 30_000,
    });
    expect(part1.status).toBe(200);
    expect(part1.frames.length).toBeGreaterThanOrEqual(2);
    assertMonotonicSeqs(part1.frames, 0);

    const lastId = part1.frames[1].seq;
    await new Promise((resolve) => setTimeout(resolve, 1_500));

    const part2 = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      lastEventId: lastId,
      timeoutMs: 90_000,
    });
    expect(part2.status).toBe(200);
    expect(part2.frames.length).toBeGreaterThan(0);
    assertMonotonicSeqs(part2.frames, lastId);
    expect(part2.frames.at(-1)?.type).toBe('turn_end');

    const combined = [...part1.frames.slice(0, 2), ...part2.frames];
    assertMonotonicSeqs(combined, 0);
    for (let i = 1; i < combined.length; i += 1) {
      expect(combined[i].seq).toBe(combined[i - 1].seq + 1);
    }

    // Also verify ?after= replay against completed Redis Stream
    const afterReplay = await streamTurnEvents({
      turnId,
      cookieHeader: userA.api.cookieHeader,
      after: lastId,
      timeoutMs: 15_000,
    });
    expect(afterReplay.status).toBe(200);
    expect(afterReplay.frames.map((f) => f.seq)).toEqual(part2.frames.map((f) => f.seq));
  });

  test('@tier3 T3-13: conversation switch & canvas recovery via latestArtifact and blocks across multi-turn history', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs + 120_000);

    const conv = (await userA.api.createConversation('web_app', 'Long History Recovery')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      "Build a minimal Vue app titled 'HistoryCanvas-V1'.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse1.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    // Add 6 text-only follow-up turns so latest 5 messages contain only text
    for (let i = 1; i <= 6; i += 1) {
      const t = await userA.api.submitTurn(
        conv.id,
        `Do NOT rebuild. Just answer in 5 words: tip number ${i} for UX.`,
      );
      await streamTurnEvents({
        turnId: t.data.turnId,
        cookieHeader: userA.api.cookieHeader,
      });
    }

    const recentMsgs = await userA.api.getMessages(conv.id, { limit: 5 });
    expect(recentMsgs.status).toBe(200);
    expect(recentMsgs.data.hasMore).toBe(true);

    const detail = await userA.api.getConversation(conv.id);
    const siteId = extractSiteId(detail.data, conv)!;
    expect(detail.data.latestArtifact).toBeTruthy();
    expect(detail.data.latestArtifact!.version).toBe(1);
    expect(detail.data.latestArtifact!.previewUrl).toContain(
      `/sites-preview/${userA.id}/${siteId}/v1/`,
    );

    // Cursor-paginate backwards until the artifact block is located
    let beforeId = Math.min(...recentMsgs.data.items.map((m) => m.id));
    let foundArtifactBlock = false;
    for (let page = 0; page < 5; page += 1) {
      const earlier = await userA.api.getMessages(conv.id, { beforeId, limit: 5 });
      expect(earlier.status).toBe(200);
      if (
        earlier.data.items.some((m) =>
          m.blocks.some((b) => b.type === 'artifact' && b.version === 1),
        )
      ) {
        foundArtifactBlock = true;
        break;
      }
      if (!earlier.data.hasMore || earlier.data.items.length === 0) break;
      beforeId = Math.min(...earlier.data.items.map((m) => m.id));
    }
    expect(foundArtifactBlock).toBe(true);
  });

  test('@tier3 T3-14: stop mid-turn releases uk_turn_active and allows immediate subsequent turn in same conversation', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('web_app', 'Stop Gate Release')).data;
    const t1 = await userA.api.submitTurn(
      conv.id,
      'Write a very long 1200-word architectural specification in plain text without building yet.',
    );
    expect([200, 201, 202]).toContain(t1.status);

    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      stopAfterFrames: 2,
      timeoutMs: 20_000,
    });

    const conflict = await userA.api.submitTurn(conv.id, 'Concurrent attempt');
    expect(conflict.status).toBe(409);

    const stopRes = await userA.api.stopTurn(t1.data.turnId);
    expect(stopRes.status).toBe(200);
    expect(stopRes.data.status).toBe('STOPPED');

    const tailSse = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: 15_000,
    });
    const end1 = tailSse.frames.find((f) => f.type === 'turn_end');
    expect(end1).toBeTruthy();

    const t2 = await userA.api.submitTurn(conv.id, 'Just reply with TURN2_OK.');
    expect([200, 201, 202]).toContain(t2.status);
    expect(t2.durationMs).toBeLessThan(env.turnSubmitMaxMs);

    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
  });
});
