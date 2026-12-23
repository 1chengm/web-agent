package com.mcc.webagent.agent.sandbox;

import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxErrorCode;
import io.agentscope.harness.agent.sandbox.SandboxException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

/**
 * AgentRun 沙箱底层文件传输协作者（独立于 {@link BoundedAgentRunSandbox} 生命周期逻辑）：
 * 封装分片二进制上传/下载、归档解压与临时文件清理，便于后续平滑替换为 DataPlane 原生 HTTP 文件端点。
 *
 * @author web-agent
 * @since 2026-12-22
 */
final class AgentRunTransferSupport {

    /**
     * 单片下载原始字节上限：AgentRunSandbox.doExec() 在 524,288 字符处截断 stdout，
     * 360 KiB 原始字节经 Base64 编码后为 491,520 字符（叠加头部仍留 >32 KiB 安全余量），不可盲目继续放大。
     */
    static final int DOWNLOAD_CHUNK_BYTES = 360 * 1024;
    /**
     * 单片上传原始字节上限：Linux 单 argv 上限 MAX_ARG_STRLEN = 131,072 字节（128 KiB），
     * 84 KiB 原始字节经 Base64 编码后为 114,688 字符（叠加命令与路径约 115 KiB，留 >16 KiB 安全余量）。
     */
    static final int UPLOAD_CHUNK_BYTES = 84 * 1024;
    static final int MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024;
    static final int TRANSFER_TIMEOUT_SECONDS = 120;

    private static final String PYTHON_READ_CHUNK_SCRIPT = """
            import base64, os, sys
            p, off, ln = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
            if not os.path.isfile(p):
                sys.stderr.write('NOT_FOUND:' + p); sys.exit(2)
            sz = os.path.getsize(p)
            with open(p, 'rb') as f:
                f.seek(off); data = f.read(ln)
            eof = 1 if off + len(data) >= sz else 0
            sys.stdout.write(f'{sz}:{eof}:' + base64.b64encode(data).decode('ascii'))
            """;

    private static final String PYTHON_WRITE_CHUNK_SCRIPT = """
            import base64, os, sys
            p, mode, payload = sys.argv[1], sys.argv[2], sys.argv[3]
            parent = os.path.dirname(p)
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(p, mode) as f:
                if payload:
                    f.write(base64.b64decode(payload))
            """;

    private AgentRunTransferSupport() {
    }

    static void uploadFile(Sandbox delegate, String workspaceRoot, String remotePath, byte[] content) throws Exception {
        if (content == null) {
            throw new IllegalArgumentException("File content must not be null");
        }
        String target = resolveRemotePath(workspaceRoot, remotePath);
        if (content.length == 0) {
            execWriteChunk(delegate, target, "wb", "");
            return;
        }
        Base64.Encoder encoder = Base64.getEncoder();
        for (int offset = 0; offset < content.length; offset += UPLOAD_CHUNK_BYTES) {
            int len = Math.min(UPLOAD_CHUNK_BYTES, content.length - offset);
            byte[] slice = (offset == 0 && len == content.length)
                    ? content
                    : Arrays.copyOfRange(content, offset, offset + len);
            execWriteChunk(delegate, target, offset == 0 ? "wb" : "ab", encoder.encodeToString(slice));
        }
    }

    static byte[] downloadFile(Sandbox delegate, String workspaceRoot, String remotePath) throws Exception {
        String target = resolveRemotePath(workspaceRoot, remotePath);
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        Base64.Decoder decoder = Base64.getDecoder();
        long offset = 0;
        while (true) {
            String cmd = "python3 -c " + SandboxArchivePolicy.shellSingleQuote(PYTHON_READ_CHUNK_SCRIPT)
                    + " " + SandboxArchivePolicy.shellSingleQuote(target)
                    + " " + offset + " " + DOWNLOAD_CHUNK_BYTES;
            ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
            if (!res.ok()) {
                throw new IOException("AgentRun file download failed for " + target + ": " + res.combinedOutput());
            }
            String payload = res.stdout() != null ? res.stdout().trim() : "";
            int c1 = payload.indexOf(':');
            int c2 = c1 >= 0 ? payload.indexOf(':', c1 + 1) : -1;
            if (c1 < 0 || c2 < 0) {
                throw new IOException("Malformed chunk header while downloading " + target);
            }
            long totalSize = Long.parseLong(payload.substring(0, c1));
            if (totalSize > MAX_DOWNLOAD_BYTES) {
                throw new IOException("File exceeds AgentRun download limit (" + MAX_DOWNLOAD_BYTES
                        + " bytes): " + target + " (" + totalSize + " bytes)");
            }
            boolean eof = "1".equals(payload.substring(c1 + 1, c2));
            String b64 = payload.substring(c2 + 1);
            if (!b64.isEmpty()) {
                byte[] decoded = decoder.decode(b64);
                out.write(decoded);
                offset += decoded.length;
            }
            if (eof || b64.isEmpty()) {
                break;
            }
        }
        return out.toByteArray();
    }

    static void extractArchiveToWorkspace(
            Sandbox delegate, String workspaceRoot, byte[] archiveBytes,
            String tmpArchivePath, String tarExtractFlags,
            int timeoutSeconds, SandboxErrorCode errorCode) throws Exception {
        uploadFile(delegate, workspaceRoot, tmpArchivePath, archiveBytes);
        try {
            String cmd = "set -e\nmkdir -p " + SandboxArchivePolicy.shellSingleQuote(workspaceRoot)
                    + "\ntar " + tarExtractFlags + " " + tmpArchivePath
                    + " -C " + SandboxArchivePolicy.shellSingleQuote(workspaceRoot);
            ExecResult res = delegate.exec(null, cmd, timeoutSeconds);
            if (!res.ok()) {
                throw new SandboxException.SandboxRuntimeException(
                        errorCode, "AgentRun archive extract failed: " + res.combinedOutput());
            }
        } finally {
            removeQuietly(delegate, tmpArchivePath);
        }
    }

    static void removeQuietly(Sandbox delegate, String remotePath) {
        try {
            delegate.exec(null, "rm -f " + remotePath, 15);
        } catch (Exception ignored) {
            // 临时归档清理失败不影响主流程
        }
    }

    static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, raw.length / 4));
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    static long parseLastLineLong(String stdout) {
        if (stdout == null || stdout.isBlank()) {
            return 0L;
        }
        String[] lines = stdout.trim().split("\\R");
        return Long.parseLong(lines[lines.length - 1].trim());
    }

    static String resolveRemotePath(String workspaceRoot, String remotePath) {
        if (remotePath == null || remotePath.isBlank()) {
            throw new IllegalArgumentException("Remote path must not be blank");
        }
        String unix = remotePath.trim().replace('\\', '/');
        String candidate = unix.startsWith("/") ? unix : workspaceRoot + "/" + unix;
        String normalized = Path.of(candidate).normalize().toString().replace('\\', '/');
        return normalized.startsWith("/") ? normalized : "/" + normalized;
    }

    private static void execWriteChunk(Sandbox delegate, String target, String mode, String base64Payload)
            throws Exception {
        String cmd = "python3 -c " + SandboxArchivePolicy.shellSingleQuote(PYTHON_WRITE_CHUNK_SCRIPT)
                + " " + SandboxArchivePolicy.shellSingleQuote(target)
                + " " + SandboxArchivePolicy.shellSingleQuote(mode)
                + " " + SandboxArchivePolicy.shellSingleQuote(base64Payload);
        ExecResult res = delegate.exec(null, cmd, TRANSFER_TIMEOUT_SECONDS);
        if (!res.ok()) {
            throw new IOException("AgentRun file upload failed for " + target + ": " + res.combinedOutput());
        }
    }
}
