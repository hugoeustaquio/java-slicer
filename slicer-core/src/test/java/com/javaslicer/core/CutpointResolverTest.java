package com.javaslicer.core;

import com.javaslicer.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CutpointResolverTest {

    @Test
    void resolvesOverloadedMethodsByParameterTypes() {
        ProgramGraph graph = new ProgramGraph();
        TypeNode type = new TypeNode(
                "com.acme.Calc", "com/acme/Calc", TypeNode.Origin.PROJECT, ".",
                null, "java.lang.Object", List.of(), null, 0x0001, null, List.of(), null
        );
        graph.addNode(type);
        MethodNode m1 = new MethodNode(
                "com.acme.Calc", "sum", "(II)I", List.of("int", "int"), "int",
                null, 0x0001, List.of(), List.of(), Map.of(), Map.of()
        );
        MethodNode m2 = new MethodNode(
                "com.acme.Calc", "sum", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                List.of("java.lang.String", "java.lang.String"), "java.lang.String",
                null, 0x0001, List.of(), List.of(), Map.of(), Map.of()
        );
        graph.addNode(m1);
        graph.addNode(m2);

        CutpointResolver resolver = new CutpointResolver();

        var r1 = resolver.resolveOne("com.acme.Calc#sum(int, int)", graph);
        assertEquals(1, r1.size());
        assertEquals(m1.id(), r1.get(0).nodeId());

        var r2 = resolver.resolveOne("com.acme.Calc#sum(String, String)", graph);
        assertEquals(1, r2.size());
        assertEquals(m2.id(), r2.get(0).nodeId());

        assertThrows(IllegalArgumentException.class, () -> resolver.resolveOne("com.acme.Calc#sum", graph));
    }
}
