package com.stockanalyzer.announcements;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A subject for a BSE filing, which BSE's feed gives none: NSE's name for the kind of filing, where the headline says
 * plainly which kind it is (a press release, a newspaper copy, a takeover-code disclosure, a board meeting), else NSE's
 * catch-all "Updates". So the page's Subject box and the green and red marks treat both exchanges' filings alike; the
 * marks of the rest come from the headline's words, as for NSE's general updates.
 */
public final class BseSubject {

    /** The subject when the headline names no kind of filing. */
    public static final String UPDATES = "Updates";

    private record Rule(Pattern words, String subject) {
    }

    /** First match wins: an outcome before a notice of the meeting, a meeting's results before results alone. */
    private static final List<Rule> RULES = List.of(
            rule("regulation\\s*(?:29|31)\\s*\\(\\s*[1-3]\\s*\\)|\\bsast\\b|substantial acquisition",
                    "Disclosure under SEBI Takeover Regulations"),
            rule("regulation\\s*74\\s*\\(\\s*5\\s*\\)",
                    "Certificate under SEBI (Depositories and Participants) Regulations, 2018"),
            rule("newspaper", "Copy of Newspaper Publication"),
            rule("trading window", "Trading Window"),
            rule("outcome of (?:the )?board meeting|board meeting held|outcome of (?:the )?meeting of (?:the )?board",
                    "Outcome of Board Meeting"),
            rule("board meeting", "Board Meeting Intimation"),
            rule("clarification", "Clarification"),
            rule("financial results?\\b", "Financial Result Updates"),
            rule("investor presentation", "Investor Presentation"),
            rule("analyst|investors?\\s*(?:/\\s*analysts?\\s*)?(?:group )?meet|con(?:ference)?\\.?\\s*call|earnings call"
                    + "|one[- ]on[- ]one", "Analysts/Institutional Investor Meet/Con. Call Updates"),
            rule("press release|media release", "Press Release"),
            rule("record date", "Record Date"),
            rule("postal ballot|general meeting|\\bagm\\b|\\begm\\b", "Shareholders meeting"),
            rule("\\ballot(?:ment|ted)\\b", "Allotment of Securities"),
            rule("credit rating", "Credit Rating"));

    private BseSubject() {
    }

    /** The subject for a filing with this headline; {@link #UPDATES} for none or one that names no kind. */
    public static String of(String headline) {
        if (headline == null) {
            return UPDATES;
        }
        String words = headline.toLowerCase(Locale.ROOT);
        for (Rule rule : RULES) {
            if (rule.words().matcher(words).find()) {
                return rule.subject();
            }
        }
        return UPDATES;
    }

    private static Rule rule(String words, String subject) {
        return new Rule(Pattern.compile(words), subject);
    }
}
