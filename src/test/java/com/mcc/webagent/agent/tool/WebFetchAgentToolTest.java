package com.mcc.webagent.agent.tool;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebFetchAgentToolTest {

    @Test
    void blocksPrivateLoopbackMetadataAndNonHttpSchemes() throws Exception {
        assertThatThrownBy(() -> WebFetchAgentTool.parseAndValidatePublicUri("file:///etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http");
        assertThatThrownBy(() -> WebFetchAgentTool.parseAndValidatePublicUri("http://localhost:8080/actuator"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("本地或内网");
        assertThatThrownBy(() -> WebFetchAgentTool.parseAndValidatePublicUri("http://127.0.0.1/secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WebFetchAgentTool.parseAndValidatePublicUri("http://169.254.169.254/latest/meta-data"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(WebFetchAgentTool.isBlockedAddress(InetAddress.getByName("10.0.0.5"))).isTrue();
        assertThat(WebFetchAgentTool.isBlockedAddress(InetAddress.getByName("192.168.1.10"))).isTrue();
        assertThat(WebFetchAgentTool.isBlockedAddress(InetAddress.getByName("100.64.0.1"))).isTrue();
        assertThat(WebFetchAgentTool.isBlockedAddress(InetAddress.getByName("8.8.8.8"))).isFalse();
    }

    @Test
    void extractsCleanTitleAndReadableTextFromHtml() {
        String html = """
                <html>
                  <head>
                    <title>阿里云百炼 · 联网搜索</title>
                    <style>body { color: red; }</style>
                    <script>console.log('noise');</script>
                  </head>
                  <body>
                    <h1>联网搜索指南</h1>
                    <p>支持 &amp; 实时检索与网页参考。</p>
                  </body>
                </html>
                """;
        String out = WebFetchAgentTool.extractReadableContent("https://example.com/doc", "text/html", html, 2000);
        assertThat(out)
                .contains("URL: https://example.com/doc")
                .contains("Title: 阿里云百炼 · 联网搜索")
                .contains("联网搜索指南")
                .contains("支持 & 实时检索与网页参考。")
                .doesNotContain("console.log")
                .doesNotContain("color: red");
    }
}
