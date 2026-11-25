import type { FileTreeNode } from '@/types/site';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function sortTree(nodes: FileTreeNode[]): FileTreeNode[] {
  return nodes
    .map((node) =>
      node.type === 'directory' && node.children
        ? { ...node, children: sortTree(node.children) }
        : node,
    )
    .sort((a, b) => {
      if (a.type !== b.type) {
        return a.type === 'directory' ? -1 : 1;
      }
      return a.name.localeCompare(b.name);
    });
}

function normalizeNode(raw: unknown, parentPath = ''): FileTreeNode | null {
  if (!isRecord(raw)) return null;
  const rawType = typeof raw.type === 'string' ? raw.type.toLowerCase() : '';
  const hasChildren = Array.isArray(raw.children);
  const isDir =
    rawType === 'dir' ||
    rawType === 'directory' ||
    rawType === 'folder' ||
    (rawType === '' && hasChildren);

  const rawPath = typeof raw.path === 'string' ? raw.path.replace(/^\/+/, '') : '';
  const name =
    typeof raw.name === 'string' && raw.name.length > 0
      ? raw.name
      : rawPath.split('/').pop() ?? '';

  if (!name) return null;
  const path = rawPath || (parentPath ? `${parentPath}/${name}` : name);

  if (isDir) {
    const children = Array.isArray(raw.children)
      ? raw.children
          .map((child) => normalizeNode(child, path))
          .filter((child): child is FileTreeNode => child !== null)
      : [];
    return {
      name,
      path,
      type: 'directory',
      children,
    };
  }

  return {
    name,
    path,
    type: 'file',
    size: typeof raw.size === 'number' ? raw.size : undefined,
  };
}

function isDirectoryType(rawType: unknown): boolean {
  const t = typeof rawType === 'string' ? rawType.toLowerCase() : '';
  return t === 'dir' || t === 'directory' || t === 'folder';
}

function buildTreeFromFlatEntries(
  entries: Array<{ path: string; size?: number; isDir?: boolean }>,
): FileTreeNode[] {
  const root: FileTreeNode[] = [];

  for (const entry of entries) {
    const cleanPath = entry.path.replace(/^\/+/, '').replace(/\/+$/, '');
    if (!cleanPath) continue;
    const parts = cleanPath.split('/').filter(Boolean);
    let currentLevel = root;
    let builtPath = '';

    for (let i = 0; i < parts.length; i += 1) {
      const part = parts[i];
      builtPath = builtPath ? `${builtPath}/${part}` : part;
      const isLast = i === parts.length - 1;

      if (isLast && !entry.isDir) {
        if (!currentLevel.some((n) => n.path === builtPath && n.type === 'file')) {
          currentLevel.push({
            name: part,
            path: builtPath,
            type: 'file',
            size: entry.size,
          });
        }
      } else {
        let dir = currentLevel.find(
          (n) => n.name === part && n.type === 'directory',
        );
        if (!dir) {
          dir = {
            name: part,
            path: builtPath,
            type: 'directory',
            children: [],
          };
          currentLevel.push(dir);
        }
        if (!dir.children) dir.children = [];
        currentLevel = dir.children;
      }
    }
  }

  return sortTree(root);
}

function hasChildrenArray(item: unknown): boolean {
  return isRecord(item) && Array.isArray(item.children);
}

export function normalizeFileTree(raw: unknown): FileTreeNode[] {
  let target: unknown = raw;
  if (isRecord(raw)) {
    target = raw.tree ?? raw.files ?? raw.items ?? raw.data ?? [];
  }

  if (!Array.isArray(target) || target.length === 0) {
    return [];
  }

  if (typeof target[0] === 'string') {
    return buildTreeFromFlatEntries(
      (target as unknown[])
        .filter((item): item is string => typeof item === 'string')
        .map((path) => ({ path })),
    );
  }

  const allFlatObjects =
    !target.some(hasChildrenArray) &&
    target.every((item) => isRecord(item) && typeof item.path === 'string') &&
    target.some((item) => String((item as Record<string, unknown>).path).includes('/'));

  if (allFlatObjects) {
    return buildTreeFromFlatEntries(
      target.map((item) => {
        const rec = item as Record<string, unknown>;
        return {
          path: String(rec.path),
          size: typeof rec.size === 'number' ? rec.size : undefined,
          isDir: isDirectoryType(rec.type),
        };
      }),
    );
  }

  const nodes = target
    .map((item) => normalizeNode(item))
    .filter((node): node is FileTreeNode => node !== null);

  return sortTree(nodes);
}

export function flattenFilePaths(nodes: FileTreeNode[]): string[] {
  const paths: string[] = [];
  for (const node of nodes) {
    if (node.type === 'file') {
      paths.push(node.path);
    } else if (node.children) {
      paths.push(...flattenFilePaths(node.children));
    }
  }
  return paths;
}

export function pickDefaultFilePath(nodes: FileTreeNode[]): string | null {
  const allPaths = flattenFilePaths(nodes);
  if (allPaths.length === 0) return null;

  const preferred = [
    'src/App.vue',
    'src/main.ts',
    'index.html',
    'package.json',
    'src/style.css',
  ];

  for (const candidate of preferred) {
    if (allPaths.includes(candidate)) {
      return candidate;
    }
  }

  return allPaths[0];
}
