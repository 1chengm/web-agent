package com.mcc.webagent.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 站点源码目录树递归节点视图对象（对应 {@code GET /api/sites/{siteId}/files}）。
 *
 * @author web-agent
 * @since 2026-11-24
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FileTreeNodeVO {

    /**
     * 文件或目录名称。
     */
    private String name;

    /**
     * 使用正斜杠分隔的相对路径。
     */
    private String path;

    /**
     * 节点类型（{@code file} 或 {@code directory}）。
     */
    private String type;

    /**
     * 文件字节大小（目录节点为 {@code null}）。
     */
    private Long size;

    /**
     * 子节点列表（文件节点为 {@code null}）。
     */
    private List<FileTreeNodeVO> children;
}
