import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  apiRequest,
  configureApiClient,
  resetApiClientHooks,
} from '@/api/client';

function makeJsonResponse(
  status: number,
  body: unknown,
  contentType = 'application/json',
): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

describe('src/api/client.ts', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    resetApiClientHooks();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    resetApiClientHooks();
  });

  it('always passes credentials: include on GET and POST requests', async () => {
    fetchMock.mockResolvedValueOnce(makeJsonResponse(200, { ok: true }));
    await apiRequest('/api/test');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [, init] = fetchMock.mock.calls[0];
    expect(init?.credentials).toBe('include');

    fetchMock.mockResolvedValueOnce(makeJsonResponse(200, { id: 1 }));
    await apiRequest('/api/test', { method: 'POST', body: { name: 'a' } });
    const [, postInit] = fetchMock.mock.calls[1];
    expect(postInit?.credentials).toBe('include');
    expect(postInit?.body).toBe(JSON.stringify({ name: 'a' }));
  });

  it('injects Authorization Bearer token when configured and omits it when null', async () => {
    configureApiClient({ getToken: () => 'jwt-abc-123' });
    fetchMock.mockResolvedValueOnce(makeJsonResponse(200, { id: 1 }));
    await apiRequest('/api/protected');

    const headersWithToken = new Headers(fetchMock.mock.calls[0][1]?.headers);
    expect(headersWithToken.get('Authorization')).toBe('Bearer jwt-abc-123');

    configureApiClient({ getToken: () => null });
    fetchMock.mockResolvedValueOnce(makeJsonResponse(200, { id: 2 }));
    await apiRequest('/api/protected');

    const headersWithoutToken = new Headers(fetchMock.mock.calls[1][1]?.headers);
    expect(headersWithoutToken.has('Authorization')).toBe(false);
  });

  it('unwraps Result<T> envelopes and passes raw DTOs untouched', async () => {
    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(200, { code: 0, message: 'ok', data: { id: 7, nickname: 'alice' } }),
    );
    const wrapped = await apiRequest<{ id: number; nickname: string }>('/api/users/profile');
    expect(wrapped).toEqual({ id: 7, nickname: 'alice' });

    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(200, { id: 8, nickname: 'bob' }),
    );
    const rawDto = await apiRequest<{ id: number; nickname: string }>('/api/users/profile');
    expect(rawDto).toEqual({ id: 8, nickname: 'bob' });
  });

  it('extracts RFC 9457 ProblemDetail and custom error messages while preserving 409 status', async () => {
    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(
        409,
        {
          type: 'about:blank',
          title: 'Conflict',
          status: 409,
          detail: 'Active turn already running',
        },
        'application/problem+json',
      ),
    );

    await expect(apiRequest('/api/chat/turns', { method: 'POST', body: {} })).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError &&
        err.status === 409 &&
        err.message === 'Active turn already running',
    );

    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(400, { error: 'Bad request payload' }),
    );
    await expect(apiRequest('/api/bad')).rejects.toSatisfy(
      (err: unknown) =>
        err instanceof ApiError &&
        err.status === 400 &&
        err.message === 'Bad request payload',
    );
  });

  it('triggers onUnauthorized on 401 by default and suppresses it when skipAuthRedirect is true', async () => {
    const onUnauthorized = vi.fn();
    configureApiClient({ onUnauthorized });

    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(401, { message: 'Unauthorized' }),
    );
    await expect(apiRequest('/api/chat/conversations')).rejects.toThrow(ApiError);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);

    fetchMock.mockResolvedValueOnce(
      makeJsonResponse(401, { message: 'Bad credentials' }),
    );
    await expect(
      apiRequest('/api/users/login', { method: 'POST', skipAuthRedirect: true }),
    ).rejects.toThrow(ApiError);
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });
});
