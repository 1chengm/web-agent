import { apiDownloadBlob } from './client';

export async function fetchArtifactRawBlob(
  artifactId: number,
  fallbackFilename: string,
): Promise<{ blob: Blob; filename: string }> {
  return apiDownloadBlob(`/api/artifacts/${artifactId}/raw`, fallbackFilename);
}

export async function downloadArtifactFile(
  artifactId: number,
  fallbackFilename: string,
): Promise<void> {
  const { blob, filename } = await apiDownloadBlob(
    `/api/artifacts/${artifactId}/download`,
    fallbackFilename,
  );
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename || fallbackFilename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
