package com.javaslicer.core;

import com.javaslicer.model.MethodNode;
import com.javaslicer.model.NodeId;
import com.javaslicer.model.ProgramGraph;
import com.javaslicer.model.TypeNode;

import java.util.*;

/**
 * Resolves cutpoint expressions from {@code java-slicer.yml} into concrete {@link NodeId}s.
 *
 * Supported formats:
 * <ul>
 *   <li>{@code com.pkg.MyClass#myMethod(int, String, com.pkg.Owner)}</li>
 *   <li>{@code com.pkg.MyClass#myMethod} (must be unambiguous)</li>
 *   <li>{@code com.pkg.MyClass} (all non-synthetic declared methods on class)</li>
 *   <li>{@code com.pkg.*} (direct package) or {@code com.pkg.**} (recursive package)</li>
 * </ul>
 */
public final class CutpointResolver {

    public List<ResolvedCutpoint> resolveAll(List<String> cutpoints, ProgramGraph graph) {
        if (cutpoints == null || cutpoints.isEmpty()) {
            throw new IllegalArgumentException("At least one cutpoint must be specified in configuration.");
        }
        List<ResolvedCutpoint> resolved = new ArrayList<>();
        for (String raw : cutpoints) {
            resolved.addAll(resolveOne(raw.trim(), graph));
        }
        return resolved;
    }

    public List<ResolvedCutpoint> resolveOne(String expression, ProgramGraph graph) {
        if (expression.endsWith(".**")) {
            String prefix = expression.substring(0, expression.length() - 3);
            List<TypeNode> matches = graph.allProjectTypes().stream()
                    .filter(t -> t.packageName().equals(prefix) || t.packageName().startsWith(prefix + "."))
                    .toList();
            if (matches.isEmpty()) {
                throw new IllegalArgumentException("No project classes matched recursive package cutpoint: " + expression);
            }
            return seedTypes(expression, matches, graph);
        }

        if (expression.endsWith(".*")) {
            String pkg = expression.substring(0, expression.length() - 2);
            List<TypeNode> matches = graph.allProjectTypes().stream()
                    .filter(t -> t.packageName().equals(pkg))
                    .toList();
            if (matches.isEmpty()) {
                throw new IllegalArgumentException("No project classes matched package cutpoint: " + expression);
            }
            return seedTypes(expression, matches, graph);
        }

        int hashIdx = expression.indexOf('#');
        if (hashIdx < 0) {
            // Whole class cutpoint
            TypeNode type = graph.getType(expression)
                    .orElseThrow(() -> new IllegalArgumentException("Class cutpoint not found in indexed project: " + expression));
            return seedTypes(expression, List.of(type), graph);
        }

        String classFqn = expression.substring(0, hashIdx).trim();
        String methodPart = expression.substring(hashIdx + 1).trim();

        TypeNode type = graph.getType(classFqn)
                .orElseThrow(() -> new IllegalArgumentException("Cutpoint class not found in indexed project: " + classFqn));

        int parenStart = methodPart.indexOf('(');
        String methodName;
        List<String> expectedParams = null;
        if (parenStart >= 0) {
            int parenEnd = methodPart.lastIndexOf(')');
            if (parenEnd < parenStart) {
                throw new IllegalArgumentException("Malformed cutpoint signature (missing ')'): " + expression);
            }
            methodName = methodPart.substring(0, parenStart).trim();
            String paramsRaw = methodPart.substring(parenStart + 1, parenEnd).trim();
            if (paramsRaw.isEmpty()) {
                expectedParams = List.of();
            } else {
                expectedParams = Arrays.stream(paramsRaw.split(","))
                        .map(String::trim)
                        .map(CutpointResolver::stripGenerics)
                        .toList();
            }
        } else {
            methodName = methodPart;
        }

        List<MethodNode> candidates = graph.getMethodsOf(type.fqn()).stream()
                .filter(m -> !m.isSynthetic() && !m.isBridge())
                .filter(m -> m.name().equals(methodName))
                .toList();

        if (candidates.isEmpty()) {
            throw new IllegalArgumentException("Method '" + methodName + "' not found on class " + classFqn);
        }

        if (expectedParams != null) {
            List<String> params = expectedParams;
            List<MethodNode> matched = candidates.stream()
                    .filter(m -> matchesParameters(m.parameterTypes(), params))
                    .toList();
            if (matched.isEmpty()) {
                String available = candidates.stream().map(MethodNode::readableSignature).reduce((a, b) -> a + ", " + b).orElse("");
                throw new IllegalArgumentException("No overload matched cutpoint '" + expression + "'. Available: " + available);
            }
            if (matched.size() > 1) {
                String available = matched.stream().map(MethodNode::readableSignature).reduce((a, b) -> a + ", " + b).orElse("");
                throw new IllegalArgumentException("Ambiguous cutpoint '" + expression + "'. Use fully qualified parameter types. Matched: " + available);
            }
            return List.of(new ResolvedCutpoint(expression, matched.get(0).id()));
        }

        if (candidates.size() > 1) {
            String available = candidates.stream().map(MethodNode::readableSignature).reduce((a, b) -> a + ", " + b).orElse("");
            throw new IllegalArgumentException("Method '" + methodName + "' on " + classFqn + " is overloaded; specify parameter types. Available: " + available);
        }
        return List.of(new ResolvedCutpoint(expression, candidates.get(0).id()));
    }

    private List<ResolvedCutpoint> seedTypes(String expression, List<TypeNode> types, ProgramGraph graph) {
        List<ResolvedCutpoint> out = new ArrayList<>();
        for (TypeNode type : types) {
            out.add(new ResolvedCutpoint(expression, type.id()));
            for (MethodNode m : graph.getMethodsOf(type.fqn())) {
                if (!m.isSynthetic() && !m.isBridge()) {
                    out.add(new ResolvedCutpoint(expression, m.id()));
                }
            }
        }
        return out;
    }

    private static boolean matchesParameters(List<String> actualFqns, List<String> expected) {
        if (actualFqns.size() != expected.size()) {
            return false;
        }
        for (int i = 0; i < actualFqns.size(); i++) {
            String actual = actualFqns.get(i);
            String exp = expected.get(i);
            if (!matchesSingleType(actual, exp)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesSingleType(String actualFqn, String expected) {
        if (actualFqn.equals(expected)) {
            return true;
        }
        // Handle varargs syntax `String...` -> `String[]`
        String normalizedExpected = expected.endsWith("...")
                ? expected.substring(0, expected.length() - 3) + "[]"
                : expected;
        if (actualFqn.equals(normalizedExpected)) {
            return true;
        }
        // Simple name match (preserving array suffix if any)
        String arraySuffix = "";
        String actualBase = actualFqn;
        while (actualBase.endsWith("[]")) {
            actualBase = actualBase.substring(0, actualBase.length() - 2);
            arraySuffix += "[]";
        }
        int dot = Math.max(actualBase.lastIndexOf('.'), actualBase.lastIndexOf('$'));
        String simpleActual = (dot >= 0 ? actualBase.substring(dot + 1) : actualBase) + arraySuffix;
        return simpleActual.equals(normalizedExpected);
    }

    private static String stripGenerics(String type) {
        int lt = type.indexOf('<');
        if (lt < 0) {
            return type;
        }
        int gt = type.lastIndexOf('>');
        if (gt > lt) {
            return type.substring(0, lt).trim() + type.substring(gt + 1).trim();
        }
        return type.substring(0, lt).trim();
    }

    public record ResolvedCutpoint(String expression, NodeId nodeId) {}
}
