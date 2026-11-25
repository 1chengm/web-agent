import { expect, test } from '../helpers/authFixtures.ts';
import { env } from '../helpers/env.ts';

test.describe('@tier2 Area 2: Site Authz & Nginx Boundary Security', () => {
  test('@tier2 site-authz-sec: cross-user X-Original-URI returns 401 (never 302)', async ({
    userA,
    userB,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const res = await userA.api.checkSiteAuthzDirect(`/sites/${userB.id}/1/`);
    expect(res.status).toBe(401);
    expect(res.headers.get('location')).toBeNull();
  });

  test('@tier2 site-authz-sec: cross-user preview X-Original-URI returns 401', async ({
    userA,
    userB,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const res = await userA.api.checkSiteAuthzDirect(`/sites-preview/${userB.id}/1/v1/`);
    expect(res.status).toBe(401);
    expect(res.headers.get('location')).toBeNull();
  });

  test('@tier2 site-authz-sec: malformed, missing, or traversal X-Original-URI returns 401', async ({
    userA,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const missing = await userA.api.checkSiteAuthzDirect(undefined);
    expect(missing.status).toBe(401);

    const apiPath = await userA.api.checkSiteAuthzDirect('/api/sites');
    expect(apiPath.status).toBe(401);

    const traversal = await userA.api.checkSiteAuthzDirect(`/sites/../${userA.id}/1/`);
    expect(traversal.status).toBe(401);

    const nonNumericSite = await userA.api.checkSiteAuthzDirect(`/sites/${userA.id}/abc/`);
    expect(nonNumericSite.status).toBe(401);
  });

  test('@tier2 site-authz-sec: prefix-spoofed userId (e.g. uid=1 vs uid=10) is rejected with 401', async ({
    userA,
  }) => {
    test.skip(!env.backendUrl, 'BACKEND_URL unset; direct /internal/site-authz skipped');

    const spoofUid = `${userA.id}0`;
    const res = await userA.api.checkSiteAuthzDirect(`/sites/${spoofUid}/1/`);
    expect(res.status).toBe(401);
    expect(res.headers.get('location')).toBeNull();
  });

  test('@tier2 site-authz-sec: Nginx blocks external /internal/site-authz probing with 404', async ({
    userA,
  }) => {
    const r1 = await userA.api.request('GET', '/internal/site-authz', {
      authMode: 'cookie',
      redirect: 'manual',
    });
    expect(r1.status).toBe(404);

    const r2 = await userA.api.request('GET', '/internal/anything', {
      authMode: 'cookie',
      redirect: 'manual',
    });
    expect(r2.status).toBe(404);
  });
});
