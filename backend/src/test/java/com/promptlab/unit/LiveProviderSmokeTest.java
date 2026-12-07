package com.promptlab.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promptlab.config.AppProperties;
import com.promptlab.providers.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OPTIONAL, costs real money (a few hundred tokens). Excluded from `mvn test`.
 * No model is assumed: name the one to call.
 * Run with:  OPENAI_API_KEY=... LIVE_OPENAI_MODEL=<id> ANTHROPIC_API_KEY=... LIVE_ANTHROPIC_MODEL=<id> mvn test -Plive-tests
 */
@Tag("live")
class LiveProviderSmokeTest {
    final AppProperties props = AppProperties.of("live", System.getenv("OPENAI_API_KEY"), System.getenv("ANTHROPIC_API_KEY"),
            System.getenv().getOrDefault("OPENAI_BASE_URL", "https://api.openai.com/v1"));
    final ObjectMapper om = new ObjectMapper();

    ProviderRequest req(String provider, String model) throws Exception {
        return new ProviderRequest(provider, model, "Return JSON only.",
                List.of(ChatMessage.user("Employee Name: Test Person\nGross Salary: 1000\nExtract employee_name and gross_salary.")), "JSON",
                om.readTree("{\"type\":\"object\",\"properties\":{\"employee_name\":{\"type\":\"string\"},\"gross_salary\":{\"type\":\"number\"}},\"required\":[\"employee_name\",\"gross_salary\"],\"additionalProperties\":false}"),
                1024, true, true);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "LIVE_OPENAI_MODEL", matches = ".+")
    void openAi() throws Exception {
        ProviderResult r = new OpenAiAdapter(props).execute(req("openai", System.getenv("LIVE_OPENAI_MODEL")));
        assertThat(r.usage().source()).isEqualTo(UsageSource.PROVIDER);
        assertThat(r.usage().inputTokens()).isPositive();
        assertThat(om.readTree(r.text()).has("employee_name")).isTrue();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ANTHROPIC_API_KEY", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "LIVE_ANTHROPIC_MODEL", matches = ".+")
    void anthropic() throws Exception {
        ProviderResult r = new AnthropicAdapter(props).execute(req("anthropic", System.getenv("LIVE_ANTHROPIC_MODEL")));
        assertThat(r.usage().source()).isEqualTo(UsageSource.PROVIDER);
        assertThat(r.usage().inputTokens()).isPositive();
        assertThat(om.readTree(r.text()).has("employee_name")).isTrue();
    }
}
