package com.mcc.webagent.site;

import com.mcc.webagent.common.constant.SiteConsts;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DevStaticSiteController} HTML 锚点兼容脚本注入单元测试。
 *
 * @author mcc
 * @since 2026-11-26
 */
class DevStaticSiteControllerTest {

    @Test
    void injectAnchorShimIfNeededInjectsBeforeHeadCloseTag() {
        String raw = "<!doctype html><html><head><title>Cafe</title></head><body><div id=\"app\"></div></body></html>";

        String patched = DevStaticSiteController.injectAnchorShimIfNeeded(raw);

        assertTrue(patched.contains(SiteConsts.ANCHOR_SHIM_MARKER));
        assertTrue(patched.contains(SiteConsts.ANCHOR_NAVIGATION_SHIM_HTML + SiteConsts.HTML_HEAD_CLOSE_TAG));
    }

    @Test
    void injectAnchorShimIfNeededIsIdempotent() {
        String raw = "<html><head>" + SiteConsts.ANCHOR_NAVIGATION_SHIM_HTML + "</head><body></body></html>";

        String patched = DevStaticSiteController.injectAnchorShimIfNeeded(raw);

        assertEquals(raw, patched);
    }

    @Test
    void injectAnchorShimIfNeededReturnsOriginalWhenNoHeadCloseTag() {
        String raw = "<div>plain fragment</div>";

        assertEquals(raw, DevStaticSiteController.injectAnchorShimIfNeeded(raw));
    }
}
