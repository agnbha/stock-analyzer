package com.stockanalyzer.announcements;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether an announcement reads well or badly for the company: green for news that improves how it looks (an order
 * won, a rating upgraded, a plant commissioned, a buyback), red for news that hurts (a penalty or tax demand, a default,
 * an insolvency, a director's resignation, a rating cut), and neither for the routine filings that make up most days
 * (newspaper copies, meeting notices, analyst calls, allotments).
 *
 * <p>Rules, not a model, so every mark can be explained: NSE's subject decides first where it settles the matter
 * ({@link #POSITIVE}, {@link #NEGATIVE}, {@link #ROUTINE}); for the rest (press releases, board outcomes, credit
 * ratings, general updates) the words of NSE's line on the filing are weighed: more good signs than bad is green,
 * more bad than good is red, and an even count is neither. The reason kept with each mark names what decided it.
 */
public final class AnnouncementMarker {

    /** 1 positive, -1 negative, 0 neither; {@code reason} names the subject or the words that decided it. */
    public record Marker(int value, String reason) {
    }

    static final Set<String> POSITIVE = lower(Set.of(
            "Bagging/Receiving of orders/contracts", "Awarding of order(s)/contract(s)",
            "Commencement of commercial production/operations", "Capacity addition", "Product launch", "Buyback",
            "Public Announcement - Buyback of Shares", "Dividend", "Bonus"));

    static final Set<String> NEGATIVE = lower(Set.of(
            "Action(s) taken or orders passed", "Action(s) initiated or orders passed",
            "Corporate Insolvency Resolution Process", "Defaults on Payment of Interest/Principal",
            "Strikes/Lockouts/Disturbances", "Suspension of Trading", "Resignation of Director/KMP/SMP", "Resignation",
            "Fraud/Default/Arrest", "Default"));

    static final Set<String> ROUTINE = lower(Set.of(
            "Copy of Newspaper Publication", "Shareholders meeting", "Analysts/Institutional Investor Meet/Con. Call Updates",
            "Record Date", "Trading Window", "ESOP/ESOS/ESPS", "Allotment of Securities", "Investor Presentation",
            "Spurt in Volume", "Price movement", "News Verification", "Rumour Verification - Regulation 30(11)",
            "Clarification - Financial Results", "Committee Meeting Updates", "Corrigendum", "Amendment to AOA/MOA",
            "Amendment(s)", "Registrar & Share Transfer Agent Update", "Structural Digital Database",
            "Certificate under SEBI (Depositories and Participants) Regulations, 2018", "Loss of Share Certificates",
            "Name and Symbol Change", "Change in Company Secretary/Compliance Officer", "Retirement", "Cessation",
            "Appointment", "Change in Director(s)", "Change in Management", "Board Meeting Intimation",
            "Disclosure under SEBI Takeover Regulations", "Closure of Buy Back", "Conversion"));

    /** Subjects that are bad news unless the words say otherwise: the outcome of a dispute can go either way. */
    static final Set<String> NEGATIVE_UNLESS_SAID = lower(Set.of(
            "Pendency of Litigation(s)/dispute(s) or the outcome impacting the Company",
            "Pendency of any litigation(s) or dispute(s)"));

    private static final List<Cue> GOOD = cues(
            "upgrad(?:e|ed|es|ing)", "secur(?:ed|es) (?:an? |the |new )?(?:major |large )?(?:orders?|contracts?|mandates?)",
            "bag(?:ged|s) ", "\\bwon\\b", "\\bwins?\\b", "orders? worth", "orders? (?:valued|aggregating|totall?ing)",
            "received (?:an? |new )?(?:orders?|contracts?|letter of (?:award|intent|acceptance))",
            "letter of (?:award|intent|acceptance)", "empanel(?:ment|led)",
            "(?:received|granted|obtained) (?:the )?(?:final |tentative )?approval",
            "approval (?:from|of) (?:the )?(?:us ?fda|cdsco|ema|dcgi)", "\\bus ?fda\\b.{0,40}approv",
            "launch(?:ed|es)?\\b", "commenc(?:ed|ement of) (?:commercial )?(?:production|operations)", "commissioned",
            "capacity (?:expansion|addition)", "interim dividend", "final dividend", "bonus (?:issue|shares)",
            "buy[- ]?back", "(?:profit|revenue|income|sales|ebitda)s? (?:rose|increased|grew|jumped|surged|up)",
            "(?:increase|growth|rise) (?:of|in) (?:\\S+ ){0,2}(?:profit|revenue|income|sales|ebitda)",
            "record (?:high|revenue|profit|sales)", "acqui(?:red|re|sition of)", "partnership with",
            "collaborat(?:e|ion)", "memorandum of understanding", "\\bmou\\b", "outlook (?:revised|changed) to positive",
            "positive outlook", "in (?:its )?favou?r", "quashed", "set aside");

    private static final List<Cue> BAD = cues(
            "downgrad(?:e|ed|es|ing)", "penalt(?:y|ies)", "\\bfined\\b", "fine of (?:rs|inr|₹)", "show[- ]cause",
            "demand notice", "tax demand", "demand of (?:rs|inr|₹)", "injunction",
            "attachment (?:order|before judgment|of (?:the )?(?:property|assets|bank))", "provisionally attach",
            "default(?:ed|s)?\\b", "insolvency", "liquidation", "(?<!without )winding[- ]up", "fraud", "\\braids?\\b",
            "search (?:operations?|and seizure)", "resign(?:ed|ation)", "suspen(?:ded|sion)", "net loss",
            "loss(?:es)? widened", "declin(?:e|ed|ing)", "\\bfell\\b",
            "(?:profit|revenue|income|sales|ebitda)s? (?:fell|declined|dropped|decreased|down)", "qualified opinion",
            "(?<!no )(?<!without )(?<!without any )adverse", "lawsuit", "terminat(?:ed|ion)",
            "cancell?(?:ed|ation) of (?:the )?(?:orders?|contracts?|licen[cs]es?|approvals?|registrations?|agreements?)",
            "(?:orders?|contracts?|licen[cs]es?|approvals?|agreements?) (?:\\S+ ){0,3}(?:was|were|has been|have been) cancell?ed",
            "revoked", "rejected the company",
            "(?:applications?|appeals?|petitions?|objections?) (?:\\S+ ){0,3}(?:was|were|has been|have been) rejected",
            "pledge (?:created|creation|of (?:equity )?shares)", "invocation", "fire (?:broke out|incident|accident|at)",
            "incident of fire", "accident", "\\bstrike\\b(?! price)", "lockout", "shut ?down", "warning letter",
            "violation", "non-compliance", "negative outlook", "outlook (?:revised|changed) to negative",
            "rating watch with negative");

    private record Cue(Pattern pattern, String source) {
    }

    /**
     * @param category NSE's subject for the filing
     * @param text     NSE's line on the filing, which often says what the document does; may be null
     */
    public Marker mark(String category, String text) {
        String subject = category == null ? "" : category.strip().toLowerCase(Locale.ROOT);
        if (POSITIVE.contains(subject)) {
            return new Marker(1, "subject: " + category.strip());
        }
        if (NEGATIVE.contains(subject)) {
            return new Marker(-1, "subject: " + category.strip());
        }
        if (ROUTINE.contains(subject)) {
            return new Marker(0, "routine: " + category.strip());
        }
        String words = text == null ? "" : text.toLowerCase(Locale.ROOT);
        List<String> good = found(GOOD, words);
        List<String> bad = found(BAD, words);
        if (NEGATIVE_UNLESS_SAID.contains(subject) && good.size() <= bad.size()) {
            return new Marker(-1, "subject: " + category.strip() + (bad.isEmpty() ? "" : "; " + String.join(", ", bad)));
        }
        if (good.size() > bad.size()) {
            return new Marker(1, String.join(", ", good));
        }
        if (bad.size() > good.size()) {
            return new Marker(-1, String.join(", ", bad));
        }
        return new Marker(0, good.isEmpty() ? "no sign either way" : "even: " + String.join(", ", good) + " / "
                + String.join(", ", bad));
    }

    private static List<String> found(List<Cue> cues, String words) {
        List<String> found = new ArrayList<>();
        for (Cue cue : cues) {
            Matcher m = cue.pattern().matcher(words);
            if (m.find()) {
                found.add(m.group().strip());
            }
        }
        return found;
    }

    private static List<Cue> cues(String... patterns) {
        List<Cue> cues = new ArrayList<>();
        for (String pattern : patterns) {
            cues.add(new Cue(Pattern.compile(pattern), pattern));
        }
        return List.copyOf(cues);
    }

    private static Set<String> lower(Set<String> subjects) {
        return subjects.stream().map(s -> s.toLowerCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
    }
}
