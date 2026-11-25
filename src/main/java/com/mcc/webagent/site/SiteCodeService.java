package com.mcc.webagent.site;

import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import com.mcc.webagent.site.vo.SourceZipVO;

import java.nio.file.Path;
import java.util.List;

/**
 * 零容器只读源码浏览与源码归档下载服务接口：直读 {@code v{n}-src/} 不可变源码目录。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface SiteCodeService {

    /**
     * 获取指定站点与版本的源码文件树（自动排除 {@code node_modules}/{@code dist}/{@code .git}）。
     *
     * @param userId  当前用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 递归文件树列表
     */
    List<FileTreeNodeVO> listFiles(Long userId, Long siteId, int version);

    /**
     * 读取指定站点与版本的单个源码文件文本（严格防御路径穿越与软链逃逸）。
     *
     * @param userId  当前用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @param rawPath 相对文件路径
     * @return 文件路径与 UTF-8 文本内容
     */
    SiteFileContentVO readFile(Long userId, Long siteId, int version, String rawPath);

    /**
     * 打包并下载指定版本的 Vue 项目源码 ZIP（优先命中对象存储缓存，未命中则打包上传对象存储后返回）。
     *
     * @param userId  当前用户 ID
     * @param siteId  站点 ID
     * @param version 版本号
     * @return 源码 ZIP 归档 VO
     */
    SourceZipVO downloadSourceZip(Long userId, Long siteId, int version);

    /**
     * 从给定根目录安全读取相对路径文件（便于单元测试与复用）。
     *
     * @param srcRoot 源码根目录
     * @param rawPath 相对路径
     * @return 文件内容 VO
     */
    SiteFileContentVO readFileFromRoot(Path srcRoot, String rawPath);
}
