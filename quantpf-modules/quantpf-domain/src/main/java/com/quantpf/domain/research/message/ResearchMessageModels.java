package com.quantpf.domain.research.message;

import com.quantpf.domain.enums.QuantDictEnum;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** User-facing message contract; all database identifiers and CAS tokens cross the wire as strings. */
public final class ResearchMessageModels {
    private ResearchMessageModels() {}

    @Getter
    @RequiredArgsConstructor
    public enum Type implements QuantDictEnum {
        NEWS("news", "新闻／每日速递"), ANNOUNCEMENTS("announcements", "公告"), RESEARCH("research", "研报"),
        MACRO("macro", "宏观政策"), SENTIMENT("sentiment", "舆情"), INDUSTRY("industry", "行业资料"),
        METHODOLOGY("methodology", "方法论");
        private final String code;
        private final String desc;
        @Override public String value() { return code; }
    }

    @Getter
    @RequiredArgsConstructor
    public enum SubType implements QuantDictEnum {
        POLITICS("时政要闻"), FINANCE("财经金融"), TECHNOLOGY("科技"), AGRICULTURE("农业乡村"),
        SOCIETY("社会民生"), LAW("法治司法"), ENTERTAINMENT("文娱影视"), SPORTS("体育竞技"),
        DEFENSE("军事国防"), INTERNATIONAL("国际新闻"), EDUCATION_SCIENCE("教育科学"), HEALTH("健康医疗"),
        ENERGY_ENVIRONMENT("能源环境"), TRANSPORT_INFRA("交通基建"), REAL_ESTATE("房产地产"), AUTOMOTIVE("汽车出行"), OTHER("其他");
        private final String desc;
    }

    @Getter
    @RequiredArgsConstructor
    public enum Region implements QuantDictEnum {
        LOCAL("本地"), DOMESTIC("国内"), INTERNATIONAL("国际"), REGIONAL("行政区");
        private final String desc;
    }

    @Getter
    @RequiredArgsConstructor
    public enum Event implements QuantDictEnum {
        BREAKING("突发新闻"), WARNING("预警信息"), RUMOR_REFUTAL("辟谣信息");
        private final String desc;
    }

    @Getter
    @RequiredArgsConstructor
    public enum Status implements QuantDictEnum {
        DRAFT("草稿"), PUBLISHED("已发布"), WITHDRAWN("已撤回");
        private final String desc;
    }

    public record Option(String value, String label) {}

    public static Map<String, List<Option>> dictionaries() {
        return Map.of("msgTypes", options(Type.values()), "subTypes", options(SubType.values()),
            "regions", options(Region.values()), "events", options(Event.values()), "statuses", options(Status.values()));
    }

    private static List<Option> options(QuantDictEnum[] values) {
        return Arrays.stream(values).map(value -> new Option(value.value(), value.getDesc())).toList();
    }

    @Data
    public static class Query {
        private boolean management;
        private Integer pageNum;
        private Integer pageSize;
        @Size(max = 100) private String keyword;
        @Size(max = 19) private String msgCode;
        @Size(max = 24) private String msgType;
        @Size(max = 40) private String subType;
        @Size(max = 16) private String regionScope;
        @Size(max = 24) private String eventType;
        @Size(max = 19) private String sourceId;
        @Size(max = 16) private String status;
        @Size(max = 40) private String from;
        @Size(max = 40) private String to;
    }

    public record Draft(
        @Size(max = 19) String expectedVersion,
        @NotBlank @Size(max = 24) String msgType, @Size(max = 40) String subType,
        @NotBlank @Size(max = 500) String title, @Size(max = 2000) String summary,
        @Size(max = 16) String regionScope, @Size(max = 2) String countryCode,
        @Size(max = 64) String adminRegionCode, @Size(max = 255) String localityName,
        @Size(max = 24) String eventType,
        @NotNull Instant msgTime, @NotNull Instant availableAt, @Size(max = 64) String displayTimezone,
        @Size(max = 100000) String content, @Size(max = 30000) String background,
        @Size(max = 30000) String influence, @Size(max = 30000) String communityDiscussion,
        @Size(max = 2000) String beneficiarySummary, @Size(max = 2000) String loserSummary,
        @Size(max = 2048) String refUrl, @Size(max = 19) String primaryOssId,
        @Size(max = 6) String authenticityScore, @Size(max = 4000) String authenticityBasis,
        @Size(max = 64) String authenticityMethod) {}

    public record AuthenticityReview(@NotBlank @Size(max = 19) String expectedVersion,
                                     @NotNull String score, @Size(max = 4000) String basis,
                                     @Size(max = 64) String method, @NotBlank @Size(max = 500) String reason) {}
    public record MessageRef(@NotBlank @Size(max = 19) String messageId, int versionNo) {}

    public record Command(@NotBlank @Size(max = 19) String expectedVersion,
                          @NotBlank @Size(max = 500) String reason, Boolean publicationConfirmed) {}

    public record Receipt(String id, String rowVersion, int contentVersion, Integer publishedVersionNo) {}

    public record Row(String id, String msgCode, String msgType, String subType, String title, String summary,
                      String regionScope, String eventType, String msgTime, String displayTimezone,
                      String sourceId, String originType, String status, String rowVersion, int contentVersion,
                      Integer publishedVersionNo, boolean publiclyVisible, boolean editable,
                      String authenticityScore, String authenticityReviewedAt) {}

    public record Version(String id, int versionNo, String contentHash, String publishedAt, String availableAt,
                          String publishedBy) {}
}
