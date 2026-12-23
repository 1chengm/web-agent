package com.mcc.webagent.common.util;

/**
 * Token 配额计费折算纯工具：
 * 缓存命中读取（{@code cachedTokens}）按折扣系数（默认 {@code 0.2x}）计费，
 * 未缓存输入与全部输出（含思考子集）按 {@code 1.0x} 计费。
 *
 * @author web-agent
 * @since 2026-12-23
 */
public final class QuotaBillingUtils {

    public static final double DEFAULT_CACHE_READ_DISCOUNT = 0.2d;

    private QuotaBillingUtils() {
    }

    /**
     * 计算单轮或累计应计费 Token 数。
     *
     * @param promptTokens      输入总 Token（包含缓存读取子集）
     * @param cachedTokens      缓存读取命中 Token（{@code promptTokens} 的子集）
     * @param completionTokens  输出总 Token（包含思考推理子集）
     * @param cacheReadDiscount 缓存读取折扣系数（如 {@code 0.2}，越界时自动夹逼到 {@code [0.0, 1.0]}）
     * @return 非负计费 Token 数
     */
    public static long calculateBilledTokens(
            int promptTokens, int cachedTokens, int completionTokens, double cacheReadDiscount) {
        long safePrompt = Math.max(0L, promptTokens);
        long safeCached = Math.min(safePrompt, Math.max(0L, cachedTokens));
        long safeCompletion = Math.max(0L, completionTokens);
        double discount = Math.max(0.0d, Math.min(1.0d, cacheReadDiscount));

        long uncachedInput = safePrompt - safeCached;
        long discountedCache = Math.round(safeCached * discount);
        return Math.max(0L, uncachedInput + discountedCache + safeCompletion);
    }
}
