package com.promptlab.seed;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.common.Jsons;
import com.promptlab.prompts.PromptVariable;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The sample prompts and JSON schemas shipped in {@code src/main/resources/samples/prompts/*.json}.
 * They are plain files so they can be read, copied into the UI or reused elsewhere; the seeder loads them on start.
 * Every input in them is synthetic.
 */
public final class SamplePrompts {
    public static final String LOCATION = "classpath*:samples/prompts/*.json";

    public record Sample(String file, String name, String description, String category, String status, String systemInstructions,
                         String userTemplate, List<PromptVariable> variables, String outputFormat, JsonNode outputSchema,
                         List<String> memoryTypes, boolean memoryWrite, String icon) {}

    private SamplePrompts() {}

    public static List<Sample> load() {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources(LOCATION);
            List<Sample> out = new ArrayList<>();
            for (Resource r : Arrays.stream(files).sorted(Comparator.comparing(Resource::getFilename)).toList()) {
                try (InputStream in = r.getInputStream()) {
                    JsonNode n = Jsons.MAPPER.readTree(in);
                    List<PromptVariable> vars = new ArrayList<>();
                    for (JsonNode v : n.path("variables")) vars.add(Jsons.MAPPER.treeToValue(v, PromptVariable.class));
                    JsonNode schema = n.path("outputSchema");
                    List<String> memTypes = null;
                    if (n.has("memoryTypes") && n.get("memoryTypes").isArray()) {
                        memTypes = new ArrayList<>();
                        for (JsonNode mt : n.get("memoryTypes")) memTypes.add(mt.asText());
                    }
                    boolean memWrite = !n.has("memoryWrite") || n.path("memoryWrite").asBoolean(true);
                    String icon = n.path("icon").asText(null);
                    out.add(new Sample(r.getFilename(), n.path("name").asText(), n.path("description").asText(null),
                            n.path("category").asText(null),
                            n.path("status").asText("DRAFT"), n.path("systemInstructions").asText(""), n.path("userTemplate").asText(),
                            vars, n.path("outputFormat").asText("TEXT"), schema.isMissingNode() || schema.isNull() ? null : schema,
                            memTypes, memWrite, icon));
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read sample prompts", e);
        }
    }
}
