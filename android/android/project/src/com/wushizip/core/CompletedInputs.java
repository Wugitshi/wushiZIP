package com.wushizip.core;

import java.util.*;

/** A completed queue entry is independent of the user's original file. */
public final class CompletedInputs {
    private CompletedInputs() {}

    public static <T> int remove(List<T> inputs, List<String> names, Map<T, ?> overrides,
        Collection<T> consumed, boolean fullyExpanded, boolean exported, boolean cancelled) {
        if (!fullyExpanded || !exported || cancelled) return 0;
        Set<T> completed = new HashSet<>(consumed);
        int removed = 0;
        for (int i = inputs.size() - 1; i >= 0; i--) {
            if (!completed.contains(inputs.get(i))) continue;
            overrides.remove(inputs.remove(i));
            names.remove(i);
            removed++;
        }
        return removed;
    }
}
