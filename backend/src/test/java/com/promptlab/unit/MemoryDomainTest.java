package com.promptlab.unit;

import com.promptlab.finance.FinanceModels.ComputedMetric;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.memory.*;
import com.promptlab.memory.MemoryExtractor.Candidate;
import com.promptlab.memory.MemoryExtractor.Clarity;
import com.promptlab.memory.MemoryExtractor.ExtractionPlan;
import com.promptlab.memory.MemoryExtractor.Subject;
import com.promptlab.memory.MemoryExtractor.Tense;
import com.promptlab.memory.MemoryModels.AskMessageDto;
import com.promptlab.memory.MemoryModels.MemoryItem;
import com.promptlab.memory.MemoryModels.MemoryKey;
import com.promptlab.memory.MemoryModels.MemoryValue;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ChatMessage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryDomainTest {

    private static final List<MemoryKey> KEYS = List.of(
            new MemoryKey("name", "PROFILE", "Name", "NONE", List.of("my name"), false),
            new MemoryKey("city", "PROFILE", "City", "NONE", List.of("live in", "moved to"), false),
            new MemoryKey("preferred_answer_style", "PREFERENCE", "Answer style", "NONE", List.of("short answers"), false),
            new MemoryKey("occupation", "WORK", "Occupation", "NONE", List.of("work as"), false),
            new MemoryKey("education_level", "EDUCATION", "Education level", "NONE", List.of("studying"), false),
            new MemoryKey("goals_short_term", "GOAL", "Goals", "NONE", List.of("goal"), false),
            new MemoryKey("health_notes", "HEALTH", "Health", "NONE", List.of("allergy"), true)
    );

    private static final List<FinanceField> FIN_FIELDS = List.of(
            new FinanceField("gross_salary", "Gross salary", "INCOME", "MONTHLY", List.of("salary")),
            new FinanceField("bonus", "Annual bonus", "INCOME", "ANNUAL", List.of("bonus")),
            new FinanceField("home_loan_emi", "Home loan EMI", "LOAN", "MONTHLY", List.of("home loan"))
    );

    @Test
    void safetyFilterBlocksSecretsAndBankAccountsAndMasksNationalIds() {
        assertThat(MemorySafetyFilter.containsSecret("My password is secret123")).isTrue();
        assertThat(MemorySafetyFilter.containsSecret("OTP is 445566")).isTrue();
        assertThat(MemorySafetyFilter.containsSecret("Bank account number is 987654321012")).isTrue();
        assertThat(MemorySafetyFilter.containsSecret("A/C no: 11223344556677")).isTrue();
        assertThat(MemorySafetyFilter.containsSecret("My salary is 70000")).isFalse();

        String masked = MemorySafetyFilter.maskSensitiveIds("PAN ABCDE1234F and Aadhaar 1234 5678 9012");
        assertThat(masked).doesNotContain("ABCDE1234F").contains("XXXXXX234F");
        assertThat(masked).doesNotContain("1234 5678 9012").contains("XXXXXXXX9012");
    }

    @Test
    void extractorCoversGeneralLifeWorkEducationPreferencesHealthAndFinanceSentences() {
        ExtractionPlan p1 = MemoryExtractor.extractDeterministic(
                "My name is Kabir. I live in Pune and prefer short answers.", KEYS, FIN_FIELDS);
        assertThat(p1.candidates()).anyMatch(c -> "PROFILE".equals(c.type()) && "name".equals(c.key()) && c.text().contains("Kabir"));
        assertThat(p1.candidates()).anyMatch(c -> "PROFILE".equals(c.type()) && "city".equals(c.key()) && c.text().contains("Pune"));
        assertThat(p1.candidates()).anyMatch(c -> "PREFERENCE".equals(c.type()) && "preferred_answer_style".equals(c.key()));

        ExtractionPlan nursing = MemoryExtractor.extractDeterministic(
                "I'm a nursing student in Pune and prefer concise bullet points.", KEYS, FIN_FIELDS);
        assertThat(nursing.candidates()).anyMatch(c -> "EDUCATION".equals(c.type()) && "education_level".equals(c.key()));
        assertThat(nursing.candidates()).anyMatch(c -> "PROFILE".equals(c.type()) && "city".equals(c.key()) && c.text().contains("Pune"));

        ExtractionPlan work = MemoryExtractor.extractDeterministic(
                "I work as a data analyst. I'm building a payroll dashboard. My skills are Java and SQL.", KEYS, FIN_FIELDS);
        assertThat(work.candidates()).anyMatch(c -> "occupation".equals(c.key()) && "WORK".equals(c.type()));
        assertThat(work.candidates()).anyMatch(c -> "current_project".equals(c.key()));
        assertThat(work.candidates()).anyMatch(c -> "skills".equals(c.key()));

        ExtractionPlan sensitive = MemoryExtractor.extractDeterministic("I'm allergic to peanuts", KEYS, FIN_FIELDS);
        assertThat(sensitive.candidates()).anyMatch(c -> "HEALTH".equals(c.type()) && c.sensitiveCategory() && !c.explicitRemember());

        ExtractionPlan explicitSensitive = MemoryExtractor.extractDeterministic("Remember this: I'm allergic to shellfish", KEYS, FIN_FIELDS);
        assertThat(explicitSensitive.candidates()).anyMatch(c -> "HEALTH".equals(c.type()) && c.explicitRemember());

        ExtractionPlan change = MemoryExtractor.extractDeterministic("I moved to Bengaluru", KEYS, FIN_FIELDS);
        assertThat(change.candidates()).anyMatch(c -> "city".equals(c.key()) && c.changeSignal());

        ExtractionPlan ephemeral = MemoryExtractor.extractDeterministic("I'm feeling tired today", KEYS, FIN_FIELDS);
        assertThat(ephemeral.candidates()).isEmpty();

        ExtractionPlan fillerName = MemoryExtractor.extractDeterministic("my name is by te way asha", KEYS, FIN_FIELDS);
        assertThat(fillerName.candidates()).anyMatch(c ->
                "PROFILE".equals(c.type()) && "name".equals(c.key()) && "Asha".equals(c.text()));
        assertThat(fillerName.candidates()).noneMatch(c -> c.text().toLowerCase().contains("by te"));

        ExtractionPlan interestTopic = MemoryExtractor.extractDeterministic(
                "hi my ineterset topic is physcis can you tell me some abou quantum physcis and how it works",
                KEYS, FIN_FIELDS);
        assertThat(interestTopic.candidates()).anyMatch(c ->
                "PERSONAL".equals(c.type()) && "hobbies".equals(c.key())
                        && c.text().toLowerCase().contains("physcis"));
    }

    @Test
    void extractorRespectsThirdPartyHypotheticalPastVagueAndForgetCommands() {
        ExtractionPlan third = MemoryExtractor.extractDeterministic("My friend earns 50 lakh", KEYS, FIN_FIELDS);
        assertThat(third.candidates()).allMatch(c -> c.subject() == Subject.OTHER);

        ExtractionPlan hyp = MemoryExtractor.extractDeterministic("If I earned 1 crore, I'd buy a boat", KEYS, FIN_FIELDS);
        assertThat(hyp.candidates()).allMatch(c -> c.subject() == Subject.HYPOTHETICAL);

        ExtractionPlan past = MemoryExtractor.extractDeterministic("My salary was 50000 last year", KEYS, FIN_FIELDS);
        assertThat(past.candidates()).anyMatch(c -> c.tense() == Tense.PAST);

        ExtractionPlan vague = MemoryExtractor.extractDeterministic("Bonus maybe 50k", KEYS, FIN_FIELDS);
        assertThat(vague.candidates()).anyMatch(c -> "bonus".equals(c.key()) && c.clarity() == Clarity.VAGUE);

        ExtractionPlan forget = MemoryExtractor.extractDeterministic("Forget that", KEYS, FIN_FIELDS);
        assertThat(forget.forgetLastTurn()).isTrue();

        ExtractionPlan del = MemoryExtractor.extractDeterministic("I don't have a home loan anymore", KEYS, FIN_FIELDS);
        assertThat(del.candidates()).anyMatch(c -> c.deleteSignal() && "home_loan_emi".equals(c.key()));
    }

    @Test
    void contextAssemblerOrdersCachePrefixAndIsolatesHistoryPerModel() {
        ModelInfo tinyModel = new ModelInfo(1L, "openai", "gpt-5-nano", "GPT-5 nano", true, true, false,
                900, 150, true, true, "MANUAL", null, null, null);
        MemoryItem m1 = new MemoryItem(1L, 1L, "EDUCATION", "education_level", "Education",
                "Nursing student", new MemoryValue(null, null, "NONE", "Nursing student"),
                "CLEAR", false, "CHAT", 1L, 1L, "Science tutor", "I'm a nursing student",
                0.9, "ACTIVE", null, OffsetDateTime.now(), OffsetDateTime.now(), List.of());

        List<AskMessageDto> allMsgs = List.of(
                new AskMessageDto(1L, 1L, "USER", null, null, null, null, "Explain cells", "MEDIUM", "TEXT",
                        "SUCCEEDED", null, null, null, null, List.of(), null, List.of(), null, List.of(),
                        null, null, null, null, null, null, true, null, OffsetDateTime.now()),
                new AskMessageDto(2L, 1L, "ASSISTANT", 1L, "Model A", "openai", "gpt-5-nano", "Model A answer", "MEDIUM", "TEXT",
                        "SUCCEEDED", null, null, null, null, List.of(), null, List.of(), null, List.of(),
                        10, 10, BigDecimal.ZERO, 100, 20, null, true, null, OffsetDateTime.now()),
                new AskMessageDto(3L, 1L, "ASSISTANT", 2L, "Model B", "anthropic", "claude-haiku-5-5", "Model B answer", "MEDIUM", "TEXT",
                        "SUCCEEDED", null, null, null, null, List.of(), null, List.of(), null, List.of(),
                        10, 10, BigDecimal.ZERO, 100, 20, null, true, null, OffsetDateTime.now())
        );

        List<ChatMessage> model1History = MemoryContextAssembler.buildModelPriorHistory(allMsgs, 1L, 99L);
        assertThat(model1History).extracting(ChatMessage::content)
                .containsExactly("Explain cells", "Model A answer")
                .doesNotContain("Model B answer");

        ComputedMetric nonFinanceIgnored = new ComputedMetric("C1", "Total", "1", BigDecimal.TEN, BigDecimal.ONE, List.of(), null);
        MemoryContextAssembler.Assembled asm = MemoryContextAssembler.assemble(
                "Teach clearly.", "Science", List.of(m1), true,
                List.of(nonFinanceIgnored), List.of(), model1History,
                "What is osmosis?", tinyModel, 150, "JSON", "Prefer shorter examples?");

        assertThat(asm.systemPrompt()).contains("## What you know about the user").contains("[M1]");
        assertThat(asm.systemPrompt()).doesNotContain("[C1]"); // Finance calcs excluded for Science assistant
        assertThat(asm.systemPrompt()).contains("follow_up_question");
        assertThat(asm.messages().get(asm.messages().size() - 1).content()).isEqualTo("What is osmosis?");
    }
}
