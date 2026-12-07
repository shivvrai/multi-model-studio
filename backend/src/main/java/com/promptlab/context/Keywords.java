package com.promptlab.context;

import java.util.*;

/** Turns free text into a safe OR-style PostgreSQL tsquery string ("word1 | word2"). Only [a-z0-9] survive. */
public final class Keywords {
    private static final Set<String> STOP = Set.of("the", "and", "for", "with", "that", "this", "what", "which", "who", "how",
            "are", "was", "were", "you", "your", "can", "could", "would", "should", "about", "from", "into", "have", "has",
            "had", "does", "did", "not", "but", "our", "out", "use", "using", "then", "than", "them", "they", "there", "their",
            "will", "just", "also", "any", "all", "its", "it's", "please", "tell", "give", "make", "need", "want", "now");

    private Keywords() {}

    public static List<String> extract(String text, int max) {
        if (text == null) return List.of();
        LinkedHashSet<String> words = new LinkedHashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() < 3 || w.length() > 40 || STOP.contains(w)) continue;
            words.add(w);
            if (words.size() >= max) break;
        }
        return new ArrayList<>(words);
    }

    /** Returns null when no usable keyword exists. */
    public static String orQuery(String text) {
        List<String> w = extract(text, 16);
        return w.isEmpty() ? null : String.join(" | ", w);
    }
}
