package com.javaslicer.model;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public record AnnotationInfo(String typeFqn, Map<String, Object> attributes) {
    public AnnotationInfo {
        attributes = attributes == null ? Map.of() : Collections.unmodifiableMap(attributes);
    }

    public Optional<String> getString(String key) {
        Object val = attributes.get(key);
        return val instanceof String s ? Optional.of(s) : Optional.empty();
    }

    @SuppressWarnings("unchecked")
    public List<String> getStringList(String key) {
        Object val = attributes.get(key);
        if (val instanceof String s) {
            return List.of(s);
        }
        if (val instanceof List<?> list) {
            return list.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList();
        }
        return List.of();
    }
}
