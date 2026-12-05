package com.quantpf.research.seminar;

import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

import static com.quantpf.research.seminar.SeminarErrors.artifactNotReady;
import static com.quantpf.research.seminar.SeminarErrors.notFound;
import static com.quantpf.research.seminar.SeminarErrors.pendingReview;
import static com.quantpf.research.seminar.SeminarErrors.reviewRejected;
import static com.quantpf.research.seminar.SeminarInputPolicy.id;

@Service
public class SeminarArtifactReader {
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** 模式 B 下载上限：与 PS-1 上传契约一致（20 MiB）。 */
    private static final long MAX_DOWNLOAD_BYTES = 20L * 1024 * 1024;
    private static final Set<String> REPORT_MIME = Set.of("text/markdown", "text/plain");
    private static final Set<String> BRIEF_MIME = Set.of("text/markdown", "text/plain", "application/json");
    private final JdbcTemplate jdbc;
    private final ObjectProvider<SeminarArtifactStorage> storage;

    public SeminarArtifactReader(JdbcTemplate jdbc, ObjectProvider<SeminarArtifactStorage> storage) {
        this.jdbc = jdbc;
        this.storage = storage;
    }

    public Content read(String artifactId) {
        var actor = LoginHelper.getLoginUser();
        if (actor == null || actor.getUserId() == null) throw notFound();
        long pk = id(artifactId);
        Ref ref = lookup(pk, actor.getUserId());
        var adapter = storage.getIfAvailable();
        if (adapter == null) throw new ServiceException("研讨产物的私有存储未配置", 503);
        byte[] bytes = adapter.read(ref.ossId(), ref.key(), Math.toIntExact(ref.bytes()));
        if (bytes == null || bytes.length != ref.bytes() || !sha256(bytes).equals(ref.hash())) throw notFound();
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw notFound();
        }
        // Do not hold a DB lock over I/O. If the task was deleted or the result was quarantined while reading, discard it.
        if (!ref.equals(lookup(pk, actor.getUserId()))) throw notFound();
        String suffix = switch (ref.mime()) {
            case "application/json" -> ".json";
            case "text/plain" -> ".txt";
            default -> ".md";
        };
        return new Content(bytes, text, ref.kind().toLowerCase(java.util.Locale.ROOT) + "-" + pk + suffix);
    }

    /**
     * 模式 B 下载（详设 §5.8「模式 B 落地口径」IMPL-2.5）。
     *
     * <p>判定顺序固定：格式 46200（由 {@code id()} 抛）→ 归属/存在 46206 →
     * {@code state/validation} 46209 → {@code REJECTED} 46207 →
     * {@code PENDING} 且任务 {@code PENDING} 46208 → 读对象（503）→ 返回。</p>
     *
     * <p><b>不检查"必须 APPROVED"</b>：PENDING 且任务已离开 PENDING（DISCUSSING/FINISHED）放行，
     * 否则已结束任务的待审报告会被永久锁死。</p>
     *
     * <p>BRIEF 仍走 {@link #read(String)} 的既有判定（REJECTED→404、PENDING 可下载），
     * 本方法只对 {@code kind='REPORT'} 生效。</p>
     *
     * @param artifactId 产物 ID（字符串）
     * @return 下载内容
     */
    public Download download(String artifactId) {
        var actor = LoginHelper.getLoginUser();
        if (actor == null || actor.getUserId() == null) throw notFound();
        long pk = id(artifactId);
        DownloadRef ref = lookupDownload(pk, actor.getUserId());
        if (!"REPORT".equals(ref.kind())) {
            Content content = read(artifactId);
            return new Download(content.bytes(), sha256(content.bytes()), ref.mime(), content.fileName(), pk,
                ref.version(), ref.review());
        }
        if (!"AVAILABLE".equals(ref.state()) || !"PASSED".equals(ref.validation())) throw artifactNotReady();
        if ("REJECTED".equals(ref.review())) throw reviewRejected();
        if ("PENDING".equals(ref.review()) && "PENDING".equals(ref.taskStatus())) throw pendingReview();
        var adapter = storage.getIfAvailable();
        if (adapter == null) throw new ServiceException("研讨产物的私有存储未配置", 503);
        if (ref.ossId() <= 0 || ref.key() == null || ref.key().isBlank() || ref.bytes() < 1
            || ref.bytes() > MAX_DOWNLOAD_BYTES) {
            throw new ServiceException("研讨产物缺少可用对象引用", 503);
        }
        byte[] bytes;
        try {
            bytes = adapter.read(ref.ossId(), ref.key(), Math.toIntExact(ref.bytes()));
        } catch (RuntimeException ex) {
            throw new ServiceException("研讨产物读取失败", 503);
        }
        if (bytes == null || bytes.length != ref.bytes() || !sha256(bytes).equals(ref.hash())) {
            // 存储损坏不得说成 404，否则运维与前端都会误判
            throw new ServiceException("研讨产物完整性校验失败", 503);
        }
        String suffix = switch (ref.mime()) {
            case "application/json" -> ".json";
            case "text/plain" -> ".txt";
            default -> ".md";
        };
        return new Download(bytes, ref.hash(), ref.mime(), "report-" + pk + suffix, pk, ref.version(),
            ref.review());
    }

    /**
     * 下载专用查询：只过滤归属，**不过滤** state/validation/review（留给 Java 判，
     * 否则 404 与 409 无法区分）。
     *
     * @param id    产物主键
     * @param actor 当前用户
     * @return 引用
     */
    private DownloadRef lookupDownload(long id, long actor) {
        var refs = jdbc.query("""
            SELECT a.kind,a.oss_id,a.object_key,a.content_bytes,a.sha256,a.mime_type,a.state,
                   a.validation_state,a.human_review_state,a.artifact_version,t.status
            FROM quantpf_research_seminar_artifact a JOIN quantpf_research_seminar_task t ON t.pk_id=a.task_id
            WHERE a.pk_id=? AND a.kind IN ('REPORT','BRIEF')
              AND t.del_flag=0 AND t.owner_id=? AND t.data_scope='PRIVATE' AND t.team_scope_id IS NULL AND t.dept_scope_id IS NULL
              AND (t.outcome IS NULL OR t.outcome NOT IN ('CANCELLED','EXPIRED'))
            """, (r, n) -> new DownloadRef(r.getString(1), r.getLong(2), r.getString(3), r.getLong(4),
            r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9), r.getString(10),
            r.getString(11)), id, actor);
        if (refs.size() != 1) throw notFound();
        return refs.getFirst();
    }

    private Ref lookup(long id, long actor) {
        var refs = jdbc.query("""
            SELECT a.kind,a.oss_id,a.object_key,a.content_bytes,a.sha256,a.mime_type
            FROM quantpf_research_seminar_artifact a JOIN quantpf_research_seminar_task t ON t.pk_id=a.task_id
            WHERE a.pk_id=? AND a.kind IN ('REPORT','BRIEF') AND a.state='AVAILABLE' AND a.validation_state='PASSED'
              AND t.del_flag=0 AND t.owner_id=? AND t.data_scope='PRIVATE' AND t.team_scope_id IS NULL AND t.dept_scope_id IS NULL
              AND a.human_review_state<>'REJECTED'
              AND (t.outcome IS NULL OR t.outcome NOT IN ('CANCELLED','EXPIRED'))
            """, (r, n) -> new Ref(r.getString(1), r.getLong(2), r.getString(3), r.getLong(4), r.getString(5), r.getString(6)), id, actor);
        if (refs.size() != 1) throw notFound();
        Ref ref = refs.getFirst();
        Set<String> allowed = "REPORT".equals(ref.kind()) ? REPORT_MIME : BRIEF_MIME;
        if (ref.ossId() <= 0 || ref.key() == null || ref.key().isBlank() || ref.bytes() < 1 || ref.bytes() > MAX_BYTES
            || ref.hash() == null || !ref.hash().matches("[a-f0-9]{64}") || ref.mime() == null || !allowed.contains(ref.mime())) throw notFound();
        return ref;
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private record Ref(String kind, long ossId, String key, long bytes, String hash, String mime) {}

    /** 模式 B 下载查询结果（含状态与任务状态，供 Java 逐级判定）。 */
    private record DownloadRef(String kind, long ossId, String key, long bytes, String hash, String mime,
                               String state, String validation, String review, String version, String taskStatus) {
    }

    /**
     * 模式 B 下载内容。
     *
     * @param bytes            字节（已校验长度与 sha256）
     * @param sha256           库内 sha256（响应头 X-Content-SHA256）
     * @param mime             库内 MIME
     * @param fileName         下载文件名
     * @param artifactId       artifact.pk_id
     * @param artifactVersion  产物版本
     * @param humanReviewState 人工审核态
     */
    public record Download(byte[] bytes, String sha256, String mime, String fileName, long artifactId,
                           String artifactVersion, String humanReviewState) {
    }

    public record Content(byte[] bytes, String text, String fileName) {}
}
