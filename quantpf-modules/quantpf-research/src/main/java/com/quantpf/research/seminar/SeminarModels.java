package com.quantpf.research.seminar;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Typed public contract. All database identities are represented on the wire as decimal strings. */
public final class SeminarModels {
    private SeminarModels() {}

    public enum Status { DRAFT, PREPARING, DISCUSSING, PENDING, FINISHED, ARCHIVED }
    public enum Market { CN_STOCK, US_STOCK, CN_FUTURES, GLOBAL_FUTURES, FOREX, GOLD, ETF }
    public enum SelectionMode { SYMBOLS, SCREENING }
    public enum Period { SHORT, MEDIUM, LONG }

    public record Draft(String title, Input input, Long expectedVersion) {}
    public record Command(Long expectedVersion, String reason) {}
    public record SymbolRequest(List<String> markets, List<String> symbolInputs) {}

    public record Input(String schemaVersion, List<String> markets, String selectionMode, List<String> symbolInputs,
                        Filters filters, List<PatternFilter> patternFilters, List<MessageRef> messageRefs,
                        String researchQuestion, String researchPeriod, String profile, Options options) {}
    public record Filters(String logic, List<Condition> conditions) {}
    public record Condition(String factorCode, String operator, List<BigDecimal> values, String timeframe,
                            String ruleVersion) {}
    public record PatternFilter(String patternCode, String version, String timeframe) {}
    public record MessageRef(@NotBlank @Size(max = 19) String messageId, Integer versionNo) {}
    public record Options(Integer maxSubjects, Integer maxRounds) {}

    public record Summary(String id, String code, String pcode, String tasCodes, String ownerId, String dataScope, String title, String status,
                          String preparationStatus, String outcome, String researchPeriod, String profile,
                          long rowVersion, boolean deleted, Instant createTime, Instant updateTime, long taPushed, long taWritten, long taFailed, long taReportDone) {}
    public record Detail(@JsonUnwrapped Summary summary, Input input, String frozenInputHash,
                         String currentSnapshotId, Instant submittedAt, Instant preparationStartedAt,
                         Instant preparationFinishedAt, Instant finishedAt, Instant archivedAt,
                         Instant deletedAt, String deletedBy, String deleteReason, String missingReason,
                         String resultSummary, boolean externalDispatchGrant) {}

    public record Candidate(String instrumentId, String market, String assetClass, String venue, String symbol,
                            String displayName, String currency) {}
    public record Resolution(String input, String status, String reason, List<Candidate> candidates) {}
    public record ScreeningRow(String input, Candidate candidate, String result, String factorValue, String missingReason) {}
    public record Subject(String id, String market, String assetClass, String venue, String symbol,
                          String instrumentId, String displayName, String resolutionStatus, String resolutionReason,
                          String screeningStatus, String screeningReason, String freezeSnapshotId,
                          String tasCode, String taStatus, Instant taUpdatedAt) {}
    public record Snapshot(String id, int snapshotNo, String schemaVersion, String inputHash, String manifestHash,
                           Instant asOf, Instant expiresAt, Instant createTime) {}
    public record Attempt(String id, int attemptNo, String status, String snapshotId, Instant startedAt,
                          Instant finishedAt, String failureStage, String failureCode, String failureSummary,
                          Instant createTime) {}
    public record Execution(String id, String snapshotId, String subjectId, int attemptNo, String status,
                            Instant deadlineAt, Instant acceptedAt, Instant startedAt, Instant finishedAt,
                            String errorCode) {}
    public record Artifact(String id, String executionId, String kind, String externalReportId, String artifactVersion,
                           String state, String validationState, String briefMessageId,
                           Instant receivedAt, Instant availableAt, String humanReviewState, String tasCode) {}
    public record ArtifactReview(String decision, String reason) {}
}
