package com.quantpf.research.seminar;

import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;

import static com.quantpf.research.seminar.SeminarErrors.invalid;

/** Validates only the supported result slice. External output is always an AI draft, never a fact or an order. */
public final class SeminarResultPayload {
    public static final int MAX_EVENT_BYTES = 2 * 1024 * 1024;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]*");
    private static final Set<String> TYPES = Set.of("news", "announcements", "research", "macro", "sentiment", "industry", "methodology");

    private SeminarResultPayload() {}

    public record Citation(String ref, String contentHash) {}
    public record Report(String externalReportId, String externalReportVersion, String externalArtifactKey, String format,
                         String content, String sha256, List<String> subjectRefs, List<Citation> citations) {}
    public record Brief(String externalArtifactKey, String msgType, String title, String content, List<Citation> citations) {}

    public static void validate(List<Report> reports, List<Brief> briefs) {
        if (reports == null || reports.isEmpty() || reports.size() > 20 || briefs == null || briefs.size() > 20) throw invalid("产物数量");
        var reportIds = new HashSet<List<String>>();
        var artifactKeys = new HashSet<List<String>>();
        for (Report report : reports) {
            if (report == null || !"markdown".equals(report.format())) throw invalid("report.format");
            if (!reportIds.add(List.of(token(report.externalReportId(), 128, "externalReportId"), token(report.externalReportVersion(), 64, "externalReportVersion")))
                || !artifactKeys.add(List.of("REPORT", token(report.externalArtifactKey(), 128, "externalArtifactKey"), report.externalReportVersion()))) {
                throw invalid("同一事件内报告版本不得重复");
            }
            byte[] content = content(report.content(), 256 * 1024, "report.content");
            if (!hash(content).equals(report.sha256())) throw invalid("report.sha256");
            if (report.subjectRefs() == null || report.subjectRefs().size() != 1) throw invalid("report.subjectRefs（每个执行仅一个对象）");
            token(report.subjectRefs().getFirst(), 64, "subjectRefs");
            citations(report.citations());
        }
        for (Brief brief : briefs) {
            if (brief == null || !artifactKeys.add(List.of("BRIEF", token(brief.externalArtifactKey(), 128, "externalArtifactKey")))) {
                throw invalid("同一事件内简报编号不得重复");
            }
            if (brief.msgType() == null || !TYPES.contains(brief.msgType())) throw invalid("brief.msgType");
            SeminarInputPolicy.text(brief.title(), 500, true, "brief.title");
            content(brief.content(), 64 * 1024, "brief.content");
            citations(brief.citations());
        }
    }

    private static void citations(List<Citation> citations) {
        if (citations == null || citations.size() > 100) throw invalid("citations");
        for (Citation citation : citations) {
            if (citation == null || citation.contentHash() == null || !citation.contentHash().matches("[a-f0-9]{64}")) throw invalid("citation.contentHash");
            token(citation.ref(), 128, "citation.ref");
        }
    }

    static byte[] content(String input, int max, String field) {
        if (input == null || input.isBlank() || input.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(input)) throw invalid(field);
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > max) throw invalid(field);
        return bytes;
    }

    static String token(String text, int max, String field) {
        if (text == null || text.length() > max || !TOKEN.matcher(text).matches()) throw invalid(field);
        return text;
    }

    public static String hash(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
