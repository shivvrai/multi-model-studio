package com.promptlab.memory;

import com.promptlab.finance.FinanceExtractor;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.finance.FinanceParser;
import com.promptlab.memory.MemoryModels.MemoryKey;
import com.promptlab.memory.MemoryModels.MemoryValue;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * General ChatGPT-style memory extractor for DEMO mode + shared pre-filter, subject/tense/clarity classification,
 * and forget/delete command parsing across all 9 memory types (PROFILE..FINANCE..OTHER).
 */
public final class MemoryExtractor {
    public enum Subject { SELF, OTHER, HYPOTHETICAL, UNCLEAR }
    public enum Tense { CURRENT, PAST }
    public enum Clarity { CLEAR, VAGUE }

    private static final Pattern FIRST_PERSON = Pattern.compile(
            "(?i)\\b(i|my|me|mine|myself|i'm|i've|i'll|mera|meri|mere|mujhe)\\b");
    private static final Pattern HAS_NUMBER = Pattern.compile("\\d");
    private static final Pattern CHANGE_CUE = Pattern.compile(
            "(?i)\\b(actually|now|changed|instead|updated|revised|increased(?:\\s+to)?|reduced(?:\\s+to)?|raised(?:\\s+to)?|hiked(?:\\s+to)?|new\\s+salary|from\\s+this\\s+month|cut\\s+to|moved\\s+to|relocated\\s+to|switched\\s+to|joined)\\b");
    private static final Pattern HEDGE_CUE = Pattern.compile(
            "(?i)\\b(around|approx|approximately|roughly|maybe|perhaps|probably|i\\s+think|about|or\\s+so|not\\s+sure)\\b|~");
    private static final Pattern RANGE_CUE = Pattern.compile(
            "(?i)\\b\\d[\\d,]*(?:\\.\\d+)?\\s*(?:k|l|lac|lakh|lakhs|cr|crore)?\\s*(?:-|–|to)\\s*\\d");
    private static final Pattern OTHER_SUBJECT = Pattern.compile(
            "(?i)\\b(my\\s+(?:friend|brother|sister|colleague|coworker|boss|neighbor|neighbour|cousin|uncle|aunt|wife|husband|partner|manager)|someone|some\\s+guy|somebody|a\\s+friend|he\\s+(?:earns?|makes?|gets?|has|lives?|works?|prefers?)|she\\s+(?:earns?|makes?|gets?|has|lives?|works?|prefers?)|they\\s+(?:earn|make|get|have|live|work|prefer))\\b");
    private static final Pattern HYPOTHETICAL_CUE = Pattern.compile(
            "(?i)\\b(if\\s+(?:someone|i|you|a\\s+person|we)|suppose|hypothetically|imagine|i\\s+wish|wish\\s+i|dream\\s+of|lol|haha|jk|joking)\\b");
    private static final Pattern PAST_CUE = Pattern.compile(
            "(?i)\\b(last\\s+year|previous\\s+year|previously|earlier\\s+year|years?\\s+ago|used\\s+to|in\\s+20[012]\\d)\\b|\\bwas\\s+(?:around\\s+|about\\s+)?(?:₹|rs\\.?|inr)?\\s*\\d");
    private static final Pattern EXPLICIT_REMEMBER = Pattern.compile(
            "(?i)\\b(remember\\s+this|please\\s+remember|save\\s+this(?:\\s+(?:in|to)\\s+memory)?|keep\\s+in\\s+mind)\\b");
    private static final Pattern FORGET_TURN = Pattern.compile(
            "(?i)\\b(forget\\s+that|forget\\s+what\\s+i\\s+(?:just\\s+)?said|don'?t\\s+remember\\s+(?:this|that)|do\\s+not\\s+remember\\s+(?:this|that)|never\\s+mind\\s+(?:that|saving))\\b");
    private static final Pattern DELETE_POSSESSION = Pattern.compile(
            "(?i)\\b(?:i\\s+(?:don'?t|do\\s+not)\\s+have|no\\s+longer\\s+(?:have|pay|live\\s+in|work\\s+at|paying)|not\\s+paying|paid\\s+off|closed\\s+my|sold\\s+my)\\s+(?:a\\s+|an\\s+|any\\s+|the\\s+|my\\s+)?([a-z0-9 _'-]{2,45}?)(?:\\s+anymore|\\s+now)?(?:[.,;!?]|$)");
    private static final Pattern EPHEMERAL_MOOD = Pattern.compile(
            "(?i)^(?:i(?:'m|\\s+am)?\\s+(?:feeling\\s+)?(?:tired|sleepy|hungry|bored|happy|sad|angry|upset|busy|free|late)(?:\\s+today|\\s+right\\s+now)?|today\\s+i(?:'m|\\s+am)\\s+(?:tired|busy|happy|sad))$");

    // Structured demographic / work / study / preference / goal / health patterns
    private static final Pattern NAME_PAT = Pattern.compile(
            "(?i)\\b(?:my\\s+name\\s+is|call\\s+me)\\s+(?:(?:by\\s+th?e\\s+way|btw|actually|really|just)\\s+)*([a-zA-Z][a-zA-Z'\\-]{1,30}(?:\\s+[a-zA-Z][a-zA-Z'\\-]{1,30})?)(?=\\s+(?:and|can|could|what|how|btw|please|i'm|i\\b)|[.,;!?]|$)");
    private static final Pattern CITY_PAT = Pattern.compile(
            "(?i)\\b(?:i\\s+(?:live|stay)\\s+in|i'?m\\s+from|i\\s+am\\s+from|based\\s+in|moved\\s+to|relocated\\s+to)\\s+([A-Z][A-Za-z .'-]{1,40}?)(?:\\s+(?:and|now|currently|since|with|for)\\b|[.,;!?]|$)");
    private static final Pattern CITY_IN_SENTENCE = Pattern.compile(
            "(?i)\\bin\\s+([A-Z][A-Za-z]{2,30})\\b");
    private static final Pattern LANG_PAT = Pattern.compile(
            "(?i)\\b(?:i\\s+speak|native\\s+language\\s+is|fluent\\s+in)\\s+([A-Za-z, ]{2,50}?)(?:[.,;!?]|$)");
    private static final Pattern AGE_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)\\s+(\\d{2})\\s+years?\\s+old|my\\s+age\\s+is\\s+(\\d{2}))\\b");
    private static final Pattern TIMEZONE_PAT = Pattern.compile(
            "(?i)\\b(?:timezone|time\\s+zone)\\s+is\\s+([A-Za-z0-9_+:/-]{2,30})");
    private static final Pattern PRONOUNS_PAT = Pattern.compile(
            "(?i)\\bmy\\s+pronouns\\s+are\\s+([a-z/]{3,20})");
    private static final Pattern PREF_STYLE_PAT = Pattern.compile(
            "(?i)\\b(?:i\\s+)?prefer\\s+((?:short|brief|concise|detailed|step[ -]by[ -]step|simple|bullet[- ]?point)[^.,;!?]{0,40})|\\b(?:keep|give\\s+me)\\s+(short|brief|concise|simple)\\s+(?:answers?|replies?|explanations?)\\b");
    private static final Pattern LEARNING_STYLE_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)\\s+a\\s+(visual\\s+learner|hands-on\\s+learner)|(?:explain|teach|learn)\\s+(?:best\\s+)?with\\s+(examples|analogies|diagrams))\\b");
    private static final Pattern DIET_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)|diet\\s+is)\\s+(vegetarian|vegan|eggetarian|pescatarian|keto|gluten[- ]free)\\b");
    private static final Pattern OCCUPATION_PAT = Pattern.compile(
            "(?i)\\b(?:i\\s+work\\s+as\\s+(?:a|an)?\\s*([A-Za-z0-9 /&-]{2,45}?)|my\\s+(?:job|role|profession|occupation)\\s+is\\s+(?:a|an)?\\s*([A-Za-z0-9 /&-]{2,45}?))(?:\\s+(?:at|in|for|and)\\b|[.,;!?]|$)");
    private static final Pattern IM_ROLE_PAT = Pattern.compile(
            "(?i)\\bi(?:'m|\\s+am)\\s+(?:a|an)\\s+([A-Za-z][A-Za-z0-9 /-]{2,40}?)(?:\\s+(?:in|at|from|who|and)\\b|[.,;!?]|$)");
    private static final Pattern PROJECT_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)\\s+(?:currently\\s+)?(?:working\\s+on|building)|my\\s+current\\s+project\\s+is)\\s+([A-Za-z0-9 .,'/_-]{3,60}?)(?:[.,;!?]|$)");
    private static final Pattern SKILLS_PAT = Pattern.compile(
            "(?i)\\b(?:my\\s+(?:skills|tech\\s+stack)\\s+(?:are|is)|i\\s+code\\s+in)\\s+([A-Za-z0-9, +.#/-]{2,60}?)(?:[.,;!?]|$)");
    private static final Pattern STUDY_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)\\s+studying|i\\s+study|majoring\\s+in|doing\\s+my)\\s+([A-Za-z0-9 .,&/-]{2,50}?)(?:\\s+(?:at|in|and)\\b|[.,;!?]|$)");
    private static final Pattern EXAM_PAT = Pattern.compile(
            "(?i)\\bpreparing\\s+for\\s+(?:the\\s+)?([A-Za-z0-9 ._-]{2,45}?)(?:\\s+exam|[.,;!?]|$)");
    private static final Pattern HOBBY_PAT = Pattern.compile(
            "(?i)\\b(?:my\\s+hobb(?:y|ies)\\s+(?:is|are|include)|in\\s+my\\s+free\\s+time\\s+i\\s+(?:enjoy|like)?|i\\s+enjoy)\\s+([A-Za-z0-9, '-]{2,55}?)(?=[.,;!?]|$)");
    private static final Pattern INTEREST_PAT = Pattern.compile(
            "(?i)\\b(?:(?:my\\s+)?(?:in[a-z]{1,8}t\\s*(?:topic|subject|area)?|favou?rite\\s+(?:topic|subject)|passion)\\s+(?:is|are)|i(?:'m|\\s+am)?\\s+interested\\s+in|i\\s+like\\s+learning\\s+about)\\s+([A-Za-z0-9, '-]{2,45}?)(?=\\s+(?:and\\s+can|can\\s+you|could\\s+you|please|tell\\s+me|about|how\\s+it)|[.,;!?]|$)");
    private static final Pattern GOAL_PAT = Pattern.compile(
            "(?i)\\b(?:my\\s+(?:long[- ]term\\s+|short[- ]term\\s+)?goal\\s+is\\s+(?:to\\s+)?|i\\s+want\\s+to\\s+learn\\s+|aiming\\s+to\\s+|planning\\s+to\\s+(?:save\\s+for|buy|get|learn|build|run)\\s+)([A-Za-z0-9 ,.'/-]{3,60}?)(?:[.,;!?]|$)");
    private static final Pattern HEALTH_PAT = Pattern.compile(
            "(?i)\\b(?:i(?:'m|\\s+am)\\s+allergic\\s+to\\s+([A-Za-z0-9 ,'-]{2,45})|i\\s+have\\s+(asthma|diabetes|migraine[s]?|hypertension|celiac|an\\s+allergy\\s+to\\s+[A-Za-z0-9 ,'-]{2,35})|on\\s+medication\\s+for\\s+([A-Za-z0-9 ,'-]{2,45}))(?:[.,;!?]|$)");
    private static final Pattern GENERIC_MY_IS = Pattern.compile(
            "(?i)\\bmy\\s+([a-z][a-z0-9 ]{1,25})\\s+is\\s+([A-Za-z0-9 ,.'₹$#/-]{2,45}?)(?=\\s+(?:and|can|could|please|tell|what|how)|[.,;!?]|$)");

    public record Candidate(
            String type,
            String key,
            String text,
            MemoryValue value,
            double confidence,
            String quote,
            Subject subject,
            Tense tense,
            Clarity clarity,
            boolean rough,
            boolean changeSignal,
            boolean sensitiveCategory,
            boolean deleteSignal,
            boolean explicitRemember) {}

    public record ExtractionPlan(
            boolean forgetLastTurn,
            List<String> forgetNamedTargets,
            List<Candidate> candidates) {}

    private MemoryExtractor() {}

    public static boolean shouldRunExtractor(String message, List<MemoryKey> memKeys, List<FinanceField> finFields) {
        if (message == null || message.isBlank()) return false;
        if (MemorySafetyFilter.containsSecret(message)) return true;
        if (FIRST_PERSON.matcher(message).find()
                || HAS_NUMBER.matcher(message).find()
                || CHANGE_CUE.matcher(message).find()
                || FORGET_TURN.matcher(message).find()
                || DELETE_POSSESSION.matcher(message).find()) {
            return true;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (memKeys != null) {
            for (MemoryKey k : memKeys) {
                for (String s : k.synonyms()) {
                    if (s != null && !s.isBlank() && lower.contains(s.toLowerCase(Locale.ROOT))) return true;
                }
            }
        }
        if (finFields != null) {
            for (FinanceField f : finFields) {
                if (lower.contains(f.label().toLowerCase(Locale.ROOT)) || lower.contains(f.key().replace('_', ' '))) {
                    return true;
                }
                for (String s : f.synonyms()) {
                    if (s != null && !s.isBlank() && lower.contains(s.toLowerCase(Locale.ROOT))) return true;
                }
            }
        }
        return false;
    }

    public static ExtractionPlan extractDeterministic(String message, List<MemoryKey> memKeys, List<FinanceField> finFields) {
        if (message == null || message.isBlank()) {
            return new ExtractionPlan(false, List.of(), List.of());
        }
        boolean explicitRemember = EXPLICIT_REMEMBER.matcher(message).find();
        boolean forgetTurn = FORGET_TURN.matcher(message).find();
        List<String> forgetTargets = new ArrayList<>();
        Map<String, Candidate> found = new LinkedHashMap<>();

        boolean messageHasFirstPerson = FIRST_PERSON.matcher(message).find();
        String[] clauses = message.split("[;\\n.]+|\\band\\b(?=(?:.*(?:\\d|prefer|live|work|study|speak|from|allergic|goal)))");
        for (String rawClause : clauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty()) continue;
            String masked = MemorySafetyFilter.maskSensitiveIds(clause);
            String lower = masked.toLowerCase(Locale.ROOT);
            if (EPHEMERAL_MOOD.matcher(lower).matches()) continue;

            Subject subject = detectSubject(masked);
            if (subject == Subject.UNCLEAR && messageHasFirstPerson && clauses.length > 1) {
                subject = Subject.SELF;
            }
            if (subject == Subject.OTHER || subject == Subject.HYPOTHETICAL) {
                // Record placeholder sentinel candidate so MemoryExtractionService increments skip stats cleanly
                found.putIfAbsent("__skip_" + subject.name() + "_" + found.size(), new Candidate(
                        "OTHER", "__skip__", "", new MemoryValue(null, null, "NONE", ""),
                        0.0, clipQuote(masked), subject, Tense.CURRENT, Clarity.VAGUE,
                        false, false, false, false, false));
                continue;
            }

            // Explicit possession / item deletion ("I don't have a home loan anymore")
            Matcher delM = DELETE_POSSESSION.matcher(masked);
            if (delM.find()) {
                String targetPhrase = delM.group(1).trim().toLowerCase(Locale.ROOT);
                String targetKey = matchKeyByText(targetPhrase, memKeys, finFields);
                if (targetKey != null) {
                    String type = inferTypeForKey(targetKey, memKeys, finFields);
                    found.put(targetKey, new Candidate(
                            type, targetKey, "Deleted " + targetPhrase,
                            new MemoryValue(null, null, "NONE", targetPhrase),
                            0.95, clipQuote(masked), Subject.SELF, Tense.CURRENT, Clarity.CLEAR,
                            false, true, false, true, false));
                } else {
                    forgetTargets.add(targetPhrase);
                }
                continue;
            }

            boolean isQuestion = lower.endsWith("?") || lower.startsWith("what ") || lower.startsWith("how ");
            Tense tense = !isQuestion && PAST_CUE.matcher(masked).find() ? Tense.PAST : Tense.CURRENT;
            boolean changeSignal = CHANGE_CUE.matcher(masked).find();
            boolean rough = HEDGE_CUE.matcher(masked).find() || RANGE_CUE.matcher(masked).find();
            Clarity baseClarity = (subject == Subject.UNCLEAR || rough) ? Clarity.VAGUE : Clarity.CLEAR;
            String quote = clipQuote(masked);

            // PROFILE
            Matcher nameM = NAME_PAT.matcher(masked);
            if (nameM.find()) {
                String nm = capitalizeWords(nameM.group(1).trim());
                addTextCandidate(found, "PROFILE", "name", nm, nm, 0.94, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher cityM = CITY_PAT.matcher(masked);
            if (cityM.find()) {
                String city = cleanTrailingFiller(cityM.group(1).trim());
                boolean moved = lower.contains("moved to") || lower.contains("relocated to");
                addTextCandidate(found, "PROFILE", "city", "Lives in " + city, city, 0.93, quote,
                        subject, tense, baseClarity, rough, changeSignal || moved, false, explicitRemember);
            }
            Matcher langM = LANG_PAT.matcher(masked);
            if (langM.find()) {
                String langs = cleanTrailingFiller(langM.group(1).trim());
                addTextCandidate(found, "PROFILE", "languages", "Speaks " + langs, langs, 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher ageM = AGE_PAT.matcher(masked);
            if (ageM.find()) {
                String age = ageM.group(1) != null ? ageM.group(1) : ageM.group(2);
                addTextCandidate(found, "PROFILE", "age_range", "Age: " + age + " years", age + " years", 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher tzM = TIMEZONE_PAT.matcher(masked);
            if (tzM.find()) {
                String tz = tzM.group(1).trim();
                addTextCandidate(found, "PROFILE", "timezone", "Time zone: " + tz, tz, 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher proM = PRONOUNS_PAT.matcher(masked);
            if (proM.find()) {
                String pr = proM.group(1).trim();
                addTextCandidate(found, "PROFILE", "pronouns", "Pronouns: " + pr, pr, 0.92, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }

            // PREFERENCE
            Matcher prefM = PREF_STYLE_PAT.matcher(masked);
            if (prefM.find()) {
                String pref = cleanTrailingFiller((prefM.group(1) != null ? prefM.group(1) : prefM.group(2) + " answers").trim());
                String nice = capitalize(pref);
                addTextCandidate(found, "PREFERENCE", "preferred_answer_style", "Prefers " + pref.toLowerCase(Locale.ROOT),
                        nice, 0.92, quote, subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher learnM = LEARNING_STYLE_PAT.matcher(masked);
            if (learnM.find()) {
                String ls = capitalize((learnM.group(1) != null ? learnM.group(1) : "learns best with " + learnM.group(2)).trim());
                addTextCandidate(found, "PREFERENCE", "learning_style", ls, ls, 0.88, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher dietM = DIET_PAT.matcher(masked);
            if (dietM.find()) {
                String d = capitalize(dietM.group(1).trim());
                addTextCandidate(found, "PREFERENCE", "diet", "Diet: " + d, d, 0.92, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }

            // EDUCATION & WORK
            Matcher studyM = STUDY_PAT.matcher(masked);
            if (studyM.find()) {
                String st = cleanTrailingFiller(studyM.group(1).trim());
                addTextCandidate(found, "EDUCATION", "education_level", "Studying " + st, capitalize(st), 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher examM = EXAM_PAT.matcher(masked);
            if (examM.find()) {
                String ex = cleanTrailingFiller(examM.group(1).trim());
                addTextCandidate(found, "EDUCATION", "exam_target", "Preparing for " + ex, ex, 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher occM = OCCUPATION_PAT.matcher(masked);
            if (occM.find()) {
                String role = cleanTrailingFiller((occM.group(1) != null ? occM.group(1) : occM.group(2)).trim());
                addTextCandidate(found, "WORK", "occupation", "Works as " + role, capitalize(role), 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            } else {
                Matcher imRole = IM_ROLE_PAT.matcher(masked);
                if (imRole.find()) {
                    String role = cleanTrailingFiller(imRole.group(1).trim());
                    String rl = role.toLowerCase(Locale.ROOT);
                    if (rl.contains("student") || rl.contains("undergrad") || rl.contains("postgrad") || rl.contains("phd")) {
                        addTextCandidate(found, "EDUCATION", "education_level", capitalize(role), capitalize(role), 0.90, quote,
                                subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
                        Matcher cityInIm = CITY_IN_SENTENCE.matcher(masked);
                        if (!found.containsKey("city") && cityInIm.find()) {
                            String ct = cityInIm.group(1).trim();
                            addTextCandidate(found, "PROFILE", "city", "Lives in " + ct, ct, 0.88, quote,
                                    subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
                        }
                    } else if (looksLikeProfession(rl)) {
                        addTextCandidate(found, "WORK", "occupation", "Occupation: " + capitalize(role), capitalize(role), 0.88, quote,
                                subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
                    }
                }
            }
            Matcher projM = PROJECT_PAT.matcher(masked);
            if (projM.find()) {
                String pr = cleanTrailingFiller(projM.group(1).trim());
                addTextCandidate(found, "WORK", "current_project", "Working on " + pr, pr, 0.88, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher skillM = SKILLS_PAT.matcher(masked);
            if (skillM.find()) {
                String sk = cleanTrailingFiller(skillM.group(1).trim());
                addTextCandidate(found, "WORK", "skills", "Skills: " + sk, sk, 0.88, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }

            // PERSONAL & GOAL
            Matcher intM = INTEREST_PAT.matcher(masked);
            if (intM.find()) {
                String topic = cleanTrailingFiller(intM.group(1).trim());
                if (!topic.isEmpty()) {
                    addTextCandidate(found, "PERSONAL", "hobbies", "Interested in " + topic, topic, 0.90, quote,
                            subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
                }
            }
            Matcher hobbyM = HOBBY_PAT.matcher(masked);
            if (hobbyM.find()) {
                String hb = cleanTrailingFiller(hobbyM.group(1).trim());
                addTextCandidate(found, "PERSONAL", "hobbies", "Hobbies: " + hb, hb, 0.86, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }
            Matcher goalM = GOAL_PAT.matcher(masked);
            if (goalM.find()) {
                String gl = cleanTrailingFiller(goalM.group(1).trim());
                String gKey = lower.contains("long term") || lower.contains("in 5 years") ? "goals_long_term" : "goals_short_term";
                addTextCandidate(found, "GOAL", gKey, "Goal: " + capitalize(gl), capitalize(gl), 0.88, quote,
                        subject, tense, baseClarity, rough, changeSignal, false, explicitRemember);
            }

            // HEALTH (sensitive -> requires explicit remember or Confirm chip!)
            Matcher healthM = HEALTH_PAT.matcher(masked);
            if (healthM.find()) {
                String hVal = healthM.group(1) != null ? "Allergic to " + healthM.group(1).trim()
                        : healthM.group(2) != null ? "Health: " + healthM.group(2).trim()
                        : "Medication for " + healthM.group(3).trim();
                addTextCandidate(found, "HEALTH", "health_notes", hVal, hVal, 0.90, quote,
                        subject, tense, baseClarity, rough, changeSignal, true, explicitRemember);
            }

            // FINANCE (delegate domain rules to FinanceExtractor, then elevate dependents -> PERSONAL if matched)
            if (finFields != null && !finFields.isEmpty()) {
                List<FinanceExtractor.Candidate> finCands = FinanceExtractor.extractDeterministic(masked, finFields);
                for (FinanceExtractor.Candidate fc : finCands) {
                    if ("employer".equals(fc.fieldKey())) {
                        String emp = fc.rawValue().trim();
                        addTextCandidate(found, "WORK", "employer", "Works at " + emp, emp, fc.confidence(), quote,
                                subject, tense, baseClarity, rough, fc.hasChangeWord(), false, explicitRemember);
                    } else if ("custom.dependents".equals(fc.fieldKey())) {
                        String dv = fc.rawValue().trim();
                        addTextCandidate(found, "PERSONAL", "family_members_count", "Family: " + dv, dv, fc.confidence(), quote,
                                subject, tense, baseClarity, rough, fc.hasChangeWord(), false, explicitRemember);
                    } else if ("custom.planned_purchase".equals(fc.fieldKey())) {
                        String pv = fc.rawValue().trim();
                        addTextCandidate(found, "GOAL", "goals_short_term", "Planning: " + pv, pv, fc.confidence(), quote,
                                subject, tense, baseClarity, rough, fc.hasChangeWord(), false, explicitRemember);
                    } else {
                        String finLabel = finFields.stream().filter(f -> f.key().equals(fc.fieldKey()))
                                .map(FinanceField::label).findFirst().orElse(humanizeKey(fc.fieldKey()));
                        MemoryValue mv = MemoryValue.fromFactValue(fc.value());
                        String formatted = FinanceParser.formatValue(fc.value());
                        String text = formatted.isBlank() ? fc.rawValue() : finLabel + ": " + formatted;
                        Clarity finClarity = fc.clarity() == FinanceExtractor.Clarity.VAGUE ? Clarity.VAGUE : baseClarity;
                        found.putIfAbsent(fc.fieldKey(), new Candidate(
                                "FINANCE", fc.fieldKey(), text, mv, fc.confidence(), fc.quote(),
                                subject, fc.tense() == FinanceExtractor.Tense.PAST ? Tense.PAST : tense,
                                finClarity, rough, fc.hasChangeWord() || changeSignal, false, false, explicitRemember));
                    }
                }
            }

            // Sensitive PERSONAL topics (religion / politics / sexuality / caste)
            if (MemorySafetyFilter.isSensitiveCategory("PERSONAL", null, masked) && !found.containsKey("health_notes")) {
                String skey = detectSensitivePersonalKey(lower);
                if (skey != null) {
                    addTextCandidate(found, "PERSONAL", skey, masked, masked, 0.86, quote,
                            subject, tense, baseClarity, rough, changeSignal, true, explicitRemember);
                }
            }

            // Fallback durable "my <noun> is <val>" (not already captured & not money/mood/question)
            if (found.isEmpty() && !lower.startsWith("what ") && !lower.startsWith("how ") && !lower.startsWith("is my ")) {
                Matcher genM = GENERIC_MY_IS.matcher(masked);
                if (genM.find()) {
                    String subjNoun = genM.group(1).trim().toLowerCase(Locale.ROOT);
                    String val = genM.group(2).trim();
                    if (!subjNoun.matches(".*\\b(mood|day|week|friend|brother|sister|boss|manager|name)\\b.*")) {
                        String customKey = "custom." + subjNoun.replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
                        if (customKey.length() > "custom.".length() && customKey.length() <= 80) {
                            addTextCandidate(found, "OTHER", customKey, capitalize(subjNoun) + ": " + val, val,
                                    0.82, quote, subject, tense, baseClarity, rough, changeSignal,
                                    MemorySafetyFilter.isSensitiveCategory("OTHER", customKey, masked), explicitRemember);
                        }
                    }
                }
            }
        }
        return new ExtractionPlan(forgetTurn, forgetTargets, List.copyOf(found.values()));
    }

    public static Subject detectSubject(String text) {
        if (text == null || text.isBlank()) return Subject.UNCLEAR;
        if (HYPOTHETICAL_CUE.matcher(text).find()) return Subject.HYPOTHETICAL;
        if (OTHER_SUBJECT.matcher(text).find()) return Subject.OTHER;
        if (FIRST_PERSON.matcher(text).find()) return Subject.SELF;
        return Subject.UNCLEAR;
    }

    private static void addTextCandidate(Map<String, Candidate> found, String type, String key, String text, String valText,
                                         double conf, String quote, Subject subject, Tense tense, Clarity clarity,
                                         boolean rough, boolean changeSignal, boolean sensitive, boolean explicitRemember) {
        String clippedText = text.length() <= 400 ? text : text.substring(0, 397) + "...";
        found.putIfAbsent(key, new Candidate(
                type, key, clippedText, new MemoryValue(null, null, "NONE", valText),
                clarity == Clarity.VAGUE ? Math.min(conf, 0.72) : conf, quote,
                subject, tense, clarity, rough, changeSignal, sensitive, false, explicitRemember));
    }

    private static String matchKeyByText(String targetPhrase, List<MemoryKey> memKeys, List<FinanceField> finFields) {
        if (finFields != null) {
            for (FinanceField f : finFields) {
                if (targetPhrase.contains(f.label().toLowerCase(Locale.ROOT)) || targetPhrase.contains(f.key().replace('_', ' '))) {
                    return f.key();
                }
                for (String s : f.synonyms()) {
                    if (s != null && !s.isBlank() && targetPhrase.contains(s.toLowerCase(Locale.ROOT))) return f.key();
                }
            }
        }
        if (memKeys != null) {
            for (MemoryKey mk : memKeys) {
                if (targetPhrase.contains(mk.label().toLowerCase(Locale.ROOT)) || targetPhrase.contains(mk.key().replace('_', ' '))) {
                    return mk.key();
                }
                for (String s : mk.synonyms()) {
                    if (s != null && !s.isBlank() && targetPhrase.contains(s.toLowerCase(Locale.ROOT))) return mk.key();
                }
            }
        }
        return null;
    }

    private static String inferTypeForKey(String key, List<MemoryKey> memKeys, List<FinanceField> finFields) {
        if (finFields != null && finFields.stream().anyMatch(f -> f.key().equals(key))) return "FINANCE";
        if (memKeys != null) {
            for (MemoryKey mk : memKeys) {
                if (mk.key().equals(key)) return mk.memoryType();
            }
        }
        return "OTHER";
    }

    private static String detectSensitivePersonalKey(String lower) {
        if (lower.matches(".*\\b(religion|hindu|muslim|christian|sikh|buddhist|jewish|faith)\\b.*")) return "religion";
        if (lower.matches(".*\\b(politic|political|left[- ]wing|right[- ]wing|liberal|conservative|party)\\b.*")) return "politics";
        if (lower.matches(".*\\b(gay|lesbian|bisexual|queer|sexuality|orientation)\\b.*")) return "sexuality";
        if (lower.matches(".*\\bcaste\\b.*")) return "caste";
        return null;
    }

    private static boolean looksLikeProfession(String lowerRole) {
        return lowerRole.matches(".*\\b(engineer|developer|programmer|designer|teacher|professor|doctor|nurse|accountant|analyst|manager|architect|lawyer|writer|founder|consultant|researcher|pharmacist|scientist)\\b.*");
    }

    private static String cleanTrailingFiller(String s) {
        return s.replaceAll("(?i)\\s+(?:please|thanks|thank you|btw|currently)$", "").trim();
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String capitalizeWords(String s) {
        if (s == null || s.isBlank()) return s;
        String[] parts = s.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(capitalize(parts[i].toLowerCase(Locale.ROOT)));
        }
        return sb.toString();
    }

    public static String humanizeKey(String key) {
        if (key == null) return "";
        String k = key.startsWith("custom.") ? key.substring("custom.".length()) : key;
        String clean = k.replace('_', ' ').replace('.', ' ').trim();
        return clean.isEmpty() ? key : capitalize(clean);
    }

    public static String clipQuote(String q) {
        if (q == null) return null;
        String s = q.replaceAll("\\s+", " ").trim();
        return s.length() <= 200 ? s : s.substring(0, 197) + "...";
    }
}
