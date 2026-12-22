package dev.spancase.core.recording;

import java.util.*;

/**
 * Comparison-only exclusions for exact scalar paths, rooted at the payload. Use /name for object
 * members and /0 for array indices. Tool rules apply only to the named tool.
 */
public record Normalization(Set<String> modelPaths, Map<String, Set<String>> toolPaths) {
    public static final Normalization NONE = new Normalization(Set.of(), Map.of());

    public Normalization {
        modelPaths = paths(modelPaths);
        var copy = new HashMap<String, Set<String>>();
        toolPaths.forEach(
                (tool, rules) -> {
                    if (!CapturePolicy.safeLabel(tool))
                        throw new IllegalArgumentException("Invalid tool label");
                    copy.put(tool, paths(rules));
                });
        toolPaths = Map.copyOf(copy);
    }

    private static Set<String> paths(Set<String> paths) {
        for (String path : paths) {
            if (!path.startsWith("/")) throw new IllegalArgumentException("Expected a rooted path");
            for (String segment : path.substring(1).split("/", -1)) {
                if (!CapturePolicy.safeLabel(segment) || segment.contains("."))
                    throw new IllegalArgumentException("Expected an exact field or array index");
            }
        }
        return Set.copyOf(paths);
    }

    @Override
    public String toString() {
        return "Normalization[modelPaths="
                + modelPaths.size()
                + ", tools="
                + toolPaths.size()
                + "]";
    }
}
