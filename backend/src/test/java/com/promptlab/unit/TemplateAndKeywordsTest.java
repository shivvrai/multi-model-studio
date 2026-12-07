package com.promptlab.unit;

import com.promptlab.context.Keywords;
import com.promptlab.prompts.TemplateEngine;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateAndKeywordsTest {
    @Test
    void findsAndRendersVariables() {
        String t = "Extract for {{ employee_name }} from {{document_text}}; again {{employee_name}}";
        assertThat(TemplateEngine.variablesIn(t)).containsExactly("employee_name", "document_text");
        var r = TemplateEngine.render(t, Map.of("employee_name", "Meera", "document_text", "doc {{evil}}"), Set.of());
        assertThat(r.missing()).isEmpty();
        assertThat(r.text()).isEqualTo("Extract for Meera from doc {{evil}}; again Meera"); // values are not re-expanded
    }

    @Test
    void reportsMissingAndAllowsOptional() {
        var r = TemplateEngine.render("{{a}} {{b}} {{c}}", Map.of("a", "1"), Set.of("c"));
        assertThat(r.missing()).containsExactly("b");
    }

    @Test
    void keywordQueryIsSanitised() {
        assertThat(Keywords.orQuery("How should we store 'salary' amounts?! ; DROP TABLE")).isEqualTo("store | salary | amounts | drop | table");
        assertThat(Keywords.orQuery("is it ok?")).isNull();
    }
}
