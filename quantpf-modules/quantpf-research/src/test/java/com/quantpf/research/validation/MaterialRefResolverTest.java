package com.quantpf.research.validation;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class MaterialRefResolverTest {

    @org.junit.jupiter.api.BeforeAll
    static void initializeMybatisMetadata() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
            new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), "test"),
            DataRawSnapshot.class);
    }

    @Test
    void duplicateExternalIdAcrossSnapshotsIsUnresolved() {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectList(any(Wrapper.class))).thenReturn(List.of(snapshot(1L, "external"), snapshot(2L, "external")));
        assertTrue(new MaterialRefResolver(mapper).resolve(List.of("external")).isEmpty());
    }

    @Test
    void sameSnapshotReturnedTwiceIsNotAmbiguous() {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectList(any(Wrapper.class))).thenReturn(List.of(snapshot(1L, "external"), snapshot(1L, "external")));
        assertEquals(1L, new MaterialRefResolver(mapper).resolve(List.of("external")).get("external").getPkId());
    }

    @Test
    void numericAliasPreservesOriginalReference() {
        var mapper = mock(DataRawSnapshotMapper.class);
        when(mapper.selectBatchIds(anyCollection())).thenReturn(List.of(snapshot(1L, "external")));
        var result = new MaterialRefResolver(mapper).resolve(List.of("001", "1"));
        assertEquals(1L, result.get("001").getPkId());
        assertEquals(1L, result.get("1").getPkId());
    }

    @Test
    void objectCitationIsCollectedAndOutputScopeIgnored() {
        var resolver = new MaterialRefResolver(mock(DataRawSnapshotMapper.class));
        var task = new ResearchTask();
        task.setMaterialIds(" 1,2,1 ");
        var draft = new AiResearchDraft();
        draft.setCitations("{\"snapshotId\":\"draft-ref\"}");
        var ctx = new DraftValidationContext(task, draft,
            Map.of("materialIds", "999", "citations", Map.of("materialRef", "output-ref")));
        assertEquals(List.of("1", "2"), resolver.allowedRefs(ctx));
        assertEquals(List.of("output-ref", "draft-ref"), resolver.collectRefs(ctx));
    }

    @Test
    void objectAndArrayReferencesCannotBeStringifiedIntoIds() {
        var resolver = new MaterialRefResolver(mock(DataRawSnapshotMapper.class));
        assertTrue(resolver.refsOf(Map.of("materialId", Map.of("id", 1), "snapshotId", List.of("1"))).isEmpty());
    }

    @Test
    void queryBatchesStayWithinLimit() {
        assertEquals(List.of(List.of(1, 2), List.of(3)), MaterialRefResolver.partition(List.of(1, 2, 3), 2));
        assertThrows(IllegalArgumentException.class, () -> MaterialRefResolver.partition(List.of(1), 0));
    }

    private DataRawSnapshot snapshot(Long id, String external) {
        var snapshot = new DataRawSnapshot();
        snapshot.setPkId(id);
        snapshot.setSnapshotId("snapshot-" + id);
        snapshot.setExternalId(external);
        return snapshot;
    }
}
