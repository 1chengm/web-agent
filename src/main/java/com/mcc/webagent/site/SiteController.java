package com.mcc.webagent.site;

import com.mcc.webagent.auth.AuthenticatedUser;
import com.mcc.webagent.common.ApiException;
import com.mcc.webagent.common.constant.SiteConsts;
import com.mcc.webagent.site.dto.PublishSiteDTO;
import com.mcc.webagent.site.dto.RollbackSiteDTO;
import com.mcc.webagent.site.vo.DeployVersionVO;
import com.mcc.webagent.site.vo.FileTreeNodeVO;
import com.mcc.webagent.site.vo.PublishResultVO;
import com.mcc.webagent.site.vo.SiteFileContentVO;
import com.mcc.webagent.site.vo.SiteVO;
import com.mcc.webagent.site.vo.SourceZipVO;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
public class SiteController {

    private final SiteService siteService;
    private final PublishService publishService;
    private final SiteCodeService siteCodeService;

    public SiteController(SiteService siteService, PublishService publishService, SiteCodeService siteCodeService) {
        this.siteService = siteService;
        this.publishService = publishService;
        this.siteCodeService = siteCodeService;
    }

    @GetMapping
    public ResponseEntity<List<SiteVO>> listSites(@AuthenticationPrincipal AuthenticatedUser user) {
        return ResponseEntity.ok(siteService.listSites(requireUser(user).id()));
    }

    @GetMapping("/{siteId}")
    public ResponseEntity<SiteVO> getSite(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId) {
        return ResponseEntity.ok(siteService.getSite(requireUser(user).id(), siteId));
    }

    @GetMapping("/{siteId}/versions")
    public ResponseEntity<List<DeployVersionVO>> listVersions(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId) {
        return ResponseEntity.ok(siteService.listVersions(requireUser(user).id(), siteId));
    }

    @GetMapping("/{siteId}/files")
    public ResponseEntity<List<FileTreeNodeVO>> listFiles(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId,
            @RequestParam("version") int version) {
        return ResponseEntity.ok(siteCodeService.listFiles(requireUser(user).id(), siteId, version));
    }

    @GetMapping("/{siteId}/file")
    public ResponseEntity<SiteFileContentVO> readFile(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId,
            @RequestParam("version") int version,
            @RequestParam("path") String path) {
        return ResponseEntity.ok(siteCodeService.readFile(requireUser(user).id(), siteId, version, path));
    }

    @GetMapping("/{siteId}/download")
    public ResponseEntity<byte[]> downloadSourceZip(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId,
            @RequestParam("version") int version) {
        SourceZipVO archive = siteCodeService.downloadSourceZip(requireUser(user).id(), siteId, version);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(archive.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, SiteConsts.ZIP_CACHE_CONTROL)
                .contentType(MediaType.parseMediaType(SiteConsts.ZIP_CONTENT_TYPE))
                .contentLength(archive.bytes().length)
                .body(archive.bytes());
    }

    @PostMapping("/{siteId}/publish")
    public ResponseEntity<PublishResultVO> publish(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId,
            @RequestBody(required = false) PublishSiteDTO request) {
        Integer version = request != null ? request.getVersion() : null;
        return ResponseEntity.ok(publishService.publish(requireUser(user).id(), siteId, version));
    }

    @PostMapping("/{siteId}/rollback")
    public ResponseEntity<PublishResultVO> rollback(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable Long siteId,
            @RequestBody(required = false) RollbackSiteDTO request) {
        Integer version = request != null ? request.getVersion() : null;
        return ResponseEntity.ok(publishService.rollback(requireUser(user).id(), siteId, version));
    }

    private static AuthenticatedUser requireUser(AuthenticatedUser user) {
        if (user == null) {
            throw ApiException.unauthorized("Unauthorized");
        }
        return user;
    }
}
