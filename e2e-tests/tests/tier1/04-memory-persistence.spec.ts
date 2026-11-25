import { expect, test } from '../helpers/authFixtures.ts';
import { env, runOptionalHook, waitForHealthy } from '../helpers/env.ts';
import { collectText, streamTurnEvents } from '../helpers/sseClient.ts';

test.describe('@tier1 Area 4: Cross-Mode User Memory & Restart Persistence', () => {
  test('@tier1 memory: user preference stated in chat mode persists into a brand-new chat conversation', async ({
    userA,
  }) => {
    const conv1 = await userA.api.createConversation('chat', 'Memory Write');
    const t1 = await userA.api.submitTurn(
      conv1.data.id,
      'Please remember permanently in your user memory: my favorite coffee brand is VelvetBean-908. Confirm you saved it.',
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');

    const conv2 = await userA.api.createConversation('chat', 'Memory Read');
    const t2 = await userA.api.submitTurn(conv2.data.id, 'What is my favorite coffee brand?');
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse2.frames).toLowerCase()).toContain('velvetbean-908');
  });

  test('@tier1 memory: user memory persists across logout and fresh re-login', async ({
    userA,
  }) => {
    const conv1 = await userA.api.createConversation('chat', 'Memory Pre-Logout');
    const t1 = await userA.api.submitTurn(
      conv1.data.id,
      'Please save permanently in user memory: my project codename is HorizonMint-512.',
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');

    const logoutRes = await userA.api.logout('cookie');
    expect(logoutRes.status).toBe(200);

    const relogin = await userA.api.login(userA.username, userA.password);
    expect(relogin.status).toBe(200);

    const conv2 = await userA.api.createConversation('chat', 'Memory Post-Login');
    const t2 = await userA.api.submitTurn(conv2.data.id, 'What is my project codename?');
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(collectText(sse2.frames).toLowerCase()).toContain('horizonmint-512');
  });

  test('@tier1 memory: cross-mode shared user memory from chat is accessible in web_app mode', async ({
    userA,
  }) => {
    const conv1 = await userA.api.createConversation('chat', 'Chat Memory Source');
    const t1 = await userA.api.submitTurn(
      conv1.data.id,
      'Save permanently in your user memory: my design studio name is NordicLoom-331.',
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');

    const conv2 = await userA.api.createConversation('web_app', 'WebApp Memory Reader');
    const t2 = await userA.api.submitTurn(
      conv2.data.id,
      'Do NOT build a site yet, just reply in text: what is my design studio name?',
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse2.frames.at(-1)?.data.finishReason).toBe('stop');
    expect(collectText(sse2.frames).toLowerCase()).toContain('nordicloom-331');
  });

  test('@tier1 memory: conversation state and user memory survive backend restart', async ({
    userA,
  }) => {
    test.skip(!env.backendRestartCmd, 'BACKEND_RESTART_CMD unset');

    const conv1 = await userA.api.createConversation('chat', 'Restart Memory Conv');
    const t1 = await userA.api.submitTurn(
      conv1.data.id,
      'Remember permanently in user memory: my studio city is Reykjavik-884.',
    );
    const sse1 = await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(sse1.frames.at(-1)?.data.finishReason).toBe('stop');

    const restartHook = await runOptionalHook(env.backendRestartCmd);
    expect(restartHook.exitCode).toBe(0);
    await waitForHealthy(env.baseUrl, 90_000);

    const relogin = await userA.api.login(userA.username, userA.password);
    expect(relogin.status).toBe(200);

    const msgs = await userA.api.getMessages(conv1.data.id, { limit: 10 });
    expect(msgs.status).toBe(200);
    expect(msgs.data.items.length).toBeGreaterThanOrEqual(2);

    const t2 = await userA.api.submitTurn(conv1.data.id, 'What city did I mention earlier?');
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(collectText(sse2.frames).toLowerCase()).toContain('reykjavik-884');

    const conv2 = await userA.api.createConversation('chat', 'Restart Memory Conv 2');
    const t3 = await userA.api.submitTurn(conv2.data.id, 'What is my studio city?');
    const sse3 = await streamTurnEvents({
      turnId: t3.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    expect(collectText(sse3.frames).toLowerCase()).toContain('reykjavik-884');
  });

  test('@tier1 memory: short-term AgentState remains isolated between separate chat conversations', async ({
    userA,
  }) => {
    const conv1 = await userA.api.createConversation('chat', 'Session Calc 1');
    const conv2 = await userA.api.createConversation('chat', 'Session Calc 2');

    const t1 = await userA.api.submitTurn(
      conv1.data.id,
      'For this single temporary calculation only (do NOT save to permanent user memory), let X = 918273. Reply OK.',
    );
    await streamTurnEvents({
      turnId: t1.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });

    const t2 = await userA.api.submitTurn(
      conv2.data.id,
      'If X was not defined in this conversation, say NOT_DEFINED.',
    );
    const sse2 = await streamTurnEvents({
      turnId: t2.data.turnId,
      cookieHeader: userA.api.cookieHeader,
    });
    const text2 = collectText(sse2.frames);
    expect(text2).not.toContain('918273');
  });
});
