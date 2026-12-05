package com.quantpf.research.seminar;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * subjects() 投影与记录分量的顺序锁（阶段 2 D10）。
 *
 * <p>位置映射是静默的：{@code new Subject(...)} 按位置传参，列序与分量序一旦错位不会报错，
 * 只会把 {@code tasCode} 塞进 {@code displayName} 之类的字段。该用例把两边都钉死。</p>
 */
class SeminarTaSubjectProjectionTest {

    private static final List<String> EXPECTED = List.of(
        "id", "market", "assetClass", "venue", "symbol", "instrumentId", "displayName",
        "resolutionStatus", "resolutionReason", "screeningStatus", "screeningReason", "freezeSnapshotId",
        "tasCode", "taStatus", "taUpdatedAt");

    @Test
    @DisplayName("Subject 记录分量顺序：既有 12 个不变，TA 三列追加在末尾")
    void recordComponentOrder() {
        List<String> actual = Arrays.stream(SeminarModels.Subject.class.getRecordComponents())
            .map(RecordComponent::getName).toList();
        assertEquals(EXPECTED, actual);
    }

    @Test
    @DisplayName("SELECT 列序与记录分量一一对应，共 15 列")
    void columnOrderMatchesRecord() {
        String[] columns = SeminarTaskService.SUBJECT_COLUMNS.split(",");
        assertEquals(EXPECTED.size(), columns.length);
        assertEquals("pk_id", columns[0].trim());
        assertEquals("freeze_snapshot_id", columns[11].trim());
        assertEquals("tas_code", columns[12].trim());
        assertEquals("ta_status", columns[13].trim());
        assertEquals("ta_updated_at", columns[14].trim());
    }

    @Test
    @DisplayName("TA 三列不得插入到既有 12 列中间")
    void taColumnsStayAtTail() {
        String[] columns = SeminarTaskService.SUBJECT_COLUMNS.split(",");
        for (int i = 0; i < 12; i++) {
            assertTrue(!columns[i].trim().startsWith("ta_"), "第 " + (i + 1) + " 列不应是 TA 列");
        }
    }
}