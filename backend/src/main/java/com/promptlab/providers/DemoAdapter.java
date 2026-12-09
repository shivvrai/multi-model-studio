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
            JsonNode out = isAskJsonRequest(r)
                    ? buildAskJson(r, msgs, last, seed)
                    : (r.schema() != null ? fromSchema(r.schema(), all, seed, 0, conciseJson) : defaultJson(r, last, conciseJson));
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
        if (sys.contains("## Assistant & memory rules") || sys.contains("## User finance profile (ACTIVE facts)")) {
            return groundedAskChatText(r, msgs, sys, last);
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

    private static boolean isAskJsonRequest(ProviderRequest r) {
        if (r.schema() == null) return false;
        String sys = r.system() == null ? "" : r.system();
        boolean askCtx = sys.contains("## Assistant & memory rules") || sys.contains("## User finance profile (ACTIVE facts)");
        JsonNode props = r.schema().path("properties");
        return askCtx && props.has("answer") && props.has("used_memories");
    }

    private static JsonNode buildAskJson(ProviderRequest r, List<ChatMessage> msgs, String last, long seed) {
        String sys = r.system() == null ? "" : r.system();
        String fullAnswer = groundedAskChatText(r, msgs, sys, last);
        String clarifyQ = extractClarifyQuestion(sys);
        String answerBody = fullAnswer;
        if (clarifyQ != null && !clarifyQ.isBlank() && fullAnswer.endsWith(clarifyQ)) {
            answerBody = fullAnswer.substring(0, fullAnswer.length() - clarifyQ.length()).trim();
        }
        ObjectNode out = Jsons.MAPPER.createObjectNode();
        out.put("answer", answerBody);
        ArrayNode pts = out.putArray("key_points");
        for (String line : answerBody.split("\n")) {
            String t = line.replaceFirst("^[-•*]\\s*", "").trim();
            if (!t.isEmpty() && pts.size() < 4) pts.add(truncate(t, 160));
        }
        if (pts.isEmpty()) pts.add(truncate(answerBody, 160));
        double conf = java.math.BigDecimal.valueOf(0.90 + (Math.floorMod(seed, 9) / 100.0))
                .setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
        out.put("confidence", conf);
        ArrayNode used = out.putArray("used_memories");
        Matcher tagM = Pattern.compile("\\[(M|F|C)(\\d+)]").matcher(fullAnswer);
        Set<String> seen = new LinkedHashSet<>();
        while (tagM.find()) seen.add(tagM.group(1) + tagM.group(2));
        seen.forEach(used::add);
        if (r.schema().path("properties").has("follow_up_question") && clarifyQ != null && !clarifyQ.isBlank()) {
            out.put("follow_up_question", clarifyQ);
        }
        // Populate any extra schema properties cleanly if a custom prompt schema also exists
        Iterator<Map.Entry<String, JsonNode>> fields = r.schema().path("properties").fields();
        while (fields.hasNext()) {
            var e = fields.next();
            if (!out.has(e.getKey())) {
                out.set(e.getKey(), fromSchema(e.getValue(), sys + "\n" + last, seed + e.getKey().hashCode(), 1, false));
            }
        }
        return out;
    }

    private static String extractClarifyQuestion(String sys) {
        for (String line : sys.split("\n")) {
            String t = line.trim();
            if (t.startsWith("- End your response with this single short clarifying question:")) {
                return t.substring("- End your response with this single short clarifying question:".length()).trim();
            }
            if (t.startsWith("- Include this clarifying question in the `follow_up_question` JSON field:")) {
                return t.substring("- Include this clarifying question in the `follow_up_question` JSON field:".length()).trim();
            }
        }
        return null;
    }

    private static String groundedAskChatText(ProviderRequest r, List<ChatMessage> msgs, String sys, String last) {
        record MemLine(String refId, String type, String key, String label, String valAndOrigin, boolean vague) {}
        record CalcLine(String refId, String label, String rest) {}
        record FieldAlias(String key, String label, List<String> terms) {}

        List<MemLine> memories = new ArrayList<>();
        List<CalcLine> calcs = new ArrayList<>();
        List<FieldAlias> catalogueAliases = new ArrayList<>();
        String clarifyQuestion = extractClarifyQuestion(sys);
        boolean inVagueSection = false;
        boolean inCatalogueSection = false;
        Pattern memPat = Pattern.compile("^- \\[(M\\d+)]\\s+\\(([^/]+)/([^)]+)\\)\\s+(.+?):\\s+(.+)$");
        Pattern legacyFactPat = Pattern.compile("^- \\[(F\\d+)]\\s+(.+?)\\s+\\(([^)]+)\\):\\s+(.+)$");
        Pattern calcPat = Pattern.compile("^- \\[(C\\d+)]\\s+([^:]+):\\s+(.+)$");
        Pattern catPat = Pattern.compile("^- ([a-z][a-z0-9_.]{0,79}):\\s+(.+?)(?:\\s*\\|\\s*(.+))?$");

        for (String line : sys.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("## Unconfirmed")) {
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
            Matcher mm = memPat.matcher(trimmed);
            if (mm.matches()) {
                memories.add(new MemLine(mm.group(1), mm.group(2), mm.group(3), mm.group(4).trim(), mm.group(5).trim(), inVagueSection));
                continue;
            }
            Matcher fm = legacyFactPat.matcher(trimmed);
            if (fm.matches()) {
                memories.add(new MemLine(fm.group(1), "FINANCE", fm.group(3), fm.group(2).trim(), fm.group(4).trim(), inVagueSection));
                continue;
            }
            Matcher cm = calcPat.matcher(trimmed);
            if (cm.matches()) {
                calcs.add(new CalcLine(cm.group(1), cm.group(2), cm.group(3)));
            }
        }

        String q = last == null ? "" : last.toLowerCase(Locale.ROOT);
        boolean brief = sys.contains("at most about 120 words") || r.maxOutputTokens() <= 600
                || memories.stream().anyMatch(m -> !m.vague() && "preferred_answer_style".equals(m.key())
                        && m.valAndOrigin().toLowerCase(Locale.ROOT).matches(".*\\b(short|brief|concise)\\b.*"));
        boolean detailed = sys.contains("thorough, step-by-step");
        List<MemLine> clear = memories.stream().filter(m -> !m.vague()).toList();
        boolean isFinance = !catalogueAliases.isEmpty() || !calcs.isEmpty()
                || sys.toLowerCase(Locale.ROOT).contains("finance")
                || q.matches(".*\\b(salary|net pay|gross|bonus|tds|pf|hra|rent|emi|income|deductions)\\b.*");

        String body = null;
        if (isFinance) {
            if (q.matches(".*\\b(yearly income|annual income|total income|how much do i earn|all my income)\\b.*")) {
                Optional<CalcLine> inc = calcs.stream().filter(c -> c.label().toLowerCase(Locale.ROOT).contains("total annual income")).findFirst();
                if (inc.isPresent()) {
                    CalcLine c = inc.get();
                    body = brief
                            ? "Total annual income: " + c.rest() + " [" + c.refId() + "]."
                            : "Based on your confirmed memories, here is the step-by-step annual income calculation [" + c.refId() + "]:\n\n"
                              + "- Formula & result: " + c.rest() + " [" + c.refId() + "]\n"
                              + (detailed ? "\nEvery figure above comes directly from your confirmed memories and Java BigDecimal arithmetic (demo mode)." : "");
                } else {
                    body = "No confirmed income details are saved in your memory yet, so I cannot compute your yearly income.";
                }
            } else if (q.matches(".*\\b(deductions|total deductions|tax deducted total)\\b.*")) {
                Optional<CalcLine> ded = calcs.stream().filter(c -> c.label().toLowerCase(Locale.ROOT).contains("deductions")).findFirst();
                body = ded.map(c -> "Your total annual deductions & tax [" + c.refId() + "]: " + c.rest() + ".")
                        .orElse("No confirmed deduction fields are saved in your memory yet, so I cannot compute total deductions.");
            }
            if (body == null) {
                boolean asking = q.contains("?") || q.startsWith("what") || q.startsWith("how") || q.startsWith("do i")
                        || q.startsWith("tell me") || q.startsWith("show") || q.startsWith("check");
                if (asking && !catalogueAliases.isEmpty()) {
                    FieldAlias bestAlias = null;
                    int bestLen = 0;
                    for (FieldAlias a : catalogueAliases) {
                        for (String term : a.terms()) {
                            if (q.contains(term) && term.length() > bestLen) {
                                bestAlias = a;
                                bestLen = term.length();
                            }
                        }
                    }
                    if (bestAlias != null) {
                        String mk = bestAlias.key();
                        Optional<MemLine> mc = clear.stream().filter(m -> m.key().equals(mk)).findFirst();
                        if (mc.isPresent()) {
                            MemLine ml = mc.get();
                            body = "Based on your saved profile, your " + ml.label() + " is " + ml.valAndOrigin() + " [" + ml.refId() + "].";
                        } else {
                            Optional<MemLine> mv = memories.stream().filter(m -> m.key().equals(mk) && m.vague()).findFirst();
                            if (mv.isPresent()) {
                                MemLine ml = mv.get();
                                body = ml.label() + " is " + ml.valAndOrigin() + " [" + ml.refId() + "], so it is not confirmed for exact totals.";
                            } else {
                                body = "Your " + bestAlias.label() + " is missing from your saved memory and this conversation, so I will not invent a number. Would you like to add your " + bestAlias.label() + "?";
                            }
                        }
                    }
                }
            }
        }

        // General assistants (Science tutor, Life coach, General assistant, etc.) & missing detail checks
        if (body == null) {
            if (q.matches(".*\\b(my salary|my income|how much do i earn|my net pay|my bonus|my rent)\\b.*")
                    && clear.stream().noneMatch(m -> "FINANCE".equalsIgnoreCase(m.type()))) {
                body = "I don't see your financial details in the memories shared with this assistant (this assistant doesn't have access to private finance memories), so I cannot answer or guess that.";
            } else if (q.matches(".*\\b(what(?:'s| is) my name|who am i|tell me my name)\\b.*")) {
                Optional<MemLine> nm = clear.stream().filter(m -> "name".equals(m.key())).findFirst();
                if (nm.isPresent()) {
                    String val = stripOrigin(nm.get().valAndOrigin()).replaceFirst("(?i)^name\\s+is\\s+", "");
                    body = "Your name is **" + val + "**.";
                } else {
                    String fromHist = findInHistory(msgs, "(?i)\\b(?:my\\s+name\\s+is|call\\s+me)\\s+(?:(?:by\\s+th?e\\s+way|btw)\\s+)*([a-zA-Z][a-zA-Z'\\-]{1,30})");
                    body = fromHist != null
                            ? "You mentioned your name is **" + capitalizeFirst(fromHist) + "**."
                            : "I don't know your name yet — what would you like me to call you?";
                }
            } else if (q.matches(".*\\b(?:what(?:'s| is)\\s+my|tell\\s+m[ey]{1,2}(?:\\s+my)?)\\s+(?:in[a-z]{1,8}t(?:\\s+topic)?|topic|hobb(?:y|ies)|favorite\\s+subject)\\b.*")
                    || q.matches(".*\\bwhat\\s+do\\s+i\\s+like\\b.*")) {
                Optional<MemLine> intMem = clear.stream()
                        .filter(m -> "hobbies".equals(m.key()) || m.key().startsWith("custom.interest"))
                        .findFirst()
                        .or(() -> clear.stream().filter(m -> "education_level".equals(m.key())).findFirst());
                if (intMem.isPresent()) {
                    String val = stripOrigin(intMem.get().valAndOrigin()).replaceFirst("(?i)^interested\\s+in\\s+", "");
                    body = "Your interest topic is **" + val + "**.";
                } else {
                    String fromHist = findInHistory(msgs, "(?i)\\b(?:in[a-z]{1,8}t\\s*(?:topic|subject)?\\s*(?:is|are)|interested\\s+in)\\s+([A-Za-z0-9 ,'-]{2,35}?)(?=\\s+(?:can|could|and\\s+how)|[.,;!?]|$)");
                    body = fromHist != null
                            ? "You mentioned your interest topic is **" + fromHist.trim() + "**."
                            : "I don't have your interest topic saved yet — tell me what you're curious about!";
                }
            } else if (q.matches(".*\\b(what do you know about me|what do you remember|my memories|my profile)\\b.*")) {
                if (clear.isEmpty()) {
                    body = "I haven't stored anything about you yet. Feel free to share whatever you'd like me to keep in mind.";
                } else {
                    StringBuilder sb = new StringBuilder("Here is what I currently remember about you:\n");
                    clear.forEach(m -> sb.append("- **").append(m.label()).append(":** ").append(stripOrigin(m.valAndOrigin())).append("\n"));
                    body = sb.toString().trim();
                }
            } else if (q.contains("quantum")) {
                Optional<MemLine> nameMem = clear.stream().filter(m -> "name".equals(m.key())).findFirst();
                String greeting = nameMem.map(m -> "Sure " + stripOrigin(m.valAndOrigin()).replaceFirst("(?i)^name\\s+is\\s+", "") + "! ").orElse("");
                body = greeting + "**Quantum physics** explains how energy and matter behave at atomic and subatomic scales, where classical intuition breaks down:\n"
                        + "- **Energy comes in quanta:** Instead of flowing smoothly in any amount, energy at tiny scales is exchanged in discrete packets called quanta (for example, photons carry light with $E = h\\nu$).\n"
                        + "- **Wave–particle duality:** Electrons and photons act like spread-out waves when traveling and like localized particles when detected.\n"
                        + "- **Superposition & measurement:** Before you measure a quantum system, its wave function describes probabilities across multiple states at once; observing it collapses those possibilities into one outcome.";
            } else if (q.contains("osmosis")) {
                Optional<MemLine> edu = clear.stream().filter(m -> "EDUCATION".equalsIgnoreCase(m.type()) || "occupation".equals(m.key())).findFirst();
                Optional<MemLine> style = clear.stream().filter(m -> "preferred_answer_style".equals(m.key())).findFirst();
                StringBuilder sb = new StringBuilder();
                if (brief || style.isPresent()) {
                    sb.append("Osmosis is water moving across a semi-permeable membrane from low solute concentration to high solute concentration to balance fluid levels.");
                    edu.ifPresent(m -> sb.append(" For your ").append(stripOrigin(m.valAndOrigin())).append(" background: this is why isotonic vs. hypotonic IV fluids matter for red blood cells."));
                } else {
                    sb.append("Osmosis is the passive movement of water molecules across a selectively permeable membrane toward higher solute concentration.\n");
                    edu.ifPresent(m -> sb.append("- **How it connects to your ").append(stripOrigin(m.valAndOrigin())).append(":** Essential when choosing IV fluids so blood cells neither swell nor shrink.\n"));
                    sb.append("- **Key takeaway:** Water follows higher solute concentration until osmotic balance is reached.");
                }
                body = sb.toString().trim();
            } else if (q.contains("study tip") || q.contains("study advice") || q.contains("how to study")) {
                Optional<MemLine> edu = clear.stream().filter(m -> "EDUCATION".equalsIgnoreCase(m.type()) || "occupation".equals(m.key())).findFirst();
                StringBuilder sb = new StringBuilder();
                sb.append("Here are 2 practical study tips:\n");
                sb.append("1. **Active recall in short blocks:** Close your notes for 10 minutes and explain one core mechanism out loud before checking answers.");
                edu.ifPresent(m -> sb.append(" (Especially effective for ").append(stripOrigin(m.valAndOrigin())).append(".)"));
                sb.append("\n2. **Spaced mini-cases:** Pair each concept with one real-world example and review what you missed after 48 hours.");
                body = sb.toString().trim();
            } else if (!q.contains("?") && q.matches(".*\\b(?:my\\s+name\\s+is|call\\s+me)\\b.*")) {
                String nm = findInHistory(List.of(ChatMessage.user(last)), "(?i)\\b(?:my\\s+name\\s+is|call\\s+me)\\s+(?:(?:by\\s+th?e\\s+way|btw)\\s+)*([a-zA-Z][a-zA-Z'\\-]{1,30})");
                body = "Nice to meet you" + (nm != null ? ", **" + capitalizeFirst(nm) + "**" : "") + "! How can I help you today?";
            } else if (q.matches(".*\\b(?:thanks|thank you|thx|ok|okay|got it|cool|great|hi|hello|hey)\\b.*") && q.length() <= 30) {
                Optional<MemLine> nameMem = clear.stream().filter(m -> "name".equals(m.key())).findFirst();
                String nm = nameMem.map(m -> ", " + stripOrigin(m.valAndOrigin()).replaceFirst("(?i)^name\\s+is\\s+", "")).orElse("");
                body = q.matches(".*\\b(?:thanks|thank you|thx)\\b.*")
                        ? "You're welcome" + nm + "! Let me know whenever you'd like to continue."
                        : "Hi" + nm + "! How can I help you next?";
            } else {
                boolean asking = q.contains("?") || q.startsWith("what") || q.startsWith("how") || q.startsWith("explain") || q.startsWith("help") || q.startsWith("can you");
                body = asking
                        ? "I'm currently in offline DEMO mode, so I only simulate answers for sample topics unless you switch Workspace Settings to **LIVE** with your API key."
                        : "Got it, thanks for sharing! What would you like to explore or ask next?";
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

    private static String stripOrigin(String valAndOrigin) {
        if (valAndOrigin == null) return "";
        return valAndOrigin.replaceFirst("\\s+\\((?:chat|form|manual)\\b[^)]*\\)$", "").trim();
    }

    private static String findInHistory(List<ChatMessage> msgs, String regex) {
        if (msgs == null || msgs.isEmpty()) return null;
        Pattern p = Pattern.compile(regex);
        for (int i = msgs.size() - 1; i >= 0; i--) {
            ChatMessage msg = msgs.get(i);
            if (msg == null || !"user".equalsIgnoreCase(msg.role()) || msg.content() == null) continue;
            Matcher m = p.matcher(msg.content());
            if (m.find() && m.groupCount() >= 1) {
                String g = m.group(1);
                if (g != null && !g.isBlank()) return g.trim();
            }
        }
        return null;
    }

    private static String capitalizeFirst(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.trim();
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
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
