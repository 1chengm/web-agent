/**
 * Accessible clipboard copy helper with legacy fallback and VoiceOver repeat-announcement support.
 */
let lastAnnounced = '';

function legacyCopy(text: string): boolean {
  if (typeof document === 'undefined') return false;
  const previousFocus = document.activeElement as HTMLElement | null;
  const field = document.createElement('textarea');
  field.value = text;
  field.setAttribute('readonly', '');
  field.style.cssText = 'position:fixed;inset-block-start:0;opacity:0';
  document.body.append(field);
  field.select();
  try {
    return typeof document.execCommand === 'function' && document.execCommand('copy');
  } catch {
    return false;
  } finally {
    field.remove();
    previousFocus?.focus?.({ preventScroll: true });
  }
}

export async function copyTextToClipboard(text: string): Promise<boolean> {
  if (!text) return false;
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // Fall through to legacyCopy fallback
  }
  return legacyCopy(text);
}

/**
 * Append a non-breaking space when an announcement repeats consecutively so
 * VoiceOver announces repeat copies from the same role="status" live region.
 */
export function buildCopyAnnouncement(ok: boolean): string {
  let message = ok ? '已复制' : '复制失败';
  if (message === lastAnnounced) {
    message += '\u00A0';
  }
  lastAnnounced = message;
  return message;
}
