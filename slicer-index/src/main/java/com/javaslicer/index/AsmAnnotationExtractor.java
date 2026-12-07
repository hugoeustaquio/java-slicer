package com.javaslicer.index;

import com.javaslicer.model.AnnotationInfo;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;

import java.util.*;

final class AsmAnnotationExtractor {

    private AsmAnnotationExtractor() {}

    static List<AnnotationInfo> extract(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        List<AnnotationInfo> result = new ArrayList<>();
        if (visible != null) {
            for (AnnotationNode an : visible) {
                result.add(toAnnotationInfo(an));
            }
        }
        if (invisible != null) {
            for (AnnotationNode an : invisible) {
                result.add(toAnnotationInfo(an));
            }
        }
        return result;
    }

    static AnnotationInfo toAnnotationInfo(AnnotationNode node) {
        String fqn = AsmTypeUtils.typeToFqn(Type.getType(node.desc));
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (node.values != null) {
            for (int i = 0; i + 1 < node.values.size(); i += 2) {
                String key = (String) node.values.get(i);
                Object val = convertValue(node.values.get(i + 1));
                attrs.put(key, val);
            }
        }
        return new AnnotationInfo(fqn, attrs);
    }

    static Set<String> collectReferencedTypes(List<AnnotationInfo> annotations) {
        Set<String> types = new LinkedHashSet<>();
        for (AnnotationInfo ann : annotations) {
            types.add(ann.typeFqn());
            collectFromMap(ann.attributes(), types);
        }
        return types;
    }

    private static void collectFromMap(Map<String, Object> map, Set<String> out) {
        for (Object val : map.values()) {
            collectFromValue(val, out);
        }
    }

    private static void collectFromValue(Object val, Set<String> out) {
        if (val instanceof TypeRef ref) {
            out.add(ref.fqn());
        } else if (val instanceof AnnotationInfo nested) {
            out.add(nested.typeFqn());
            collectFromMap(nested.attributes(), out);
        } else if (val instanceof List<?> list) {
            for (Object item : list) {
                collectFromValue(item, out);
            }
        }
    }

    private static Object convertValue(Object raw) {
        if (raw instanceof Type t) {
            return new TypeRef(AsmTypeUtils.typeToFqn(t));
        }
        if (raw instanceof String[] enumVal && enumVal.length == 2) {
            // Enum constant: [descriptor, constantName]
            return AsmTypeUtils.typeToFqn(Type.getType(enumVal[0])) + "." + enumVal[1];
        }
        if (raw instanceof AnnotationNode nested) {
            return toAnnotationInfo(nested);
        }
        if (raw instanceof List<?> list) {
            List<Object> converted = new ArrayList<>(list.size());
            for (Object item : list) {
                converted.add(convertValue(item));
            }
            return Collections.unmodifiableList(converted);
        }
        return raw;
    }

    record TypeRef(String fqn) {
        @Override
        public String toString() {
            return fqn;
        }
    }
}
