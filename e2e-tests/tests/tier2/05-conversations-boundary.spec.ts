import { expect, test } from '../helpers/authFixtures.ts';

test.describe('@tier2 Area 5: Conversation CRUD & fork Boundary', () => {
  test('@tier2 conv-bound: non-existent conversation ID returns 404 on detail, messages, and fork', async ({
    userA,
  }) => {
    const detail = await userA.api.getConversation(999999999);
    expect(detail.status).toBe(404);

    const msgs = await userA.api.getMessages(999999999);
    expect(msgs.status).toBe(404);

    const fork = await userA.api.forkConversation(999999999, 'web_app');
    expect(fork.status).toBe(404);
  });

  test('@tier2 conv-bound: invalid pagination params (page=0, size=-1, limit=0, excessive limit) handled safely', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Pagination Bound')).data;

    const r1 = await userA.api.listConversations({ page: 0, size: -5 });
    expect(r1.status).not.toBe(500);
    expect([200, 400]).toContain(r1.status);

    const r2 = await userA.api.getMessages(conv.id, { limit: 0 });
    expect(r2.status).not.toBe(500);
    expect([200, 400]).toContain(r2.status);

    const r3 = await userA.api.getMessages(conv.id, { limit: 10000 });
    expect(r3.status).not.toBe(500);
    expect([200, 400]).toContain(r3.status);
    if (r3.status === 200) {
      expect(r3.data.items.length).toBeLessThanOrEqual(100);
    }
  });

  test('@tier2 conv-bound: fork with invalid targetMode returns 400', async ({ userA }) => {
    const conv = (await userA.api.createConversation('chat', 'Fork Invalid Mode')).data;

    const r1 = await userA.api.forkConversation(conv.id, 'ppt');
    expect([400, 422]).toContain(r1.status);

    const r2 = await userA.api.forkConversation(conv.id, 'invalid');
    expect([400, 422]).toContain(r2.status);
  });

  test('@tier2 conv-bound: fork of empty conversation (0 turns) handles gracefully without 500', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Empty Fork')).data;
    const res = await userA.api.forkConversation(conv.id, 'web_app');
    expect(res.status).not.toBe(500);
    expect([200, 201, 400]).toContain(res.status);
    if (res.status === 200 || res.status === 201) {
      expect(res.data.parentConversationId).toBe(conv.id);
      expect(res.data.mode).toBe('web_app');
    }
  });

  test('@tier2 conv-bound: non-numeric conversation ID path param returns 400', async ({
    userA,
  }) => {
    const res = await userA.api.getConversation('not-a-number');
    expect(res.status).toBe(400);
  });
});
