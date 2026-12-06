package com.mcc.webagent.channel.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ImPlainTextFormatter} 单元测试：验证 QQ/飞书出站纯文本剥离 Markdown 语法且完整保留 URL。
 *
 * @author mcc
 * @since 2026-12-06
 */
class ImPlainTextFormatterTest {

    @Test
    void stripsMarkdownFormattingWhilePreservingUrlsAndCleanBullets() {
        String raw = """
                ### 战果回顾

                **1️⃣ 发起两个教学任务 (16:02) **
                - **#1 PPT**: 高中数学「三角函数」教学 PPT，约 20 页
                - **#2 网站**: `build_and_preview_site` 构建中

                📎 [三角函数与解三角形专题.pptx](https://www.epsilon.beauty/api/artifacts/20/public-download/1796631001/sig_a_b/ppt-20.pptx)

                ```json
                {"status":"ready"}
                ```



                总结：**PPT 已交付（钴蓝 v3）**，~~旧版本~~已替换。
                """;

        String formatted = ImPlainTextFormatter.format(raw);

        assertThat(formatted)
                .doesNotContain("**")
                .doesNotContain("###")
                .doesNotContain("```")
                .doesNotContain("`")
                .doesNotContain("~~")
                .doesNotContain("](")
                .contains("战果回顾")
                .contains("1️⃣ 发起两个教学任务 (16:02)")
                .contains("• #1 PPT: 高中数学「三角函数」教学 PPT，约 20 页")
                .contains("• #2 网站: build_and_preview_site 构建中")
                .contains("三角函数与解三角形专题.pptx：https://www.epsilon.beauty/api/artifacts/20/public-download/1796631001/sig_a_b/ppt-20.pptx")
                .contains("总结：PPT 已交付（钴蓝 v3），旧版本已替换。");
    }

    @Test
    void preservesBareUrlsContainingUnderscores() {
        String raw = "下载链接：https://www.epsilon.beauty/api/files/view/ppt/my__file__name.pptx";
        assertThat(ImPlainTextFormatter.format(raw)).isEqualTo(raw);
    }
}
