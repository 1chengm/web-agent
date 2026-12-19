package com.mcc.webagent.controller;

import com.mcc.webagent.common.constant.SiteConstant;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.dto.SiteVersionDTO;
import com.mcc.webagent.model.dto.SourceZipDTO;
import com.mcc.webagent.model.param.SiteFileQueryParam;
import com.mcc.webagent.model.param.SiteVersionParam;
import com.mcc.webagent.model.vo.DeployVersionVO;
import com.mcc.webagent.model.vo.FileTreeNodeVO;
import com.mcc.webagent.model.vo.PublishResultVO;
import com.mcc.webagent.model.vo.SiteFileContentVO;
import com.mcc.webagent.model.vo.SiteVO;
import com.mcc.webagent.service.PublishService;
import com.mcc.webagent.service.SiteCodeService;
import com.mcc.webagent.service.SiteService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 站点管理、版本历史、源码直读与发布/回滚 REST 控制器。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/sites")
@RequiredArgsConstructor
public class SiteController {

    private final SiteService siteService;
    private final PublishService publishService;
    private final SiteCodeService siteCodeService;

    @GetMapping
    public Result<List<SiteVO>> listSites() {
        return Result.ok(siteService.listSites(UserContextUtils.requireUserId()));
    }

    @GetMapping("/{id}")
    public Result<SiteVO> getSite(@PathVariable Long id) {
        return Result.ok(siteService.getSite(UserContextUtils.requireUserId(), id));
    }

    @GetMapping("/{id}/versions")
    public Result<List<DeployVersionVO>> listVersions(@PathVariable Long id) {
        return Result.ok(siteService.listVersions(UserContextUtils.requireUserId(), id));
    }

    @GetMapping("/{id}/files")
    public Result<List<FileTreeNodeVO>> listFiles(
            @PathVariable Long id,
            @RequestParam("version") int version) {
        return Result.ok(siteCodeService.listFiles(
                new SiteVersionParam(UserContextUtils.requireUserId(), id, version)));
    }

    @GetMapping("/{id}/files/content")
    public Result<SiteFileContentVO> readFile(
            @PathVariable Long id,
            @RequestParam("version") int version,
            @RequestParam("path") String path) {
        return Result.ok(siteCodeService.readFile(
                new SiteFileQueryParam(UserContextUtils.requireUserId(), id, version, path)));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<byte[]> downloadSourceZip(
            @PathVariable Long id,
            @RequestParam("version") int version) {
        SourceZipDTO archive = siteCodeService.downloadSourceZip(
                new SiteVersionParam(UserContextUtils.requireUserId(), id, version));
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(archive.getFilename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, SiteConstant.ZIP_CACHE_CONTROL)
                .contentType(MediaType.parseMediaType(SiteConstant.ZIP_CONTENT_TYPE))
                .contentLength(archive.getBytes().length)
                .body(archive.getBytes());
    }

    @PostMapping("/{id}/publish")
    public Result<PublishResultVO> publish(
            @PathVariable Long id,
            @RequestBody(required = false) SiteVersionDTO request) {
        Integer version = request != null ? request.getVersion() : null;
        return Result.ok(publishService.publish(
                new SiteVersionParam(UserContextUtils.requireUserId(), id, version)));
    }

    @PostMapping("/{id}/rollback")
    public Result<PublishResultVO> rollback(
            @PathVariable Long id,
            @RequestBody(required = false) SiteVersionDTO request) {
        Integer version = request != null ? request.getVersion() : null;
        return Result.ok(publishService.rollback(
                new SiteVersionParam(UserContextUtils.requireUserId(), id, version)));
    }
}
