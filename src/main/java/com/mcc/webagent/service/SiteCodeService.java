package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.SourceZipDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.vo.FileTreeNodeVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;

import java.nio.file.Path;
import java.util.List;

/**
 * 零容器只读源码浏览与源码归档下载服务接口：直读 {@code v{n}-src/} 不可变源码目录。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface SiteCodeService {

    List<FileTreeNodeVO> listFiles(SiteVersionParam param);

    SiteFileContentVO readFile(SiteFileQueryParam param);

    SourceZipDTO downloadSourceZip(SiteVersionParam param);

    SiteFileContentVO readFileFromRoot(Path srcRoot, String rawPath);
}
