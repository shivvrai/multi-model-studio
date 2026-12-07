package com.promptlab.seed;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.*;

/**
 * Sample LLM eval suites shipped in {@code src/main/resources/samples/evals/*.json}. Each one targets a sample prompt
 * by name. Every input in them is synthetic.
 */
public final class SampleEvals {
    public static final String LOCATION = "classpath*:samples/evals/*.json";

    public record Case(String name, Map<String, String> variableValues, String expectedOutput, JsonNode checks) {}

    public record Suite(String file, String prompt, String name, String description, List<Case> cases) {}

    private SampleEvals() {}

    public static List<Suite> load() {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources(LOCATION);
            List<Suite> out = new ArrayList<>();
            for (Resource r : Arrays.stream(files).sorted(Comparator.comparing(Resource::getFilename)).toList()) {
                try (InputStream in = r.getInputStream()) {
                    JsonNode n = Jsons.MAPPER.readTree(in);
                    List<Case> cases = new ArrayList<>();
                    for (JsonNode c : n.path("cases")) {
                        Map<String, String> values = Jsons.MAPPER.convertValue(c.path("variableValues"),
                                new TypeReference<LinkedHashMap<String, String>>() {});
                        cases.add(new Case(c.path("name").asText(), values, c.path("expectedOutput").asText(null), c.path("checks")));
                    }
                    out.add(new Suite(r.getFilename(), n.path("prompt").asText(), n.path("name").asText(),
                            n.path("description").asText(null), cases));
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read sample eval suites", e);
        }
    }
}
