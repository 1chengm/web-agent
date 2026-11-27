package com.mcc.webagent.common.util;

import org.springframework.beans.BeanUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * 基于 Spring {@link BeanUtils#copyProperties} 的空安全对象属性拷贝工具类。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public final class BeanCopyUtils {

    private BeanCopyUtils() {
    }

    /**
     * 将源对象的同名属性拷贝到新创建的目标对象实例中；若源对象为空则直接返回 {@code null}。
     *
     * @param source         源对象
     * @param targetSupplier 目标对象工厂方法
     * @param <T>            目标对象类型
     * @return 完成属性拷贝的目标对象，源对象为空时返回 {@code null}
     */
    public static <T> T copy(Object source, Supplier<T> targetSupplier) {
        if (source == null) {
            return null;
        }
        T target = targetSupplier.get();
        BeanUtils.copyProperties(source, target);
        return target;
    }

    /**
     * 批量拷贝集合内每个非空元素的同名属性到目标类型列表。
     *
     * @param sourceList     源对象列表
     * @param targetSupplier 目标对象工厂方法
     * @param <S>            源对象类型
     * @param <T>            目标对象类型
     * @return 拷贝后的目标列表（源列表为空时返回不可变空列表）
     */
    public static <S, T> List<T> copyList(List<S> sourceList, Supplier<T> targetSupplier) {
        if (sourceList == null || sourceList.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<>(sourceList.size());
        for (S source : sourceList) {
            if (source != null) {
                result.add(copy(source, targetSupplier));
            }
        }
        return result;
    }
}
