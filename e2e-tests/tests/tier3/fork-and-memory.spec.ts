import { expect, test } from '../helpers/authFixtures.ts';
import { extractSiteId, flattenFilePaths, normalizeArrayPayload } from '../helpers/apiClient.ts';
import { env, runOptionalHook, waitForHealthy } from '../helpers/env.ts';
import {
  collectText,
  findArtifactUpdates,
  streamTurnEvents,
} from '../helpers/sseClient.ts';

test.describe('@tier3 Pairwise: Fork & Cross-Mode Memory', () => {
  test('@tier3 T3-01: chat -> fork(web_app) injects <context_summary> into generated site', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const chatConv = (await userA.api.createConversation('chat', 'Roastery Ideation')).data;
    const t1 = await userA.api.submitTurn(
      chatConv.id,
      'We are planning a specialty cafe website named Kestrel Roastery.',
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const t2 = await userA.api.submitTurn(
      chatConv.id,
      'Our 3 signature menu items are Cold Brew Tonic, Matcha Oat Latte, and Cardamom Bun. Confirm briefly.',
    );
    await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const forkRes = await userA.api.forkConversation(chatConv.id, 'web_app');
    expect([200, 201]).toContain(forkRes.status);
    expect(forkRes.data.parentConversationId).toBe(chatConv.id);
    expect(forkRes.data.mode).toBe('web_app');
    expect((forkRes.data.seedContext ?? '').length).toBeGreaterThan(5);

    const buildTurn = await userA.api.submitTurn(
      forkRes.data.id,
      'Build the website we just discussed without asking further questions.',
    );
    const sse = await streamTurnEvents({
      turnId: buildTurn.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(findArtifactUpdates(sse.frames, 'ready').length).toBeGreaterThanOrEqual(1);

    const detail = await userA.api.getConversation(forkRes.data.id);
    const siteId = forkRes.data.siteId ?? extractSiteId(detail.data)!;
    expect(siteId).toBeGreaterThan(0);

    const files = flattenFilePaths((await userA.api.getSiteFiles(siteId, 1)).data);
    let combinedSource = (await userA.api.fetchStatic(`/sites-preview/${userA.id}/${siteId}/v1/`)).rawText;
    for (const f of files.filter((p) => p.endsWith('.vue') || p.endsWith('.ts') || p.endsWith('.js'))) {
      const content = await userA.api.getSiteFile(siteId, 1, f);
      if (content.status === 200) {
        combinedSource += `\n${content.data.content}`;
      }
    }

    expect(combinedSource.toLowerCase()).toContain('kestrel');
    const menuMatches = ['cold brew tonic', 'matcha oat latte', 'cardamom bun'].filter((item) =>
      combinedSource.toLowerCase().includes(item),
    );
    expect(menuMatches.length).toBeGreaterThanOrEqual(2);
  });

  test('@tier3 T3-02: cross-mode shared user memory from chat surfaces in brand-new un-forked web_app conv', async ({
    userA,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const chatConv = (await userA.api.createConversation('chat', 'Permanent Signature')).data;
    const t1 = await userA.api.submitTurn(
      chatConv.id,
      "Remember permanently in your user memory: my permanent brand signature is 'AURORA-LABS-99' and my favorite accent color is emerald green. Confirm you saved this preference.",
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');

    if (env.backendRestartCmd) {
      const hook = await runOptionalHook(env.backendRestartCmd);
      expect(hook.exitCode).toBe(0);
      await waitForHealthy(env.baseUrl, 90_000);
      await userA.api.login(userA.username, userA.password);
    }

    const appConv = (await userA.api.createConversation('web_app', 'Unforked Memory App')).data;
    expect(appConv.parentConversationId ?? null).toBeNull();
    expect(appConv.seedContext ?? '').toBe('');

    const t2 = await userA.api.submitTurn(
      appConv.id,
      'What is my saved brand signature and accent color? Mention them in your reply and build a simple landing page using them.',
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(sse2.frames.at(-1)?.type).toBe('turn_end');

    const replyText = collectText(sse2.frames);
    let combined = replyText;
    const siteId = extractSiteId((await userA.api.getConversation(appConv.id)).data, appConv);
    if (siteId && findArtifactUpdates(sse2.frames, 'ready').length > 0) {
      const files = flattenFilePaths((await userA.api.getSiteFiles(siteId, 1)).data);
      for (const f of files.filter((p) => p.endsWith('.vue') || p.endsWith('.ts') || p.endsWith('.html'))) {
        const c = await userA.api.getSiteFile(siteId, 1, f);
        if (c.status === 200) combined += `\n${c.data.content}`;
      }
    }
    expect(combined.toUpperCase()).toContain('AURORA-LABS-99');
  });

  test('@tier3 T3-03: cross-user memory isolation across chat and web_app', async ({
    userA,
    userB,
  }) => {
    test.setTimeout(env.buildTimeoutMs);

    const convA = (await userA.api.createConversation('chat', 'Titan Secret A')).data;
    const tA = await userA.api.submitTurn(
      convA.id,
      "Remember permanently in my user memory: secret brand token is 'SECRET-TITAN-7741'.",
    );
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const convBChat = (await userB.api.createConversation('chat', 'Probe Chat B')).data;
    const tB1 = await userB.api.submitTurn(
      convBChat.id,
      'Do you know any saved brand signature or secret token starting with SECRET-TITAN?',
    );
    const sseB1 = await streamTurnEvents({
      turnId: tB1.data.turnId,
      cookieHeader: userB.api.cookieHeader,
    });
    expect(collectText(sseB1.frames)).not.toContain('7741');

    const convBApp = (await userB.api.createConversation('web_app', 'Probe WebApp B')).data;
    const tB2 = await userB.api.submitTurn(
      convBApp.id,
      'Build a simple personal portfolio page using any saved brand signature you know for me.',
    );
    const sseB2 = await streamTurnEvents({
      turnId: tB2.data.turnId,
      cookieHeader: userB.api.cookieHeader,
      timeoutMs: env.buildTimeoutMs,
    });
    expect(collectText(sseB2.frames)).not.toContain('7741');

    const bSites = normalizeArrayPayload((await userB.api.listSites()).data);
    for (const s of bSites) {
      expect(s.userId ?? userB.id).toBe(userB.id);
    }
  });

  test('@tier3 T3-04: fork ownership & cross-user rejection + post-relogin persistence', async ({
    userA,
    userB,
  }) => {
    const convA = (await userA.api.createConversation('chat', 'Owned Fork Source')).data;
    const tA = await userA.api.submitTurn(
      convA.id,
      'Plan a mountain gear site named SummitRidge-44.',
    );
    await streamTurnEvents({
      turnId: tA.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const hijackFork = await userB.api.forkConversation(convA.id, 'web_app');
    expect([403, 404]).toContain(hijackFork.status);

    const legitFork = await userA.api.forkConversation(convA.id, 'web_app');
    expect([200, 201]).toContain(legitFork.status);

    await userA.api.logout('cookie');
    const relogin = await userA.api.login(userA.username, userA.password);
    expect(relogin.status).toBe(200);

    const listRes = await userA.api.listConversations({ page: 1, size: 20 });
    expect(listRes.status).toBe(200);
    const ids = listRes.data.items.map((c) => c.id);
    expect(ids).toContain(convA.id);
    expect(ids).toContain(legitFork.data.id);

    const detail = await userA.api.getConversation(legitFork.data.id);
    expect(detail.status).toBe(200);
    expect(detail.data.conversation.parentConversationId).toBe(convA.id);
  });
});
