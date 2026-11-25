import { expect, test } from '../helpers/authFixtures.ts';
import { ApiClient } from '../helpers/apiClient.ts';
import { env } from '../helpers/env.ts';

test.describe('@tier2 Area 11: Reserved M4 Hooks Negative & Boundary', () => {
  test('@tier2 m4-bound: unauthenticated /api/artifacts/{id}/content and /download return 401', async () => {
    const anon = new ApiClient(env.baseUrl, env.backendUrl, 'none');

    const content = await anon.getArtifactContent(1);
    expect(content.status).toBe(401);

    const download = await anon.downloadArtifact(1);
    expect(download.status).toBe(401);
  });

  test('@tier2 m4-bound: cross-user /api/artifacts/{id}/content and /download return 403, 404, or 501 (never 200)', async ({
    userB,
  }) => {
    const content = await userB.api.getArtifactContent(1);
    expect([403, 404, 501]).toContain(content.status);

    const download = await userB.api.downloadArtifact(1);
    expect([403, 404, 501]).toContain(download.status);
  });

  test('@tier2 m4-bound: non-numeric artifact id returns 400 or 501 (never 500)', async ({
    userA,
  }) => {
    const res = await userA.api.getArtifactContent('not-a-num');
    expect([400, 501]).toContain(res.status);
  });

  test('@tier2 m4-bound: malformed attachmentIds type in POST /api/chat/turns returns 400', async ({
    userA,
  }) => {
    const conv = (await userA.api.createConversation('chat', 'Bad AttachmentIds')).data;
    const res = await userA.api.submitTurn(conv.id, 'hello', 'not-an-array');
    expect(res.status).toBe(400);
  });

  test('@tier2 m4-bound: non-existent artifact id returns 404 or 501 (never 200/500)', async ({
    userA,
  }) => {
    const content = await userA.api.getArtifactContent(999999999);
    expect([404, 501]).toContain(content.status);

    const download = await userA.api.downloadArtifact(999999999);
    expect([404, 501]).toContain(download.status);
  });
});
