package dev.mihomod.bridge.app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Explicit trailing {tag} names are the only relay-folding marker. */
final class RelayNames {
    private static final Pattern NAME = Pattern.compile("^([^{}\\r\\n]+)\\{([^{}\\r\\n]+)\\}$");

    private RelayNames() {}

    static String base(String name) {
        Matcher match = NAME.matcher(name);
        if (!match.matches() || match.group(1).trim().isEmpty() || match.group(2).trim().isEmpty())
            return null;
        return match.group(1);
    }

    static Map<String, List<String>> group(List<String> names) {
        Set<String> present = new HashSet<>(names);
        Map<String, List<String>> variants = new LinkedHashMap<>();
        for (String name : names) {
            String base = base(name);
            if (base != null && present.contains(base))
                variants.computeIfAbsent(base, ignored -> new ArrayList<>()).add(name);
        }
        return variants;
    }
}
