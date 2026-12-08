package com.promptlab.it;

import com.promptlab.TestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Edge cases from the pre-deployment review: bad filter values and wrong Accept headers get clear 4xx answers. */
class ApiEdgeCasesIT extends TestSupport {

    @Test
    void unknownFilterValuesAreRejectedAndKnownOnesAccepted() throws Exception {
        assertThat(doGet("admin", "/api/analytics/usage?basis=BOGUS", 400).path("message").asText()).contains("PROVIDER_USAGE");
        doGet("admin", "/api/analytics/usage?basis=live", 200);
        doGet("admin", "/api/analytics/usage", 200);
        assertThat(doGet("admin", "/api/experiments?status=BOGUS", 400).path("message").asText()).contains("SUCCEEDED");
        doGet("admin", "/api/experiments?status=failed", 200);
    }

    @Test
    void streamingEndpointWithJsonOnlyAcceptIs406NotServerError() throws Exception {
        setMode("DEMO");
        MvcResult r = mvc.perform(post("/api/experiments/stream")
                        .with(httpBasic("creator", PW))
                        .header("Accept", "application/json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("userTemplate", "Hello",
                                "modelIds", List.of(modelId("gpt-6-luna")))))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(406);
        assertThat(mapper.readTree(r.getResponse().getContentAsString()).path("code").asText()).isEqualTo("NOT_ACCEPTABLE");
    }
}
