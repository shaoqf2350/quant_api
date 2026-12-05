package com.quantpf.research.screening;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ScreeningScopeTest {
    @Test void preservesSnowflakePrecision(){
        assertEquals(2124542075797114880L,ScreeningScope.parse("{\"instrumentIds\":[2124542075797114880],\"productType\":\"STOCK\"}").instrumentIds().getFirst());
    }
    @Test void unknownScopeIsNotSilentlyIgnored(){assertThrows(RuntimeException.class,()->ScreeningScope.parse("{\"industry\":\"半导体\"}"));}
}
