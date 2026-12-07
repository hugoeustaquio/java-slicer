package com.javaslicer.index;

import com.javaslicer.model.*;
import com.javaslicer.spi.BytecodeIndexer;
import com.javaslicer.spi.ProjectModel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public final class AsmBytecodeIndexer implements BytecodeIndexer {
    private static final Logger log = LoggerFactory.getLogger(AsmBytecodeIndexer.class);

    private final JarSymbolIndex jarSymbolIndex = new JarSymbolIndex();

    @Override
    public void index(ProjectModel project, ProgramGraph graph) {
        int jarClasses = jarSymbolIndex.indexArtifacts(project.resolvedArtifacts(), graph);
        log.info("Indexed {} classes across {} external artifacts", jarClasses, project.resolvedArtifacts().size());

        int projectClasses = 0;
        for (ProjectModel.ModuleModel module : project.modules()) {
            com.javaslicer.model.ModuleNode moduleNode = new com.javaslicer.model.ModuleNode(
                    module.moduleId(),
                    module.name(),
                    module.rootDir(),
                    module.buildFile(),
                    module.sourceDirs(),
                    module.resourceDirs(),
                    module.classesDir(),
                    module.parentModuleId()
            );
            graph.addNode(moduleNode);
            indexResources(module, graph);
            projectClasses += indexModuleClasses(module, graph);
        }
        log.info("Indexed {} project classes across {} modules", projectClasses, project.modules().size());
    }

    private void indexResources(ProjectModel.ModuleModel module, ProgramGraph graph) {
        for (Path resDir : module.resourceDirs()) {
            if (!Files.isDirectory(resDir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(resDir)) {
                walk.filter(Files::isRegularFile).forEach(file -> {
                    String rel = resDir.relativize(file).toString().replace('\\', '/');
                    ResourceNode rn = new ResourceNode(module.moduleId(), rel, file);
                    graph.addNode(rn);
                    graph.addEdge(rn.id(), NodeId.module(module.moduleId()), EdgeType.DECLARED_IN_MODULE, "");
                });
            } catch (IOException e) {
                log.warn("Failed to scan resource dir {}: {}", resDir, e.getMessage());
            }
        }
    }

    private int indexModuleClasses(ProjectModel.ModuleModel module, ProgramGraph graph) {
        Path classesDir = module.classesDir();
        if (classesDir == null || !Files.isDirectory(classesDir)) {
            return 0;
        }
        int count = 0;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> classFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".class"))
                    .filter(p -> !p.getFileName().toString().equals("module-info.class"))
                    .toList();
            for (Path classFile : classFiles) {
                indexClassFile(module, classFile, graph);
                count++;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to walk classes directory " + classesDir, e);
        }
        return count;
    }

    private void indexClassFile(ProjectModel.ModuleModel module, Path classFile, ProgramGraph graph) throws IOException {
        ClassNode cn = new ClassNode(Opcodes.ASM9);
        try (InputStream in = Files.newInputStream(classFile)) {
            new ClassReader(in).accept(cn, 0);
        }

        String fqn = AsmTypeUtils.internalToFqn(cn.name);
        String superFqn = AsmTypeUtils.internalToFqn(cn.superName);
        List<String> interfaceFqns = cn.interfaces == null
                ? List.of()
                : cn.interfaces.stream().map(AsmTypeUtils::internalToFqn).toList();
        String enclosingFqn = resolveEnclosingClass(cn);
        Path sourceFile = resolveSourceFile(module, fqn, cn.sourceFile);
        List<AnnotationInfo> classAnnotations = AsmAnnotationExtractor.extract(cn.visibleAnnotations, cn.invisibleAnnotations);

        TypeNode typeNode = new TypeNode(
                fqn,
                cn.name,
                TypeNode.Origin.PROJECT,
                module.moduleId(),
                sourceFile,
                superFqn,
                interfaceFqns,
                enclosingFqn,
                cn.access,
                cn.signature,
                classAnnotations,
                null
        );
        graph.addNode(typeNode);

        NodeId typeId = typeNode.id();
        graph.addEdge(typeId, NodeId.module(module.moduleId()), EdgeType.DECLARED_IN_MODULE, "");

        if (superFqn != null && !superFqn.equals("java.lang.Object")) {
            addTypeRefEdge(graph, typeId, superFqn, EdgeType.EXTENDS);
        }
        for (String iface : interfaceFqns) {
            addTypeRefEdge(graph, typeId, iface, EdgeType.IMPLEMENTS);
        }
        if (enclosingFqn != null) {
            addTypeRefEdge(graph, typeId, enclosingFqn, EdgeType.ENCLOSED_BY);
        }
        for (String annRef : AsmAnnotationExtractor.collectReferencedTypes(classAnnotations)) {
            addTypeRefEdge(graph, typeId, annRef, EdgeType.ANNOTATED_WITH);
        }
        for (String sigRef : AsmTypeUtils.extractTypesFromSignature(cn.signature)) {
            addTypeRefEdge(graph, typeId, sigRef, EdgeType.REFERENCES_TYPE);
        }

        // Index fields
        if (cn.fields != null) {
            for (org.objectweb.asm.tree.FieldNode asmField : cn.fields) {
                indexField(fqn, asmField, graph);
            }
        }

        // Index methods
        if (cn.methods != null) {
            for (org.objectweb.asm.tree.MethodNode asmMethod : cn.methods) {
                indexMethod(cn.name, fqn, asmMethod, graph);
            }
        }
    }

    private void indexField(String ownerFqn, org.objectweb.asm.tree.FieldNode asmField, ProgramGraph graph) {
        Type fieldType = Type.getType(asmField.desc);
        String fieldTypeFqn = AsmTypeUtils.descriptorToDisplayType(fieldType);
        List<AnnotationInfo> annotations = AsmAnnotationExtractor.extract(asmField.visibleAnnotations, asmField.invisibleAnnotations);

        com.javaslicer.model.FieldNode fieldNode = new com.javaslicer.model.FieldNode(
                ownerFqn,
                asmField.name,
                asmField.desc,
                fieldTypeFqn,
                asmField.signature,
                asmField.access,
                annotations
        );
        graph.addNode(fieldNode);

        NodeId fieldId = fieldNode.id();
        graph.addEdge(NodeId.type(ownerFqn), fieldId, EdgeType.CONTAINS, "");

        AsmTypeUtils.extractReferenceTypeFqn(fieldType)
                .ifPresent(ref -> addTypeRefEdge(graph, fieldId, ref, EdgeType.REFERENCES_TYPE));
        for (String sigRef : AsmTypeUtils.extractTypesFromSignature(asmField.signature)) {
            addTypeRefEdge(graph, fieldId, sigRef, EdgeType.REFERENCES_TYPE);
        }
        for (String annRef : AsmAnnotationExtractor.collectReferencedTypes(annotations)) {
            addTypeRefEdge(graph, fieldId, annRef, EdgeType.ANNOTATED_WITH);
        }
    }

    private void indexMethod(String ownerInternal, String ownerFqn, org.objectweb.asm.tree.MethodNode asmMethod, ProgramGraph graph) {
        Type methodType = Type.getMethodType(asmMethod.desc);
        List<String> paramTypes = Arrays.stream(methodType.getArgumentTypes())
                .map(AsmTypeUtils::descriptorToDisplayType)
                .toList();
        String returnType = AsmTypeUtils.descriptorToDisplayType(methodType.getReturnType());
        List<String> exceptions = asmMethod.exceptions == null
                ? List.of()
                : asmMethod.exceptions.stream().map(AsmTypeUtils::internalToFqn).toList();
        List<AnnotationInfo> annotations = AsmAnnotationExtractor.extract(asmMethod.visibleAnnotations, asmMethod.invisibleAnnotations);
        Map<Integer, List<AnnotationInfo>> paramAnnotations = extractParamAnnotations(asmMethod);
        Map<Integer, String> exclusiveParamFields = ConstructorParamAnalyzer.findExclusiveFieldAssignments(ownerInternal, asmMethod);

        com.javaslicer.model.MethodNode methodNode = new com.javaslicer.model.MethodNode(
                ownerFqn,
                asmMethod.name,
                asmMethod.desc,
                paramTypes,
                returnType,
                asmMethod.signature,
                asmMethod.access,
                exceptions,
                annotations,
                paramAnnotations,
                exclusiveParamFields
        );
        graph.addNode(methodNode);

        NodeId methodId = methodNode.id();
        graph.addEdge(NodeId.type(ownerFqn), methodId, EdgeType.CONTAINS, "");

        // Signature, parameter, return, exception, and annotation references
        for (Type argType : methodType.getArgumentTypes()) {
            AsmTypeUtils.extractReferenceTypeFqn(argType)
                    .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
        }
        AsmTypeUtils.extractReferenceTypeFqn(methodType.getReturnType())
                .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
        for (String ex : exceptions) {
            addTypeRefEdge(graph, methodId, ex, EdgeType.REFERENCES_TYPE);
        }
        for (String sigRef : AsmTypeUtils.extractTypesFromSignature(asmMethod.signature)) {
            addTypeRefEdge(graph, methodId, sigRef, EdgeType.REFERENCES_TYPE);
        }
        for (String annRef : AsmAnnotationExtractor.collectReferencedTypes(annotations)) {
            addTypeRefEdge(graph, methodId, annRef, EdgeType.ANNOTATED_WITH);
        }
        for (List<AnnotationInfo> pAnns : paramAnnotations.values()) {
            for (String annRef : AsmAnnotationExtractor.collectReferencedTypes(pAnns)) {
                addTypeRefEdge(graph, methodId, annRef, EdgeType.ANNOTATED_WITH);
            }
        }

        // Bytecode body instructions
        if (asmMethod.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : asmMethod.tryCatchBlocks) {
                if (tcb.type != null) {
                    addTypeRefEdge(graph, methodId, AsmTypeUtils.internalToFqn(tcb.type), EdgeType.REFERENCES_TYPE);
                }
            }
        }

        if (asmMethod.instructions != null) {
            for (AbstractInsnNode insn = asmMethod.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode mi) {
                    String targetOwner = internalOwnerToFqn(mi.owner);
                    if (targetOwner != null) {
                        NodeId targetMethodId = NodeId.method(targetOwner, mi.name, mi.desc);
                        graph.addEdge(methodId, targetMethodId, EdgeType.CALLS, mi.getOpcode() == Opcodes.INVOKEINTERFACE ? "invokeinterface" : "invoke");
                        addTypeRefEdge(graph, methodId, targetOwner, EdgeType.REFERENCES_TYPE);
                    }
                } else if (insn instanceof FieldInsnNode fi) {
                    String targetOwner = internalOwnerToFqn(fi.owner);
                    if (targetOwner != null) {
                        EdgeType edgeType = (fi.getOpcode() == Opcodes.PUTFIELD || fi.getOpcode() == Opcodes.PUTSTATIC)
                                ? EdgeType.WRITES_FIELD
                                : EdgeType.READS_FIELD;
                        graph.addEdge(methodId, NodeId.field(targetOwner, fi.name), edgeType, "");
                        addTypeRefEdge(graph, methodId, targetOwner, EdgeType.REFERENCES_TYPE);
                        AsmTypeUtils.extractReferenceTypeFqn(Type.getType(fi.desc))
                                .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                    }
                } else if (insn instanceof TypeInsnNode ti) {
                    String targetType = internalOwnerToFqn(ti.desc);
                    if (targetType != null) {
                        EdgeType edgeType = ti.getOpcode() == Opcodes.NEW ? EdgeType.INSTANTIATES : EdgeType.REFERENCES_TYPE;
                        addTypeRefEdge(graph, methodId, targetType, edgeType);
                    }
                } else if (insn instanceof MultiANewArrayInsnNode ma) {
                    AsmTypeUtils.extractReferenceTypeFqn(Type.getType(ma.desc))
                            .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                } else if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type t) {
                    AsmTypeUtils.extractReferenceTypeFqn(t)
                            .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                } else if (insn instanceof InvokeDynamicInsnNode indy) {
                    // Capture lambda / method reference targets
                    Type indyType = Type.getMethodType(indy.desc);
                    AsmTypeUtils.extractReferenceTypeFqn(indyType.getReturnType())
                            .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                    if (indy.bsmArgs != null) {
                        for (Object arg : indy.bsmArgs) {
                            if (arg instanceof Handle h) {
                                String targetOwner = internalOwnerToFqn(h.getOwner());
                                if (targetOwner != null) {
                                    graph.addEdge(methodId, NodeId.method(targetOwner, h.getName(), h.getDesc()), EdgeType.CALLS, "invokedynamic");
                                    addTypeRefEdge(graph, methodId, targetOwner, EdgeType.REFERENCES_TYPE);
                                }
                            } else if (arg instanceof Type t && t.getSort() == Type.METHOD) {
                                for (Type at : t.getArgumentTypes()) {
                                    AsmTypeUtils.extractReferenceTypeFqn(at)
                                            .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                                }
                                AsmTypeUtils.extractReferenceTypeFqn(t.getReturnType())
                                        .ifPresent(ref -> addTypeRefEdge(graph, methodId, ref, EdgeType.REFERENCES_TYPE));
                            }
                        }
                    }
                }
            }
        }
    }

    private Map<Integer, List<AnnotationInfo>> extractParamAnnotations(org.objectweb.asm.tree.MethodNode asmMethod) {
        Map<Integer, List<AnnotationInfo>> result = new LinkedHashMap<>();
        int max = Math.max(
                asmMethod.visibleParameterAnnotations == null ? 0 : asmMethod.visibleParameterAnnotations.length,
                asmMethod.invisibleParameterAnnotations == null ? 0 : asmMethod.invisibleParameterAnnotations.length
        );
        for (int i = 0; i < max; i++) {
            List<AnnotationNode> vis = (asmMethod.visibleParameterAnnotations != null && i < asmMethod.visibleParameterAnnotations.length)
                    ? asmMethod.visibleParameterAnnotations[i] : null;
            List<AnnotationNode> invis = (asmMethod.invisibleParameterAnnotations != null && i < asmMethod.invisibleParameterAnnotations.length)
                    ? asmMethod.invisibleParameterAnnotations[i] : null;
            List<AnnotationInfo> list = AsmAnnotationExtractor.extract(vis, invis);
            if (!list.isEmpty()) {
                result.put(i, list);
            }
        }
        return result;
    }

    private void addTypeRefEdge(ProgramGraph graph, NodeId source, String targetFqn, EdgeType edgeType) {
        if (targetFqn == null || AsmTypeUtils.isJavaLangOrPrimitive(targetFqn)) {
            return;
        }
        NodeId targetId = NodeId.type(targetFqn);
        graph.addEdge(source, targetId, edgeType, "");
        // Ensure artifact link is recorded for external types
        graph.findArtifactForType(targetFqn).ifPresent(artifact ->
                graph.addEdge(targetId, artifact.id(), EdgeType.PROVIDED_BY_ARTIFACT, artifact.coordinates()));
    }

    private String internalOwnerToFqn(String owner) {
        if (owner == null || owner.isBlank()) {
            return null;
        }
        if (owner.startsWith("[")) {
            return AsmTypeUtils.extractReferenceTypeFqn(Type.getType(owner)).orElse(null);
        }
        return AsmTypeUtils.internalToFqn(owner);
    }

    private String resolveEnclosingClass(ClassNode cn) {
        if (cn.outerClass != null) {
            return AsmTypeUtils.internalToFqn(cn.outerClass);
        }
        int dollar = cn.name.lastIndexOf('$');
        if (dollar > 0) {
            return AsmTypeUtils.internalToFqn(cn.name.substring(0, dollar));
        }
        return null;
    }

    private Path resolveSourceFile(ProjectModel.ModuleModel module, String fqn, String sourceFileName) {
        String pkg = "";
        int lastDot = fqn.lastIndexOf('.');
        if (lastDot >= 0) {
            pkg = fqn.substring(0, lastDot);
        }
        String pkgPath = pkg.replace('.', '/');
        String topClass = lastDot >= 0 ? fqn.substring(lastDot + 1) : fqn;
        int dollar = topClass.indexOf('$');
        if (dollar >= 0) {
            topClass = topClass.substring(0, dollar);
        }

        List<String> candidates = new ArrayList<>();
        if (sourceFileName != null && !sourceFileName.isBlank()) {
            candidates.add(sourceFileName);
        }
        candidates.add(topClass + ".java");

        for (Path srcDir : module.sourceDirs()) {
            for (String candidate : candidates) {
                Path p = pkgPath.isEmpty() ? srcDir.resolve(candidate) : srcDir.resolve(pkgPath).resolve(candidate);
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        return null;
    }
}
