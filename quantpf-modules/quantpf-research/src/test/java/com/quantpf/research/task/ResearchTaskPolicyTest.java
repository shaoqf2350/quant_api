package com.quantpf.research.task;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ResearchTaskPolicyTest {
    @Test void newsCannotExecuteAutomatically(){
        for(String type:java.util.List.of("NEWS_ANALYSIS","EVENT_FACT_EXTRACTION","EVENT_IMPACT_ANALYSIS","NEWS_BRIEF_GENERATION")){
            assertThrows(RuntimeException.class,()->ResearchTaskPolicy.requireExecutable(type));
        }
    }
    @Test void normalResearchIsNotNewsFiltering(){assertDoesNotThrow(()->ResearchTaskPolicy.requireExecutable("STOCK_FUNDAMENTAL_RESEARCH"));}
}
