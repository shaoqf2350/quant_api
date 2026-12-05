package com.quantpf.web.controller;

import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.seminar.SeminarResultPayload;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.oss.client.OssClient;
import org.dromara.common.oss.enums.AccessPolicy;
import org.dromara.common.oss.exception.S3StorageException;
import org.dromara.common.oss.factory.OssFactory;
import org.dromara.common.oss.model.Options;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Function;

/** Connects the research module to the configured private OSS client, without exposing signed bucket URLs. */
@Component
public class PrivateSeminarArtifactStorage implements SeminarArtifactStorage {
    private final JdbcTemplate jdbc;
    private final Function<String, OssClient> clients;
    private final String writeConfig;

    @Autowired
    public PrivateSeminarArtifactStorage(JdbcTemplate jdbc,
            @Value("${quantpf.research.seminar.artifact-oss-key:}") String writeConfig) {
        this(jdbc, OssFactory::instance, writeConfig);
    }

    PrivateSeminarArtifactStorage(JdbcTemplate jdbc, Function<String, OssClient> clients, String writeConfig) {
        this.jdbc = jdbc;
        this.clients = clients;
        this.writeConfig = writeConfig;
    }

    @Override
    public Staged stage(String objectKey, byte[] bytes, String mime) {
        if (writeConfig.isBlank() || !configIsPrivate(writeConfig)) throw unavailable();
        var client = clients.apply(writeConfig);
        if (!client.verifyConfig(c -> AccessPolicy.PRIVATE.equals(c.accessControlPolicyConfig().accessPolicy()))) throw unavailable();
        try {
            var uploaded = client.upload(objectKey, bytes, Options.builder().setContentType(mime));
            if (!objectKey.equals(uploaded.key())) throw unavailable();
            byte[] stored = readBytes(client, objectKey, bytes.length);
            if (stored == null || !SeminarResultPayload.hash(bytes).equals(SeminarResultPayload.hash(stored))) throw unavailable();
            return new Staged(writeConfig, objectKey, uploaded.url(), mime, bytes.length);
        } catch (S3StorageException | UncheckedIOException ex) {
            throw unavailable();
        }
    }

    @Override
    public void register(long ossId, long owner, Staged staged) {
        if (!writeConfig.equals(staged.service()) || !configIsPrivate(writeConfig)) throw unavailable();
        String suffix = suffixOf(staged.key());
        if (suffix == null) {
            // 兜底：保持旧行为（无后缀的 key 仍按 mime 落 .json/.md）
            suffix = "application/json".equals(staged.mime()) ? ".json" : ".md";
        }
        if (jdbc.update("""
            INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
            VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',?,'contentType',?),?,UTC_TIMESTAMP(3))
            """, ossId, staged.key(), "seminar-" + ossId + suffix, suffix, staged.url(), staged.service(), staged.size(), staged.mime(), owner) != 1) throw unavailable();
    }

    /**
     * 从对象键推导文件后缀（唯一真源是 objectKey，4B 下载也用它）。
     *
     * <p>取最后一个 {@code .} 之后的 1..8 位 {@code [a-z0-9]}，统一小写；
     * 不满足则返回 {@code null}，由调用方按旧行为兜底。</p>
     *
     * @param objectKey 对象键
     * @return 形如 {@code .md} 的后缀，或 {@code null}
     */
    static String suffixOf(String objectKey) {
        if (objectKey == null) {
            return null;
        }
        int dot = objectKey.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        String body = objectKey.substring(dot + 1);
        if (body.isEmpty() || body.length() > 8) {
            return null;
        }
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (!ok) {
                return null;
            }
        }
        return "." + body.toLowerCase(java.util.Locale.ROOT);
    }

    private boolean configIsPrivate(String config) {
        return jdbc.queryForList("SELECT access_policy FROM sys_oss_config WHERE config_key=?", String.class, config).equals(java.util.List.of("0"));
    }

    @Override
    public byte[] read(long ossId, String objectKey, int expectedBytes) {
        var services = jdbc.queryForList("""
            SELECT o.service FROM sys_oss o JOIN sys_oss_config c ON c.config_key=o.service
            WHERE o.oss_id=? AND BINARY o.file_name=BINARY ? AND c.access_policy='0'
              AND (SELECT COUNT(*) FROM sys_oss_config cfg WHERE cfg.config_key=o.service)=1
            """, String.class, ossId, objectKey);
        if (services.size() != 1) return null;
        try {
            var client = clients.apply(services.getFirst());
            if (!client.verifyConfig(c -> AccessPolicy.PRIVATE.equals(c.accessControlPolicyConfig().accessPolicy()))) return null;
            return readBytes(client, objectKey, expectedBytes);
        } catch (S3StorageException | UncheckedIOException ex) {
            throw unavailable();
        }
    }

    private static byte[] readBytes(OssClient client, String key, int expectedBytes) {
        return client.download(key, (object, input) -> {
            if (object.size() != expectedBytes) return null;
            try { return input.readNBytes(expectedBytes + 1); }
            catch (IOException ex) { throw new UncheckedIOException(ex); }
        });
    }

    private static ServiceException unavailable() {
        return new ServiceException("研讨产物私有存储未配置或暂不可用", 503);
    }
}
