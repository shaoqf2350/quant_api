package com.quantpf.web.controller.message;

import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.json.utils.JsonUtils;
import org.dromara.system.domain.SysOssExt;
import org.dromara.system.service.ISysOssService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Admin-only adapter. Never gives browsers a bucket URL or accepts a bucket/key from clients. */
@Component
@RequiredArgsConstructor
public class ResearchMessageOss {
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final List<String> SUFFIXES = List.of(".pdf", ".txt", ".csv", ".png", ".jpg", ".jpeg");
    private final ResearchMessageStore store;
    private final ISysOssService service;

    record Attachment(long id, String name, long size, String fingerprint) {}

    Attachment requireForPublication(long id, long owner) {
        var file = authorize(id, owner, null);
        if (file == null) throw new ServiceException("附件须是该消息作者上传且属于私有存储的 PDF、文本、CSV 或图片（不超过 10 MiB）", 40311);
        return file;
    }

    Attachment authorize(long id, long owner, String fingerprint) {
        var row = store.one("""
            SELECT o.file_name,o.original_name,o.file_suffix,o.service,o.create_time,o.ext1
              FROM sys_oss o JOIN sys_oss_config c ON c.config_key=o.service
            WHERE o.oss_id=? AND o.create_by=? AND c.access_policy='0'
              AND (SELECT COUNT(*) FROM sys_oss_config configs WHERE configs.config_key=o.service)=1
            """, id, owner);
        if (row == null || !(row.get("ext1") instanceof String extJson)) return null;
        SysOssExt ext;
        try { ext = JsonUtils.parseObject(extJson, SysOssExt.class); }
        catch (RuntimeException ignored) { return null; }
        if (ext == null || Boolean.TRUE.equals(ext.getIsTemp()) || ext.getFileSize() == null
            || ext.getFileSize() <= 0 || ext.getFileSize() > MAX_BYTES) return null;
        String name = Objects.toString(row.get("original_name"), "");
        String suffix = Objects.toString(row.get("file_suffix"), "").toLowerCase(Locale.ROOT);
        String key = Objects.toString(row.get("file_name"), "");
        if (!SUFFIXES.contains(suffix) || !name.toLowerCase(Locale.ROOT).endsWith(suffix)
            || name.codePoints().anyMatch(Character::isISOControl) || key.isBlank() || row.get("create_time") == null) return null;
        String current = ResearchMessageService.hash(JsonUtils.toJsonString(List.of(id, owner, key, name,
            row.get("service").toString(), row.get("create_time").toString(), ext.getFileSize())));
        if (fingerprint != null && !current.equals(fingerprint)) return null;
        return new Attachment(id, name, ext.getFileSize(), current);
    }

    /** Called after the DB authorization transaction, so OSS I/O never holds a DB lock. */
    ResponseEntity<byte[]> download(Attachment attachment) {
        var file = service.download(attachment.id());
        var body = file.getBody();
        if (body == null || body.length != attachment.size()) throw ResearchMessageService.notFound();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, file.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
            .header("X-Content-Type-Options", "nosniff").contentLength(body.length).body(body);
    }
}
