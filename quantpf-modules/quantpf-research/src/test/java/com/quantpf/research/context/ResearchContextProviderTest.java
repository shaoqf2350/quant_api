package com.quantpf.research.context;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.crypto.digest.DigestUtil;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResearchContextProviderTest {
    final DataRawSnapshotMapper snapshots=mock(DataRawSnapshotMapper.class);
    final DataSourceMapper sources=mock(DataSourceMapper.class);
    final QuantFeatureSnapshotMapper features=mock(QuantFeatureSnapshotMapper.class);
    final InstrumentMapper instruments=mock(InstrumentMapper.class);
    final ResearchContextMapper contexts=mock(ResearchContextMapper.class);
    final ResearchContextProvider provider=new ResearchContextProvider(snapshots,sources,features,instruments,contexts,new Snowflake(1,1));
    ResearchTask task; DataRawSnapshot material;
    @BeforeEach void init(){
        task=new ResearchTask();task.setPkId(1L);task.setMaterialIds("2");task.setAsOfTime(LocalDateTime.now());
        material=new DataRawSnapshot();material.setPkId(2L);material.setSourceId(3L);
        material.setAuthorizationStatus("CONFIRMED");material.setAvailableAt(task.getAsOfTime().minusHours(1));
        material.setRawContent("权威原文");material.setContentHash(DigestUtil.sha256Hex(material.getRawContent()));
        DataSource source=new DataSource();source.setStatus("ACTIVE");source.setPkId(3L);
        when(sources.selectById(3L)).thenReturn(source);when(snapshots.selectById(2L)).thenReturn(material);
    }
    @Test void authorizedTextIsPassedNotAnArbitraryPath(){
        material.setRawContentReference("file:///secrets");
        Map<String,Object> result=provider.assemble(task);
        assertEquals("权威原文",((Map<?,?>)((List<?>)result.get("materials")).getFirst()).get("text"));
        assertFalse(result.toString().contains("secrets"));
    }
    @Test void unknownAuthorizationIsBlocked(){material.setAuthorizationStatus(null);assertThrows(RuntimeException.class,()->provider.assemble(task));}
    @Test void futureAndChangedPayloadAreBlocked(){
        material.setAvailableAt(task.getAsOfTime().plusHours(1));assertThrows(RuntimeException.class,()->provider.assemble(task));
        material.setAvailableAt(task.getAsOfTime().minusHours(1));material.setRawContent("被替换原文");assertThrows(RuntimeException.class,()->provider.assemble(task));
    }
    @Test void missingMaterialsDoNotTriggerKnowledgeOnlyResearch(){task.setMaterialIds(null);assertThrows(RuntimeException.class,()->provider.assemble(task));}
}
