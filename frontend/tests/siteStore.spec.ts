import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { useSiteStore } from '@/stores/site';
import { normalizeFileTree, pickDefaultFilePath } from '@/utils/fileTree';

function jsonRes(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('useSiteStore & src/utils/fileTree.ts', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('hydrateFromConversation() opens canvas for web_app with latestArtifact or site.previewVersion and keeps closed for chat', () => {
    const siteStore = useSiteStore();

    siteStore.hydrateFromConversation(
      {
        id: 1,
        mode: 'chat',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'Chat',
        sessionId: 'chat-1',
        lastMessageAt: '',
        messageCount: 0,
      },
      null,
      null,
      7,
    );
    expect(siteStore.isCanvasOpen).toBe(false);

    fetchMock.mockResolvedValue(jsonRes(200, {}));
    siteStore.hydrateFromConversation(
      {
        id: 2,
        mode: 'task',
        parentConversationId: null,
        forkFromMessageId: null,
        title: 'Cafe App',
        sessionId: 'chat-2',
        siteId: 15,
        lastMessageAt: '',
        messageCount: 2,
      },
      {
        artifactId: 42,
        kind: 'web_app',
        status: 'READY',
        version: 2,
        previewUrl: '/sites-preview/7/15/v2',
      },
      {
        id: 15,
        userId: 7,
        title: 'Cafe App',
        currentVersion: 1,
        previewVersion: 2,
        status: 'READY',
      },
      7,
    );

    expect(siteStore.isCanvasOpen).toBe(true);
    expect(siteStore.activePreviewVersion).toBe(2);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v2/');
  });

  it('selectPreviewVersion() switches activePreviewVersion and trailing-slash preview URL', () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Cafe App',
      currentVersion: 1,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.selectPreviewVersion(1);
    expect(siteStore.activePreviewVersion).toBe(1);
    expect(siteStore.activePreviewUrl).toBe('/sites-preview/7/15/v1/');
  });

  it('ensureCodeLoaded() lazy-loads /files and /file with caching and normalizes nested & flat file trees', async () => {
    const flatNormalized = normalizeFileTree([
      'package.json',
      'src/main.ts',
      'src/App.vue',
    ]);
    expect(flatNormalized[0]).toMatchObject({ name: 'src', type: 'directory' });
    expect(pickDefaultFilePath(flatNormalized)).toBe('src/App.vue');

    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Cafe App',
      currentVersion: 2,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes('/api/sites/15/files?version=2')) {
        return Promise.resolve(
          jsonRes(200, {
            tree: [
              {
                name: 'src',
                path: 'src',
                type: 'dir',
                children: [
                  { name: 'App.vue', path: 'src/App.vue', type: 'file' },
                ],
              },
              { name: 'package.json', path: 'package.json', type: 'file' },
            ],
          }),
        );
      }
      if (url.includes('/api/sites/15/files/content?version=2&path=src%2FApp.vue')) {
        return Promise.resolve(
          jsonRes(200, { path: 'src/App.vue', content: '<template>Hi</template>' }),
        );
      }
      return Promise.resolve(jsonRes(404, {}));
    });

    siteStore.setActiveTab('code');
    await vi.waitFor(() => {
      expect(siteStore.selectedFileContent).toBe('<template>Hi</template>');
    });

    // Cached second access does not re-fetch
    await siteStore.selectFile('src/App.vue');
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('publishVersion() and rollbackToVersion() update site.currentVersion and handle API errors gracefully', async () => {
    const siteStore = useSiteStore();
    siteStore.site = {
      id: 15,
      userId: 7,
      title: 'Cafe App',
      currentVersion: null,
      previewVersion: 2,
      status: 'READY',
    };
    siteStore.activePreviewVersion = 2;

    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.endsWith('/publish')) {
        return Promise.resolve(
          jsonRes(200, {
            siteId: 15,
            currentVersion: 2,
            publishUrl: '/sites/7/15/',
          }),
        );
      }
      if (url.endsWith('/rollback')) {
        return Promise.resolve(
          jsonRes(200, {
            siteId: 15,
            currentVersion: 1,
            publishUrl: '/sites/7/15/',
          }),
        );
      }
      if (url.endsWith('/api/sites/15')) {
        return Promise.resolve(jsonRes(200, siteStore.site));
      }
      if (url.endsWith('/api/sites/15/versions')) {
        return Promise.resolve(jsonRes(200, []));
      }
      return Promise.resolve(jsonRes(500, { message: 'Server error' }));
    });

    const pubOk = await siteStore.publishVersion(2);
    expect(pubOk).toBe(true);
    expect(siteStore.site.currentVersion).toBe(2);
    expect(siteStore.resolvedPublishUrl).toBe('/sites/7/15/');

    const rbOk = await siteStore.rollbackToVersion(1);
    expect(rbOk).toBe(true);
    expect(siteStore.site.currentVersion).toBe(1);

    // Error path without uncaught rejection
    fetchMock.mockResolvedValueOnce(jsonRes(500, { message: 'Publish failed' }));
    const errRes = await siteStore.publishVersion(2);
    expect(errRes).toBe(false);
    expect(siteStore.actionError).toBe('Publish failed');
  });
});
