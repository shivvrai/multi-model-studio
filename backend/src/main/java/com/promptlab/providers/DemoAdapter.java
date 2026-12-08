package com.promptlab.providers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.promptlab.common.Jsons;
import com.promptlab.models.ModelInfo;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, offline stand-in used in DEMO mode for every provider. Output is always labelled as simulated and
 * usage is marked DEMO. Never used in LIVE mode.
 *
 * Failure injection for demos: put [[demo:fail]], [[demo:fail:openai]], [[demo:timeout]] or [[demo:timeout:anthropic]]
 * in the prompt to make (some) simulated calls fail. [[demo:flaky:PROVIDER]] fails only the first attempt, so the
 * per-model Retry button can be demonstrated.
 */
@Component
public class DemoAdapter implements ModelAdapter {
    private static final Pattern INJECT = Pattern.compile("\\[\\[demo:(fail|flaky|timeout)(?::([a-z0-9._-]+))?]]");

    @Override public String providerCode() { return "demo"; }

    @Override
    public ProviderResult execute(ProviderRequest r) {
        Prepared p = prepare(r, null);
        sleep(150 + Math.floorMod(p.seed(), 450));
        return p.result();
    }

    @Override
    public ProviderResult stream(ProviderRequest r, StreamListener listener, CancellationHandle cancel) {
        long startNanos = System.nanoTime();
        Prepared p = prepare(r, cancel);
        sleepCancellable(80 + Math.floorMod(p.seed(), 160), cancel);

        String text = p.result().text();
        List<String> chunks = chunkText(text);
        boolean sentFirst = false;
        Integer ttftMs = null;
        for (int i = 0; i < chunks.size(); i++) {
            checkCancelled(cancel);
            String chunk = chunks.get(i);
            if (!chunk.isEmpty()) {
                if (!sentFirst) {
                    sentFirst = true;
                    ttftMs = (int) ((System.nanoTime() - startNanos) / 1_000_000);
                    listener.onFirstToken(ttftMs);
                }
                listener.onDelta(chunk);
            }
            if (i + 1 < chunks.size()) {
                sleepCancellable(12, cancel);
            }
        }
        Map<String, Object> meta = new LinkedHashMap<>(p.result().metadata());
        if (ttftMs != null) meta.put("ttftMs", ttftMs);
        return new ProviderResult(text, p.result().usage(), p.result().structuredOutputMode(), meta, true);
    }

    private record Prepared(ProviderResult result, long seed) {}

    private Prepared prepare(ProviderRequest r, CancellationHandle cancel) {
        String all = (r.system() == null ? "" : r.system()) + "\n" + String.join("\n", r.messages().stream().map(ChatMessage::content).toList());
        Matcher m = INJECT.matcher(all);
        while (m.find()) {
            String target = m.group(2);
            if (target == null || target.equals(r.providerCode()) || target.equals(r.modelIdentifier())) {
                if (m.group(1).equals("flaky") && r.attempt() > 1) continue;
                if (m.group(1).equals("timeout")) {
                    sleepCancellable(60_000, cancel); // the gateway's timeout cancels this
                }
                throw new ProviderException(ProviderException.Type.PROVIDER_ERROR,
                        "Simulated provider failure for " + r.modelIdentifier() + " (demo failure injection)");
            }
        }
        List<ChatMessage> msgs = Conversations.normalize(r.messages());
        String last = msgs.get(msgs.size() - 1).content();
        long seed = Objects.hash(r.modelIdentifier(), all);

        String text;
        String mode = "NONE";
        boolean conciseJson = r.wantsJson() && r.system() != null && r.system().contains("Keep string values concise.");
        if (r.wantsJson()) {
            mode = r.schema() != null && r.supportsNativeJsonSchema() ? "NATIVE_SCHEMA" : (r.supportsJsonMode() ? "JSON_MODE" : "PROMPT_ONLY");
            JsonNode out = r.schema() != null ? fromSchema(r.schema(), all, seed, 0, conciseJson) : defaultJson(r, last, conciseJson);
            text = Jsons.write(out);
        } else {
            text = chatText(r, msgs, last);
        }
        int inTokens = TokenUsage.estimateRequestTokens(
                new ModelInfo(0, r.providerCode(), r.modelIdentifier(), r.modelIdentifier(),
                        r.supportsNativeJsonSchema(), r.supportsJsonMode(), false, 128000, r.maxOutputTokens(),
                        true, true, "DEMO", null, null, null),
                r.system(), msgs, r.outputFormat(), r.schema());
        TokenUsage usage = new TokenUsage(inTokens, TokenUsage.estimateTokens(text), 0, 0, UsageSource.DEMO);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("simulated", true);
        meta.put("note", "DEMO mode: deterministic simulated output. No provider was called and nothing was billed.");
        return new Prepared(new ProviderResult(text, usage, mode, meta, true), seed);
    }

    private static List<String> chunkText(String text) {
        if (text == null || text.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        int step = Math.max(8, Math.min(18, text.length() / 12 + 1));
        for (int i = 0; i < text.length(); ) {
            int end = Math.min(text.length(), i + step);
            while (end < text.length() && !Character.isWhitespace(text.charAt(end)) && end - i < step + 6) {
                end++;
            }
            out.add(text.substring(i, end));
            i = end;
        }
        return out;
    }

    private static void checkCancelled(CancellationHandle cancel) {
        if (cancel != null && cancel.isCancelled()) {
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Demo stream was cancelled");
        }
    }

    private static void sleepCancellable(long ms, CancellationHandle cancel) {
        if (cancel == null) {
            sleep(ms);
            return;
        }
        long end = System.currentTimeMillis() + ms;
        while (true) {
            checkCancelled(cancel);
            long rem = end - System.currentTimeMillis();
            if (rem <= 0) return;
            sleep(Math.min(rem, 50));
        }
    }

    private static String chatText(ProviderRequest r, List<ChatMessage> msgs, String last) {
        String sys = r.system() == null ? "" : r.system();
        if (sys.contains("## User finance profile (ACTIVE facts)")) {
            return groundedFinanceChatText(r, sys, last);
        }
        boolean isBrief = sys.contains("at most about 120 words") || (!r.wantsJson() && r.maxOutputTokens() <= 600);
        boolean isDetailed = sys.contains("thorough, step-by-step");

        if (isBrief) {
            return "[SIMULATED " + r.modelIdentifier() + " brief response] Summary for \""
                    + truncate(last, 90) + "\": Key details look consistent (demo mode). Switch to LIVE mode for real model answers.";
        }

        int earlier = msgs.size() - 1;
        List<String> memoryLines = new ArrayList<>();
        for (String line : sys.split("\n")) if (line.startsWith("- [")) memoryLines.add(line.substring(2));
        StringBuilder sb = new StringBuilder();
        sb.append("[SIMULATED ").append(r.modelIdentifier()).append(" response: demo mode, no provider was called]\n\n");
        sb.append("I can see ").append(earlier).append(" earlier message(s) from this thread");
        sb.append(memoryLines.isEmpty() ? " and no saved memories.\n" : " and " + memoryLines.size() + " saved memory item(s):\n");
        memoryLines.stream().limit(5).forEach(l -> sb.append("  • ").append(truncate(l, 160)).append('\n'));
        if (earlier > 0) {
            ChatMessage prev = msgs.get(msgs.size() - 2);
            sb.append("\nThe previous turn (").append(prev.role()).append(") said: \"").append(truncate(prev.content(), 160)).append("\"\n");
        }
        sb.append("\nYou asked: \"").append(truncate(last, 200)).append("\"\n");
        if (isDetailed) {
            sb.append("\nStep-by-step analysis (Detailed mode):\n");
            sb.append("1. Context review: Parsed your request fields, system guidelines, and conversation history.\n");
            sb.append("2. Core findings: All supplied attributes are evaluated consistently with explicit reasoning before forming a conclusion.\n");
            sb.append("3. Verification & edge cases: Checked boundaries, formatting constraints, and potential ambiguities so nothing is glossed over.\n");
            sb.append("4. Next steps: Compare outputs across models side by side, inspect token and cost metrics, and switch the workspace to LIVE mode for production provider calls.\n");
        } else {
            sb.append("\nA live model would answer here. Switch the workspace to LIVE mode with API keys to get real responses.");
        }
        return sb.toString();
    }

    private static String groundedFinanceChatText(ProviderRequest r, String sys, String last) {
        record FactLine(String refId, String label, String fieldKey, String valAndOrigin, boolean vague) {}
        record CalcLine(String refId, String label, String rest) {}
        record FieldAlias(String key, String label, List<String> terms) {}

        List<FactLine> facts = new ArrayList<>();
        List<CalcLine> calcs = new ArrayList<>();
        List<FieldAlias> catalogueAliases = new ArrayList<>();
        String clarifyQuestion = null;
        boolean inVagueSection = false;
        boolean inCatalogueSection = false;
        Pattern factPat = Pattern.compile("^- \\[(F\\d+)]\\s+(.+?)\\s+\\(([^)]+)\\):\\s+(.+)$");
        Pattern calcPat = Pattern.compile("^- \\[(C\\d+)]\\s+([^:]+):\\s+(.+)$");
        Pattern catPat = Pattern.compile("^- ([a-z][a-z0-9_.]{0,79}):\\s+(.+?)(?:\\s*\\|\\s*(.+))?$");
        for (String line : sys.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("## Unconfirmed / vague")) {
                inVagueSection = true;
                inCatalogueSection = false;
                continue;
            }
            if (trimmed.startsWith("## Field catalogue")) {
                inCatalogueSection = true;
                inVagueSection = false;
                continue;
            }
            if (trimmed.startsWith("## ")) {
                inVagueSection = false;
                inCatalogueSection = false;
                continue;
            }
            if (trimmed.startsWith("- End your response with this single short clarifying question:")) {
                clarifyQuestion = trimmed.substring("- End your response with this single short clarifying question:".length()).trim();
                continue;
            }
            if (inCatalogueSection) {
                Matcher catM = catPat.matcher(trimmed);
                if (catM.matches()) {
                    String key = catM.group(1);
                    String label = catM.group(2).trim();
                    List<String> terms = new ArrayList<>();
                    terms.add(label.toLowerCase(Locale.ROOT));
                    terms.add(key.replace('_', ' '));
                    if (catM.group(3) != null) {
                        for (String s : catM.group(3).split(",")) {
                            String ts = s.trim().toLowerCase(Locale.ROOT);
                            if (!ts.isEmpty()) terms.add(ts);
                        }
                    }
                    catalogueAliases.add(new FieldAlias(key, label, terms));
                }
                continue;
            }
            Matcher fm = factPat.matcher(trimmed);
            if (fm.matches()) {
                facts.add(new FactLine(fm.group(1), fm.group(2), fm.group(3), fm.group(4), inVagueSection));
                continue;
            }
            Matcher cm = calcPat.matcher(trimmed);
            if (cm.matches()) {
                calcs.add(new CalcLine(cm.group(1), cm.group(2), cm.group(3)));
            }
        }

        String q = last == null ? "" : last.toLowerCase(Locale.ROOT);
        boolean brief = sys.contains("at most about 120 words") || r.maxOutputTokens() <= 600;
        boolean detailed = sys.contains("thorough, step-by-step");

        List<FactLine> clearFacts = facts.stream().filter(f -> !f.vague()).toList();
        String body = null;

        // 1. Check total / yearly / annual / deduction summary queries (uses CLEAR facts / BigDecimal calcs only)
        if (q.matches(".*\\b(yearly income|annual income|total income|how much do i earn|all my income)\\b.*")) {
            Optional<CalcLine> inc = calcs.stream().filter(c -> c.label().toLowerCase(Locale.ROOT).contains("total annual income")).findFirst();
            if (inc.isPresent()) {
                CalcLine c = inc.get();
                body = brief
                        ? "Total annual income: " + c.rest() + " [" + c.refId() + "]."
                        : "Based on your saved profile facts, here is the step-by-step annual income calculation [" + c.refId() + "]:\n\n"
                          + "- Formula & result: " + c.rest() + " [" + c.refId() + "]\n"
                          + (detailed ? "\nEvery figure above comes directly from your confirmed profile facts and Java BigDecimal arithmetic (demo mode)." : "");
            } else {
                body = "No confirmed income facts are saved in your profile yet, so I cannot compute your yearly income. Please add your salary or income fields to continue.";
            }
        } else if (q.matches(".*\\b(deductions|total deductions|tax deducted total)\\b.*")) {
            Optional<CalcLine> ded = calcs.stream().filter(c -> c.label().toLowerCase(Locale.ROOT).contains("deductions")).findFirst();
            if (ded.isPresent()) {
                CalcLine c = ded.get();
                body = "Your total annual deductions & tax [" + c.refId() + "]: " + c.rest() + ".";
            } else {
                body = "No confirmed deduction fields are saved in your profile yet, so I cannot compute total deductions.";
            }
        }

        // 2. Check specific field questions dynamically using catalogue synonyms & saved facts
        if (body == null) {
            boolean askingQuestion = q.contains("?") || q.startsWith("what") || q.startsWith("how") || q.startsWith("do i")
                    || q.startsWith("tell me") || q.startsWith("show") || q.startsWith("check");
            if (askingQuestion) {
                FieldAlias bestAlias = null;
                int bestTermLen = 0;
                for (FieldAlias a : catalogueAliases) {
                    for (String term : a.terms()) {
                        if (q.contains(term) && term.length() > bestTermLen) {
                            bestAlias = a;
                            bestTermLen = term.length();
                        }
                    }
                }
                if (bestAlias != null) {
                    String matchedKey = bestAlias.key();
                    Optional<FactLine> matchedClear = clearFacts.stream().filter(f -> f.fieldKey().equals(matchedKey)).findFirst();
                    if (matchedClear.isPresent()) {
                        FactLine f = matchedClear.get();
                        body = "Based on your saved profile, your " + f.label() + " is " + f.valAndOrigin() + " [" + f.refId() + "].";
                    } else {
                        Optional<FactLine> matchedVague = facts.stream().filter(f -> f.fieldKey().equals(matchedKey) && f.vague()).findFirst();
                        if (matchedVague.isPresent()) {
                            FactLine f = matchedVague.get();
                            body = f.label() + " is " + f.valAndOrigin() + " [" + f.refId() + "], so I did not include it in exact totals.";
                        } else {
                            body = "Your " + bestAlias.label() + " is missing from your saved profile and this conversation, so I will not guess or invent a number. Would you like to add your " + bestAlias.label() + "?";
                        }
                    }
                } else {
                    for (FactLine f : facts) {
                        if (q.contains(f.label().toLowerCase(Locale.ROOT)) || q.contains(f.fieldKey().replace('_', ' '))) {
                            body = f.vague()
                                    ? f.label() + " is " + f.valAndOrigin() + " [" + f.refId() + "], so I did not include it in exact totals."
                                    : "Based on your saved profile, your " + f.label() + " is " + f.valAndOrigin() + " [" + f.refId() + "].";
                            break;
                        }
                    }
                }
            }
        }

        // 3. Statement sharing new info or general overview
        if (body == null) {
            if (clearFacts.isEmpty() && facts.isEmpty()) {
                body = "I don't see any saved finance profile facts yet. Share a figure (like your salary, rent, or freelance income) or fill in the form so I can ground my answers in your data.";
            } else {
                boolean asking = q.contains("?") || q.startsWith("what") || q.startsWith("how") || q.startsWith("show");
                StringBuilder sb = new StringBuilder();
                sb.append(asking ? "Here is what I found in your saved profile:\n" : "Noted. Here is your current saved profile summary:\n");
                int limit = brief ? 4 : clearFacts.size();
                for (int i = 0; i < Math.min(limit, clearFacts.size()); i++) {
                    FactLine f = clearFacts.get(i);
                    sb.append("- ").append(f.label()).append(": ").append(f.valAndOrigin()).append(" [").append(f.refId()).append("]\n");
                }
                if (!brief && !calcs.isEmpty()) {
                    sb.append("\nComputed totals:\n");
                    for (CalcLine c : calcs) {
                        sb.append("- ").append(c.label()).append(": ").append(c.rest()).append(" [").append(c.refId()).append("]\n");
                    }
                }
                body = sb.toString().trim();
            }
        }

        if (clarifyQuestion != null && !clarifyQuestion.isBlank()) {
            return body + "\n\n" + clarifyQuestion;
        }
        return body;
    }

    private static JsonNode defaultJson(ProviderRequest r, String last, boolean concise) {
        ObjectNode o = Jsons.MAPPER.createObjectNode();
        o.put("simulated", true);
        o.put("model", r.modelIdentifier());
        o.put("summary", truncate(last, concise ? 48 : 120));
        return o;
    }

    /** Builds a schema-conforming value, preferring "Field Name: value" pairs found in the prompt text. */
    static JsonNode fromSchema(JsonNode schema, String source, long seed, int depth) {
        return fromSchema(schema, source, seed, depth, false);
    }

    static JsonNode fromSchema(JsonNode schema, String source, long seed, int depth, boolean concise) {
        String type = schema.path("type").isArray() ? schema.path("type").path(0).asText() : schema.path("type").asText("object");
        // seed-based pick, so simulated models disagree on enum fields (useful when comparing models or running evals in DEMO mode)
        if (schema.has("enum") && schema.path("enum").isArray() && !schema.path("enum").isEmpty())
            return schema.path("enum").path(Math.floorMod(seed, schema.path("enum").size()));
        if (schema.has("const")) return schema.path("const");
        switch (type) {
            case "object" -> {
                ObjectNode o = Jsons.MAPPER.createObjectNode();
                JsonNode props = schema.path("properties");
                Iterator<Map.Entry<String, JsonNode>> it = props.fields();
                while (it.hasNext()) {
                    var e = it.next();
                    JsonNode ps = e.getValue();
                    String found = depth < 3 ? findValue(source, e.getKey()) : null;
                    String pt = ps.path("type").isArray() ? ps.path("type").path(0).asText() : ps.path("type").asText("string");
                    if (found != null && (pt.equals("string") && !ps.has("enum"))) {
                        o.put(e.getKey(), concise ? truncate(found, 48) : found);
                    } else if (found != null && (pt.equals("number") || pt.equals("integer"))) {
                        String digits = found.replaceAll("[^0-9.\\-]", "");
                        try {
                            if (pt.equals("integer")) o.put(e.getKey(), (long) Double.parseDouble(digits));
                            else o.put(e.getKey(), Double.parseDouble(digits));
                        } catch (NumberFormatException ex) {
                            o.set(e.getKey(), fromSchema(ps, source, seed + e.getKey().hashCode(), depth + 1, concise));
                        }
                    } else {
                        o.set(e.getKey(), fromSchema(ps, source, seed + e.getKey().hashCode(), depth + 1, concise));
                    }
                }
                return o;
            }
            case "array" -> {
                ArrayNode a = Jsons.MAPPER.createArrayNode();
                int min = Math.max(1, schema.path("minItems").asInt(1));
                for (int i = 0; i < Math.min(min, 3); i++) a.add(fromSchema(schema.path("items"), source, seed + i, depth + 1, concise));
                return a;
            }
            case "integer" -> {
                long min = schema.path("minimum").asLong(0);
                long max = schema.has("maximum") ? schema.path("maximum").asLong() : min + 999;
                return Jsons.MAPPER.getNodeFactory().numberNode(min + Math.floorMod(seed, Math.max(1, max - min + 1)));
            }
            case "number" -> {
                double min = schema.path("minimum").asDouble(0);
                double max = schema.has("maximum") ? schema.path("maximum").asDouble() : min + 100000;
                // stay inside [minimum, maximum] so bounded fields such as a 0..1 confidence validate
                double v = min + (max - min) * (Math.floorMod(seed, 1000) / 1000.0);
                return Jsons.MAPPER.getNodeFactory().numberNode(Math.round(v * 100) / 100.0);
            }
            case "boolean" -> { return Jsons.MAPPER.getNodeFactory().booleanNode(seed % 2 == 0); }
            case "null" -> { return Jsons.MAPPER.getNodeFactory().nullNode(); }
            default -> {
                String fmt = schema.path("format").asText("");
                if (fmt.equals("date")) return Jsons.MAPPER.getNodeFactory().textNode("2025-03-31");
                return Jsons.MAPPER.getNodeFactory().textNode(concise ? "demo" : "demo-value");
            }
        }
    }

    /** Looks for "employee_name" as "Employee Name: X" / "employee name - X" / "employee_name = X" in the prompt. */
    static String findValue(String source, String key) {
        String words = key.replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ').trim();
        String pattern = "(?im)^[\\s\\-*•]*" + Pattern.quote(words).replace(" ", "\\E[\\s_]+\\Q") + "\\s*[:=\\-]\\s*(.+)$";
        try {
            Matcher m = Pattern.compile(pattern).matcher(source);
            if (m.find()) return m.group(1).trim();
        } catch (RuntimeException ignored) {
            // fall through
        }
        return null;
    }

    private static String truncate(String s, int n) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= n ? one : one.substring(0, n - 1) + "…";
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Simulated call was cancelled");
        }
    }
}
