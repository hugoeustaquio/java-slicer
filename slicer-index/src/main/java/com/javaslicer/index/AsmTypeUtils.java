package com.javaslicer.index;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.signature.SignatureVisitor;

import java.util.*;

public final class AsmTypeUtils {

    private AsmTypeUtils() {}

    public static String internalToFqn(String internalName) {
        if (internalName == null) {
            return null;
        }
        return internalName.replace('/', '.');
    }

    public static String typeToFqn(Type type) {
        if (type == null) {
            return null;
        }
        return switch (type.getSort()) {
            case Type.ARRAY -> typeToFqn(type.getElementType());
            case Type.OBJECT -> type.getClassName();
            default -> type.getClassName();
        };
    }

    public static String descriptorToDisplayType(Type type) {
        if (type == null) {
            return "void";
        }
        if (type.getSort() == Type.ARRAY) {
            return descriptorToDisplayType(type.getElementType()) + "[]".repeat(type.getDimensions());
        }
        return type.getClassName();
    }

    public static Optional<String> extractReferenceTypeFqn(Type type) {
        if (type == null) {
            return Optional.empty();
        }
        if (type.getSort() == Type.ARRAY) {
            return extractReferenceTypeFqn(type.getElementType());
        }
        if (type.getSort() == Type.OBJECT) {
            return Optional.of(type.getClassName());
        }
        return Optional.empty();
    }

    public static Set<String> extractTypesFromSignature(String signature) {
        if (signature == null || signature.isBlank()) {
            return Set.of();
        }
        Set<String> types = new LinkedHashSet<>();
        try {
            new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
                @Override
                public void visitClassType(String name) {
                    types.add(internalToFqn(name));
                }
            });
        } catch (Exception ignored) {
            // Malformed or synthetic signature: fall back gracefully
        }
        return types;
    }

    public static boolean isJavaLangOrPrimitive(String fqn) {
        if (fqn == null || fqn.isBlank()) {
            return true;
        }
        return switch (fqn) {
            case "void", "boolean", "byte", "char", "short", "int", "long", "float", "double",
                 "java.lang.Object", "java.lang.String", "java.lang.Class", "java.lang.Enum",
                 "java.lang.Record", "java.lang.Throwable", "java.lang.Exception",
                 "java.lang.RuntimeException", "java.lang.Override", "java.lang.Deprecated",
                 "java.lang.SuppressWarnings" -> true;
            default -> false;
        };
    }
}
