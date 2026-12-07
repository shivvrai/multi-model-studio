package com.promptlab.unit;

import com.promptlab.json.JsonValidationService;
import com.promptlab.prompts.PromptVariable;
import com.promptlab.prompts.TemplateEngine;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.DemoAdapter;
import com.promptlab.providers.ProviderRequest;
import com.promptlab.seed.SamplePrompts;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped sample prompts must be usable as-is: valid schemas, declared variables, runnable defaults. */
class SamplePromptsTest {
    final JsonValidationService json = new JsonValidationService();

    @Test
    void samplesAreWellFormedAndRunInDemoMode() throws Exception {
        List<SamplePrompts.Sample> samples = SamplePrompts.load();
        assertThat(samples).hasSizeGreaterThanOrEqualTo(4);
        assertThat(samples).extracting(SamplePrompts.Sample::name).contains("Customer value classification");
        assertThat(samples.stream().filter(s -> s.outputFormat().equals("JSON")).count()).isGreaterThanOrEqualTo(3);

        for (SamplePrompts.Sample s : samples) {
            // every {{variable}} is declared and has a synthetic example value
            var declared = s.variables().stream().collect(Collectors.toMap(PromptVariable::name, v -> v));
            assertThat(declared.keySet()).as(s.file()).containsAll(TemplateEngine.variablesIn(s.systemInstructions(), s.userTemplate()));
            Map<String, String> values = new HashMap<>();
            declared.values().forEach(v -> values.put(v.name(), v.defaultValue()));
            var rendered = TemplateEngine.render(s.userTemplate(), values, java.util.Set.<String>of());
            assertThat(rendered.missing()).as(s.file()).isEmpty();

            if (s.outputFormat().equals("JSON")) {
                assertThat(s.outputSchema()).as(s.file()).isNotNull();
                assertThat(json.checkSchema(s.outputSchema())).as(s.file()).isEmpty();
                // the demo adapter's output for the sample validates, so the walkthrough shows VALID / VALID
                var req = new ProviderRequest("openai", "gpt-6-luna", s.systemInstructions(), List.of(ChatMessage.user(rendered.text())),
                        "JSON", s.outputSchema(), 500, true, false);
                var result = json.validate(new DemoAdapter().execute(req).text(), s.outputSchema());
                assertThat(result.schemaErrors()).as(s.file()).isEmpty();
            } else {
                assertThat(s.outputSchema()).as(s.file()).isNull();
            }
        }
    }
}
