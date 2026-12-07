package com.javaslicer.prune;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.SourceFile;
import org.openrewrite.Tree;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.tree.*;
import org.openrewrite.marker.Markers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Prunes unkept methods, fields, unused constructor parameters, unkept nested classes,
 * and dead imports from a single Java compilation unit using OpenRewrite's lossless AST.
 */
public final class OpenRewriteJavaFilePruner {
    private static final Logger log = LoggerFactory.getLogger(OpenRewriteJavaFilePruner.class);

    public String pruneSource(
            String sourceCode,
            ProgramGraph graph,
            KeepSet keepSet,
            SlicerConfig config
    ) {
        if (config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.CLASS) {
            return sourceCode;
        }

        ExecutionContext ctx = new InMemoryExecutionContext(t -> log.debug("OpenRewrite parse note: {}", t.getMessage()));
        JavaParser parser = JavaParser.fromJavaVersion().build();
        List<SourceFile> parsed = parser.parse(ctx, sourceCode).toList();
        if (parsed.isEmpty() || !(parsed.get(0) instanceof J.CompilationUnit cu)) {
            log.warn("OpenRewrite could not parse compilation unit; emitting original source unchanged.");
            return sourceCode;
        }

        String packageName = cu.getPackageDeclaration() == null
                ? ""
                : cu.getPackageDeclaration().getExpression().printTrimmed(new Cursor(null, cu));

        // Pass 1: Prune unkept nested classes, methods, and constructor params
        J.CompilationUnit prunedMethods = (J.CompilationUnit) new MethodAndClassPruningVisitor(packageName, graph, keepSet, config)
                .visit(cu, ctx);
        if (prunedMethods == null) {
            return sourceCode;
        }

        // Pass 2: Prune unused fields (preserving javac-inlined final constants still referenced by surviving AST)
        J.CompilationUnit prunedFields = prunedMethods;
        if (config.getSlicing().isPruneUnusedFields()) {
            prunedFields = (J.CompilationUnit) new FieldPruningVisitor(packageName, graph, keepSet)
                    .visit(prunedMethods, ctx);
            if (prunedFields == null) {
                prunedFields = prunedMethods;
            }
        }

        // Pass 3: Remove dead imports whose identifiers no longer appear in the compilation unit
        J.CompilationUnit cleaned = (J.CompilationUnit) new UnusedImportCleanerVisitor().visit(prunedFields, ctx);
        return cleaned != null ? cleaned.printAll() : prunedFields.printAll();
    }

    private static final class MethodAndClassPruningVisitor extends JavaIsoVisitor<ExecutionContext> {
        private final String packageName;
        private final ProgramGraph graph;
        private final KeepSet keepSet;
        private final SlicerConfig config;
        private final Deque<String> classFqnStack = new ArrayDeque<>();

        MethodAndClassPruningVisitor(String packageName, ProgramGraph graph, KeepSet keepSet, SlicerConfig config) {
            this.packageName = packageName;
            this.graph = graph;
            this.keepSet = keepSet;
            this.config = config;
        }

        @Override
        public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration classDecl, ExecutionContext ctx) {
            String currentFqn = computeClassFqn(classDecl.getSimpleName());
            boolean isNested = !classFqnStack.isEmpty();

            if (isNested && !keepSet.contains(NodeId.type(currentFqn))) {
                return null;
            }

            classFqnStack.push(currentFqn);
            try {
                return super.visitClassDeclaration(classDecl, ctx);
            } finally {
                classFqnStack.pop();
            }
        }

        @Override
        public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration method, ExecutionContext ctx) {
            if (classFqnStack.isEmpty()) {
                return method;
            }
            // Do not prune methods inside anonymous inner classes
            if (getCursor().firstEnclosing(J.NewClass.class) != null) {
                return method;
            }

            String ownerFqn = classFqnStack.peek();
            Optional<MethodNode> matchedNode = matchMethodNode(ownerFqn, method);
            if (matchedNode.isEmpty()) {
                // If we cannot unambiguously match to an indexed bytecode method, keep it safely
                return method;
            }

            MethodNode mNode = matchedNode.get();
            if (!keepSet.contains(mNode.id())) {
                return null;
            }

            J.MethodDeclaration visited = super.visitMethodDeclaration(method, ctx);

            // Prune unused constructor injection parameters & assignments to pruned fields
            if (mNode.isConstructor()) {
                if (config.getSlicing().isPruneConstructorParams()) {
                    Set<Integer> prunedIndices = keepSet.getPrunedConstructorParams(mNode.id());
                    if (!prunedIndices.isEmpty()) {
                        visited = pruneConstructorParameters(visited, mNode, prunedIndices);
                    }
                }
                if (config.getSlicing().isPruneUnusedFields()) {
                    visited = pruneDeadFieldAssignmentsInConstructor(visited, ownerFqn);
                }
            }
            return visited;
        }

        private J.MethodDeclaration pruneConstructorParameters(
                J.MethodDeclaration ctor,
                MethodNode mNode,
                Set<Integer> prunedIndices
        ) {
            List<Statement> params = ctor.getParameters();
            if (params.isEmpty() || (params.size() == 1 && params.get(0) instanceof J.Empty)) {
                return ctor;
            }

            Set<String> prunedParamNames = new HashSet<>();
            Set<String> prunedFieldNames = new HashSet<>();
            List<Statement> keptParams = new ArrayList<>();

            for (int i = 0; i < params.size(); i++) {
                Statement p = params.get(i);
                if (prunedIndices.contains(i)) {
                    if (p instanceof J.VariableDeclarations vd && !vd.getVariables().isEmpty()) {
                        prunedParamNames.add(vd.getVariables().get(0).getSimpleName());
                    }
                    String field = mNode.exclusiveParamFieldAssignments().get(i);
                    if (field != null) {
                        prunedFieldNames.add(field);
                    }
                } else {
                    keptParams.add(p);
                }
            }

            if (keptParams.isEmpty()) {
                keptParams = List.of(new J.Empty(Tree.randomId(), Space.EMPTY, Markers.EMPTY));
            } else {
                // Clean leading space on the first surviving parameter
                Statement first = keptParams.get(0);
                if (first.getPrefix().getWhitespace().startsWith(" ")) {
                    keptParams.set(0, first.withPrefix(Space.EMPTY));
                }
            }

            J.MethodDeclaration updated = ctor.withParameters(keptParams);

            // Remove `this.field = param;` statements from constructor body
            if (updated.getBody() != null && !prunedParamNames.isEmpty()) {
                List<Statement> keptStmts = new ArrayList<>();
                for (Statement stmt : updated.getBody().getStatements()) {
                    if (isPrunedFieldAssignment(stmt, prunedFieldNames, prunedParamNames)) {
                        continue;
                    }
                    keptStmts.add(stmt);
                }
                updated = updated.withBody(updated.getBody().withStatements(keptStmts));
            }
            return updated;
        }

        private J.MethodDeclaration pruneDeadFieldAssignmentsInConstructor(J.MethodDeclaration ctor, String ownerFqn) {
            if (ctor.getBody() == null) {
                return ctor;
            }
            Set<String> prunedFields = new HashSet<>();
            for (FieldNode f : graph.getFieldsOf(ownerFqn)) {
                if (!keepSet.contains(f.id())) {
                    prunedFields.add(f.name());
                }
            }
            if (prunedFields.isEmpty()) {
                return ctor;
            }
            List<Statement> keptStmts = new ArrayList<>();
            boolean changed = false;
            for (Statement stmt : ctor.getBody().getStatements()) {
                if (stmt instanceof J.Assignment assign) {
                    Expression lhs = assign.getVariable();
                    String assignedField = null;
                    if (lhs instanceof J.FieldAccess fa
                            && fa.getTarget() instanceof J.Identifier targetId
                            && "this".equals(targetId.getSimpleName())) {
                        assignedField = fa.getName().getSimpleName();
                    } else if (lhs instanceof J.Identifier id) {
                        assignedField = id.getSimpleName();
                    }
                    if (assignedField != null && prunedFields.contains(assignedField)) {
                        changed = true;
                        continue;
                    }
                }
                keptStmts.add(stmt);
            }
            return changed ? ctor.withBody(ctor.getBody().withStatements(keptStmts)) : ctor;
        }

        private boolean isPrunedFieldAssignment(Statement stmt, Set<String> prunedFields, Set<String> prunedParams) {
            if (!(stmt instanceof J.Assignment assign)) {
                return false;
            }
            if (!(assign.getAssignment() instanceof J.Identifier rhs) || !prunedParams.contains(rhs.getSimpleName())) {
                return false;
            }
            Expression lhs = assign.getVariable();
            if (lhs instanceof J.FieldAccess fa
                    && fa.getTarget() instanceof J.Identifier targetId
                    && "this".equals(targetId.getSimpleName())
                    && prunedFields.contains(fa.getName().getSimpleName())) {
                return true;
            }
            return lhs instanceof J.Identifier id && prunedFields.contains(id.getSimpleName());
        }

        private boolean isDirectClassField(Cursor cursor) {
            Cursor parent = cursor.getParentTreeCursor();
            if (!(parent.getValue() instanceof J.Block)) {
                return false;
            }
            Cursor grandParent = parent.getParentTreeCursor();
            return grandParent.getValue() instanceof J.ClassDeclaration;
        }

        private String computeClassFqn(String simpleName) {
            if (!classFqnStack.isEmpty()) {
                return classFqnStack.peek() + "$" + simpleName;
            }
            return packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
        }

        private Optional<MethodNode> matchMethodNode(String ownerFqn, J.MethodDeclaration method) {
            String name = method.isConstructor() ? "<init>" : method.getSimpleName();
            List<String> astParams = extractAstParamSimpleTypes(method);

            List<MethodNode> candidates = graph.getMethodsOf(ownerFqn).stream()
                    .filter(m -> !m.isSynthetic() && !m.isBridge())
                    .filter(m -> m.name().equals(name))
                    .toList();

            if (candidates.isEmpty()) {
                return Optional.empty();
            }
            if (candidates.size() == 1 && candidates.get(0).parameterTypes().size() == astParams.size()) {
                return Optional.of(candidates.get(0));
            }

            List<MethodNode> paramCountMatched = candidates.stream()
                    .filter(m -> m.parameterTypes().size() == astParams.size())
                    .toList();
            if (paramCountMatched.size() == 1) {
                return Optional.of(paramCountMatched.get(0));
            }

            // Disambiguate overloads by parameter simple type names
            for (MethodNode candidate : paramCountMatched) {
                if (matchesAstParams(candidate.parameterTypes(), astParams)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        }

        private List<String> extractAstParamSimpleTypes(J.MethodDeclaration method) {
            List<Statement> params = method.getParameters();
            if (params.isEmpty() || (params.size() == 1 && params.get(0) instanceof J.Empty)) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (Statement stmt : params) {
                if (stmt instanceof J.VariableDeclarations vd) {
                    TypeTree typeExpr = vd.getTypeExpression();
                    String raw = typeExpr != null ? typeExpr.printTrimmed(getCursor()) : "";
                    // Strip generics
                    int lt = raw.indexOf('<');
                    if (lt >= 0) {
                        int gt = raw.lastIndexOf('>');
                        raw = gt > lt ? raw.substring(0, lt) + raw.substring(gt + 1) : raw.substring(0, lt);
                    }
                    // Append array dimensions from variable declaration if present
                    boolean isVarargs = vd.getVarargs() != null;
                    String varDims = "";
                    if (!vd.getVariables().isEmpty() && vd.getVariables().get(0).getDimensionsAfterName() != null) {
                        varDims = "[]".repeat(vd.getVariables().get(0).getDimensionsAfterName().size());
                    }
                    String normalized = raw.trim() + varDims + (isVarargs ? "[]" : "");
                    result.add(simpleTypeName(normalized));
                }
            }
            return result;
        }

        private boolean matchesAstParams(List<String> bytecodeTypes, List<String> astSimpleTypes) {
            if (bytecodeTypes.size() != astSimpleTypes.size()) {
                return false;
            }
            for (int i = 0; i < bytecodeTypes.size(); i++) {
                String bcSimple = simpleTypeName(bytecodeTypes.get(i));
                String astSimple = astSimpleTypes.get(i);
                if (!bcSimple.equals(astSimple)) {
                    // Generic type parameter in AST (e.g., `T`) erases to `Object` in bytecode
                    if (!("Object".equals(bcSimple) && astSimple.length() == 1 && Character.isUpperCase(astSimple.charAt(0)))) {
                        return false;
                    }
                }
            }
            return true;
        }

        private String simpleTypeName(String type) {
            String arrays = "";
            String base = type;
            while (base.endsWith("[]")) {
                base = base.substring(0, base.length() - 2);
                arrays += "[]";
            }
            int idx = Math.max(base.lastIndexOf('.'), base.lastIndexOf('$'));
            return (idx >= 0 ? base.substring(idx + 1) : base) + arrays;
        }
    }

    private static final class FieldPruningVisitor extends JavaIsoVisitor<ExecutionContext> {
        private final String packageName;
        private final ProgramGraph graph;
        private final KeepSet keepSet;
        private final Deque<String> classFqnStack = new ArrayDeque<>();
        private final Deque<Set<String>> referencedInClassStack = new ArrayDeque<>();

        FieldPruningVisitor(String packageName, ProgramGraph graph, KeepSet keepSet) {
            this.packageName = packageName;
            this.graph = graph;
            this.keepSet = keepSet;
        }

        @Override
        public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration classDecl, ExecutionContext ctx) {
            String currentFqn = classFqnStack.isEmpty()
                    ? (packageName.isEmpty() ? classDecl.getSimpleName() : packageName + "." + classDecl.getSimpleName())
                    : classFqnStack.peek() + "$" + classDecl.getSimpleName();

            // Collect identifiers referenced in surviving methods, annotations, and nested classes (handles javac-inlined final constants)
            Set<String> referenced = collectNonFieldIdentifiers(classDecl);

            classFqnStack.push(currentFqn);
            referencedInClassStack.push(referenced);
            try {
                return super.visitClassDeclaration(classDecl, ctx);
            } finally {
                classFqnStack.pop();
                referencedInClassStack.pop();
            }
        }

        @Override
        public J.VariableDeclarations visitVariableDeclarations(J.VariableDeclarations multiVariable, ExecutionContext ctx) {
            if (classFqnStack.isEmpty()) {
                return multiVariable;
            }
            Cursor parent = getCursor().getParentTreeCursor();
            if (!(parent.getValue() instanceof J.Block) || !(parent.getParentTreeCursor().getValue() instanceof J.ClassDeclaration)) {
                return multiVariable;
            }

            String ownerFqn = classFqnStack.peek();
            Set<String> referencedIds = referencedInClassStack.peek();
            List<J.VariableDeclarations.NamedVariable> keptVars = new ArrayList<>();
            for (J.VariableDeclarations.NamedVariable var : multiVariable.getVariables()) {
                String fieldName = var.getSimpleName();
                Optional<FieldNode> fieldNode = graph.getField(ownerFqn, fieldName);
                boolean keptByGraph = fieldNode.isEmpty() || keepSet.contains(fieldNode.get().id());
                boolean referencedInAst = referencedIds != null && referencedIds.contains(fieldName);
                if (keptByGraph || referencedInAst) {
                    keptVars.add(var);
                }
            }

            if (keptVars.isEmpty()) {
                return null;
            }
            if (keptVars.size() == multiVariable.getVariables().size()) {
                return multiVariable;
            }
            return multiVariable.withVariables(keptVars);
        }

        private Set<String> collectNonFieldIdentifiers(J.ClassDeclaration classDecl) {
            Set<String> ids = new HashSet<>();
            JavaIsoVisitor<Set<String>> collector = new JavaIsoVisitor<>() {
                @Override
                public J.Identifier visitIdentifier(J.Identifier identifier, Set<String> acc) {
                    acc.add(identifier.getSimpleName());
                    return identifier;
                }
            };
            for (J.Annotation ann : classDecl.getLeadingAnnotations()) {
                collector.visit(ann, ids);
            }
            if (classDecl.getBody() != null) {
                for (Statement stmt : classDecl.getBody().getStatements()) {
                    if (stmt instanceof J.VariableDeclarations) {
                        continue; // skip field declarations themselves
                    }
                    collector.visit(stmt, ids);
                }
            }
            return ids;
        }
    }

    private static final class UnusedImportCleanerVisitor extends JavaIsoVisitor<ExecutionContext> {
        @Override
        public J.CompilationUnit visitCompilationUnit(J.CompilationUnit cu, ExecutionContext ctx) {
            Set<String> usedIdentifiers = new HashSet<>();
            new JavaIsoVisitor<Set<String>>() {
                @Override
                public J.Import visitImport(J.Import _import, Set<String> acc) {
                    return _import; // skip imports
                }

                @Override
                public J.Package visitPackage(J.Package pkg, Set<String> acc) {
                    return pkg; // skip package declaration
                }

                @Override
                public J.Identifier visitIdentifier(J.Identifier identifier, Set<String> acc) {
                    acc.add(identifier.getSimpleName());
                    return identifier;
                }
            }.visit(cu, usedIdentifiers);

            List<J.Import> keptImports = new ArrayList<>();
            boolean changed = false;
            for (J.Import imp : cu.getImports()) {
                String importedName = imp.getQualid().getSimpleName();
                if ("*".equals(importedName) || usedIdentifiers.contains(importedName)) {
                    keptImports.add(imp);
                } else {
                    changed = true;
                }
            }
            return changed ? cu.withImports(keptImports) : cu;
        }
    }
}
