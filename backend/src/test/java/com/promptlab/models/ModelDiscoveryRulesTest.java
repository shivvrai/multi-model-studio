package com.promptlab.models;

import com.promptlab.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The pure rules behind "models come from your API key": which listed ids are chat models, prices, pins. */
class ModelDiscoveryRulesTest {

    @Test
    void openAiListIsFilteredToChatModels() {
        for (String id : new String[]{"gpt-6-luna", "gpt-5-nano", "o4-mini", "o3", "chatgpt-4o-latest", "gpt-4.1"}) {
            assertThat(ModelDiscoveryService.isChatModel(id, true)).as(id).isTrue();
        }
        for (String id : new String[]{"text-embedding-3-small", "tts-1", "whisper-1", "gpt-4o-transcribe", "gpt-realtime",
                "gpt-image-1", "dall-e-3", "omni-moderation-latest", "gpt-4o-search-preview", "sora-2", "gpt-5-codex",
                "gpt-5-pro", "gpt-3.5-turbo-instruct", "davinci-002", "computer-use-preview", "o3-deep-research"}) {
            assertThat(ModelDiscoveryService.isChatModel(id, true)).as(id).isFalse();
        }
        // a compatible gateway can serve other vendors' models; only the type filter applies there
        assertThat(ModelDiscoveryService.isChatModel("meta-llama/llama-4-scout", false)).isTrue();
        assertThat(ModelDiscoveryService.isChatModel("meta-llama/llama-4-scout", true)).isFalse();
    }

    @Test
    void datedSnapshotsAreSkippedWhenTheAliasIsListed() {
        Set<String> all = Set.of("gpt-4o", "gpt-4o-2024-08-06", "gpt-4", "gpt-4-0613", "gpt-9-2030-01-01");
        assertThat(ModelDiscoveryService.isSnapshotOf("gpt-4o-2024-08-06", all)).isTrue();
        assertThat(ModelDiscoveryService.isSnapshotOf("gpt-4-0613", all)).isTrue();
        assertThat(ModelDiscoveryService.isSnapshotOf("gpt-9-2030-01-01", all)).isFalse(); // no alias, keep it
        assertThat(ModelDiscoveryService.isSnapshotOf("gpt-4o", all)).isFalse();
    }

    @Test
    void catalogMatchesByIdDatedIdOrDisplayName() {
        PriceCatalog c = new PriceCatalog();
        assertThat(c.find("anthropic", "claude-opus-4-1-20250805", null)).isPresent();
        assertThat(c.find("anthropic", "some-new-id", "Claude Haiku 5.5").orElseThrow().longContextThresholdTokens()).isEqualTo(100_000);
        assertThat(c.find("openai", "gpt-5-nano-2025-08-07", null)).isPresent();
        assertThat(c.find("openai", "claude-opus-4-1", null)).isEmpty(); // provider must match
        assertThat(c.find("openai", "acme-unknown", "Acme")).isEmpty();
        assertThat(c.entries()).allSatisfy(e -> {
            assertThat(e.input()).isNotNull();
            assertThat(e.output()).isNotNull();
            assertThat(e.source()).startsWith("https://");
        });
    }

    @Test
    void pinnedModelListsAcceptCommasSpacesAndSemicolons() {
        AppProperties p = new AppProperties("auto", "k", "", null, null, " gpt-a, gpt-b;gpt-a  gpt-c ", "", false, false, "x", "");
        assertThat(p.pinnedModels("openai")).containsExactly("gpt-a", "gpt-b", "gpt-c");
        assertThat(p.pinnedModels("anthropic")).isEmpty();
        assertThat(p.openaiBase()).isEqualTo("https://api.openai.com/v1");
        assertThat(p.hasAnyKey()).isTrue();
    }
}
