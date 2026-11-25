import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';
import { collectText, findArtifactUpdates, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 5: Conversation CRUD, Pagination & fork', () => {
  test('@tier1 conv: list recent conversations returns user non-deleted conversations ordered by recency', async ({
    userA,
  }) => {
    const c1 = (await userA.api.createConversation('chat', 'Conv-T1')).data;
    const c2 = (await userA.api.createConversation('chat', 'Conv-T2')).data;
    const c3 = (await userA.api.createConversation('chat', 'Conv-T3')).data;

    // Make Conv-T1 the most recently active
    const turnRes = await userA.api.submitTurn(c1.id, 'Reply PING.');
    await streamTurnEvents({
      turnId: turnRes.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const listRes = await userA.api.listConversations({ page: 1, size: 10 });
    expect(listRes.status).toBe(200);
    expect(listRes.data.total).toBeGreaterThanOrEqual(3);

    const ids = listRes.data.items.map((item) => item.id);
    expect(ids).toContain(c1.id);
    expect(ids).toContain(c2.id);
    expect(ids).toContain(c3.id);
    expect(ids.indexOf(c1.id)).toBeLessThan(ids.indexOf(c2.id));
    expect(ids.indexOf(c1.id)).toBeLessThan(ids.indexOf(c3.id));

    for (const item of listRes.data.items) {
      expect(item.id).toBeGreaterThan(0);
      expect(typeof item.mode).toBe('string');
      expect(typeof item.title).toBe('string');
    }
  });

  test('@tier1 conv: pagination parameters page and size slice conversation list accurately', async ({
    userA,
  }) => {
    for (let i = 1; i <= 5; i += 1) {
      const r = await userA.api.createConversation('chat', `Paged-${i}`);
      expect([200, 201]).toContain(r.status);
    }

    const p1 = await userA.api.listConversations({ page: 1, size: 2 });
    const p2 = await userA.api.listConversations({ page: 2, size: 2 });

    expect(p1.status).toBe(200);
    expect(p2.status).toBe(200);
    expect(p1.data.items).toHaveLength(2);
    expect(p2.data.items).toHaveLength(2);
    expect(p1.data.total).toBeGreaterThanOrEqual(5);

    const p1Ids = new Set(p1.data.items.map((c) => c.id));
    for (const c of p2.data.items) {
      expect(p1Ids.has(c.id)).toBe(false);
    }
  });

  test('@tier1 conv: conversation messages endpoint supports beforeId and limit cursor pagination', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Cursor Paginated')).data;

    for (let i = 1; i <= 3; i += 1) {
      const t = await userA.api.submitTurn(conv.id, `Turn ${i}: reply with ACK-${i}`);
      await streamTurnEvents({
        turnId: t.data.turnId,
        cookieHeader: userA.api.cookieHeader,
      });
    }

    const page1 = await userA.api.getMessages(conv.id, { limit: 2 });
    expect(page1.status).toBe(200);
    expect(page1.data.items).toHaveLength(2);
    expect(page1.data.hasMore).toBe(true);

    const minId = Math.min(...page1.data.items.map((m) => m.id));
    const page2 = await userA.api.getMessages(conv.id, { beforeId: minId, limit: 2 });
    expect(page2.status).toBe(200);
    expect(page2.data.items).toHaveLength(2);

    for (const m of page2.data.items) {
      expect(m.id).toBeLessThan(minId);
      expect(typeof m.role).toBe('string');
      expect(Array.isArray(m.blocks)).toBe(true);
    }
  });

  test('@tier1 conv: GET conversation detail includes latestArtifact after web_app build', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const conv = (await userA.api.createConversation('web_app', 'Detail LatestArtifact')).data;
    const turn = await userA.api.submitTurn(
      conv.id,
      'Build a clean single-page app titled LatestArtifact-10.',
    );
    const sse = await streamTurnEvents({
      turnId: turn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const detail = await userA.api.getConversation(conv.id);
    expect(detail.status).toBe(200);
    expect(detail.data.conversation.id).toBe(conv.id);
    expect(detail.data.latestArtifact).toBeTruthy();
    expect(detail.data.latestArtifact!.kind).toBe('web_app');
    expect(String(detail.data.latestArtifact!.status).toUpperCase()).toBe('READY');

    const siteId = extractSiteId(detail.data, conv);
    expect(siteId).toBeGreaterThan(0);
    expect(detail.data.latestArtifact!.previewUrl).toContain(
      `/sites-preview/${userA.id}/${siteId}/v1/`,
    );
  });

  test('@tier1 conv: fork chat conversation to web_app populates parentConversationId, seedContext, and siteId', async ({
    userA,
  }) => {
    const conv1 = (await userA.api.createConversation('chat', 'Tea Shop Brainstorm')).data;
    const t1 = await userA.api.submitTurn(
      conv1.id,
      'I want to plan an organic tea shop website named MatchaPeak-604 with a green-and-cream theme. Acknowledge in 2 sentences.',
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const forkRes = await userA.api.forkConversation(conv1.id, 'web_app');
    expect([200, 201]).toContain(forkRes.status);
    expect(forkRes.data.parentConversationId).toBe(conv1.id);
    expect(forkRes.data.mode).toBe('web_app');
    expect((forkRes.data.seedContext ?? '').length).toBeGreaterThan(5);
    expect((forkRes.data.seedContext ?? '').toLowerCase()).toMatch(/matchapeak|tea/);

    const forkedDetail = await userA.api.getConversation(forkRes.data.id);
    const siteId = forkRes.data.siteId ?? extractSiteId(forkedDetail.data);
    expect(siteId).toBeGreaterThan(0);
  });

  test('@tier1 conv: forked conversation first turn injects <context_summary> into real AgentState', async ({
    userA,
  }) => {
    const conv1 = (await userA.api.createConversation('chat', 'Fork Context Source')).data;
    const t1 = await userA.api.submitTurn(
      conv1.id,
      'Let us design an organic tea shop called MatchaPeak-604 with green-and-cream aesthetics. Confirm briefly.',
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const forkRes = await userA.api.forkConversation(conv1.id, 'web_app');
    expect([200, 201]).toContain(forkRes.status);

    const forkedTurn = await userA.api.submitTurn(
      forkRes.data.id,
      'Without building yet, reply in text with the exact shop name from our previous chat.',
    );
    const sse = await streamTurnEvents({
      turnId: forkedTurn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse.frames).toLowerCase()).toContain('matchapeak-604');
  });
});
