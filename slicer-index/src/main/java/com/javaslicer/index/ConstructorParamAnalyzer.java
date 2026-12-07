package com.javaslicer.index;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.*;

/**
 * Inspects constructor ({@code <init>}) bytecode to identify parameters that are
 * exclusively assigned to an instance field on {@code this} (e.g. {@code this.foo = foo;})
 * and never read anywhere else in the constructor.
 */
final class ConstructorParamAnalyzer {

    private ConstructorParamAnalyzer() {}

    static Map<Integer, String> findExclusiveFieldAssignments(String ownerInternalName, MethodNode method) {
        if (!"<init>".equals(method.name) || method.instructions == null || method.instructions.size() == 0) {
            return Map.of();
        }
        Type[] argTypes = Type.getArgumentTypes(method.desc);
        if (argTypes.length == 0) {
            return Map.of();
        }

        // Map local variable slot -> 0-based parameter index
        Map<Integer, Integer> slotToParamIndex = new HashMap<>();
        int slot = 1; // slot 0 is 'this'
        for (int i = 0; i < argTypes.length; i++) {
            slotToParamIndex.put(slot, i);
            slot += argTypes[i].getSize();
        }

        Map<Integer, String> candidateField = new HashMap<>();
        Set<Integer> disqualifiedParams = new HashSet<>();

        AbstractInsnNode[] insns = method.instructions.toArray();
        for (int i = 0; i < insns.length; i++) {
            AbstractInsnNode insn = insns[i];
            if (insn instanceof VarInsnNode varInsn) {
                Integer paramIdx = slotToParamIndex.get(varInsn.var);
                if (paramIdx == null) {
                    continue;
                }
                if (isLoadOpcode(varInsn.getOpcode())) {
                    // Check exact pattern: ALOAD 0 ; <LOAD param> ; PUTFIELD owner.field
                    AbstractInsnNode prev = previousRealInsn(insns, i);
                    AbstractInsnNode next = nextRealInsn(insns, i);
                    if (prev instanceof VarInsnNode prevVar
                            && prevVar.getOpcode() == Opcodes.ALOAD
                            && prevVar.var == 0
                            && next instanceof FieldInsnNode putField
                            && putField.getOpcode() == Opcodes.PUTFIELD
                            && putField.owner.equals(ownerInternalName)) {
                        String existing = candidateField.putIfAbsent(paramIdx, putField.name);
                        if (existing != null && !existing.equals(putField.name)) {
                            disqualifiedParams.add(paramIdx);
                        }
                    } else {
                        // Used for something other than `this.field = param`
                        disqualifiedParams.add(paramIdx);
                    }
                } else {
                    // Parameter slot overwritten
                    disqualifiedParams.add(paramIdx);
                }
            }
        }

        Map<Integer, String> result = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : candidateField.entrySet()) {
            if (!disqualifiedParams.contains(entry.getKey())) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private static boolean isLoadOpcode(int opcode) {
        return opcode == Opcodes.ALOAD
                || opcode == Opcodes.ILOAD
                || opcode == Opcodes.LLOAD
                || opcode == Opcodes.FLOAD
                || opcode == Opcodes.DLOAD;
    }

    private static AbstractInsnNode previousRealInsn(AbstractInsnNode[] insns, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (isRealInsn(insns[i])) {
                return insns[i];
            }
        }
        return null;
    }

    private static AbstractInsnNode nextRealInsn(AbstractInsnNode[] insns, int index) {
        for (int i = index + 1; i < insns.length; i++) {
            if (isRealInsn(insns[i])) {
                return insns[i];
            }
        }
        return null;
    }

    private static boolean isRealInsn(AbstractInsnNode insn) {
        int type = insn.getType();
        return type != AbstractInsnNode.LINE && type != AbstractInsnNode.LABEL && type != AbstractInsnNode.FRAME;
    }
}
