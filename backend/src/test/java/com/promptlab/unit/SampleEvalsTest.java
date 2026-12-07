package com.promptlab.unit;

import com.promptlab.evals.EvalGrader;
import com.promptlab.json.JsonValidationService;
import com.promptlab.prompts.PromptVariable;
import com.promptlab.seed.SampleEvals;
import com.promptlab.seed.SamplePrompts;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped eval suites must match their sample prompts, and each reference answer must pass its own rule checks. */
class SampleEvalsTest {
    final JsonValidationService json = new JsonValidationService();

    @Test
    void suitesMatchTheirPromptsAndReferenceAnswersPass() {
        Map<String, SamplePrompts.Sample> prompts = SamplePrompts.load().stream()
                .collect(Collectors.toMap(SamplePrompts.Sample::name, Function.identity()));
        var suites = SampleEvals.load();
        assertThat(suites).hasSizeGreaterThanOrEqualTo(2);
        for (SampleEvals.Suite s : suites) {
            SamplePrompts.Sample p = prompts.get(s.prompt());
            assertThat(p).as(s.file() + " targets a sample prompt").isNotNull();
            assertThat(s.cases()).as(s.file()).hasSizeGreaterThanOrEqualTo(3);
            var declared = p.variables().stream().map(PromptVariable::name).collect(Collectors.toSet());
            for (SampleEvals.Case c : s.cases()) {
                String where = s.file() + " / " + c.name();
                assertThat(declared).as(where).containsAll(c.variableValues().keySet());
                assertThat(c.variableValues().values()).as(where).allSatisfy(v -> assertThat(v).contains("SYNTHETIC"));
                assertThat(EvalGrader.validate(c.checks())).as(where).isEmpty();
                var v = json.validate(c.expectedOutput(), p.outputSchema());
                assertThat(v.schemaErrors()).as(where + " expected output vs schema").isEmpty();
                var grade = EvalGrader.grade(c.checks(), new EvalGrader.Outcome(true, null, c.expectedOutput(), v.parsed(),
                        v.schemaStatus().name(), 100, null), null);
                assertThat(grade.checks()).as(where + " reference answer vs its checks")
                        .allSatisfy(r -> assertThat(r.status()).isIn(EvalGrader.Status.PASS, EvalGrader.Status.SKIPPED));
            }
        }
    }
}
