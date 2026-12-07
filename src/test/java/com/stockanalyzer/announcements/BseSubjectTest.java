package com.stockanalyzer.announcements;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The subject a BSE filing takes from its headline, in NSE's words. Headlines made up in BSE's style. */
class BseSubjectTest {

    @Test
    @DisplayName("a headline that names its kind takes NSE's subject for it; the rest are Updates")
    void subjects() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("The Exchange has received the disclosure under Regulation 29(2) of SEBI (SAST) Regulations, 2011",
                "Disclosure under SEBI Takeover Regulations");
        expected.put("Certificate under Regulation 74(5) of SEBI (DP) Regulations, 2018",
                "Certificate under SEBI (Depositories and Participants) Regulations, 2018");
        expected.put("Newspaper Publication of the financial results", "Copy of Newspaper Publication");
        expected.put("Closure of Trading Window", "Trading Window");
        expected.put("Outcome of Board Meeting held on 7 December 2026 - Financial Results", "Outcome of Board Meeting");
        expected.put("Intimation of Board Meeting to consider financial results", "Board Meeting Intimation");
        expected.put("Clarification sought on the financial results", "Clarification");
        expected.put("Unaudited Financial Results for the quarter ended September 2026", "Financial Result Updates");
        expected.put("Investor Presentation", "Investor Presentation");
        expected.put("Schedule of Analyst/ Investor Meet to be held on December 10, 2026",
                "Analysts/Institutional Investor Meet/Con. Call Updates");
        expected.put("Investor/Analyst group meet presentation", "Analysts/Institutional Investor Meet/Con. Call Updates");
        expected.put("Intimation of submission of media release", "Press Release");
        expected.put("Intimation of record date and interest payment", "Record Date");
        expected.put("Notice of Postal Ballot", "Shareholders meeting");
        expected.put("Allotment of 12,500 equity shares under ESOS", "Allotment of Securities");
        expected.put("Credit Rating reaffirmed", "Credit Rating");
        expected.put("Acme Ltd receives Letter of Award worth Rs 48 crore", BseSubject.UPDATES);
        expected.put("Please refer to attachment.", BseSubject.UPDATES);

        Map<String, String> found = new LinkedHashMap<>();
        expected.keySet().forEach(headline -> found.put(headline, BseSubject.of(headline)));
        assertEquals(expected, found);
        assertEquals(BseSubject.UPDATES, BseSubject.of(null));
    }

    @Test
    @DisplayName("the marks follow: a routine subject is neither, an order won in the headline's words is green")
    void marks() {
        AnnouncementMarker marker = new AnnouncementMarker();
        String newspaper = "Newspaper publication regarding loss of share certificates";
        assertEquals(0, marker.mark(BseSubject.of(newspaper), newspaper).value());
        String order = "Acme Ltd receives Letter of Award worth Rs 48 crore";
        assertEquals(1, marker.mark(BseSubject.of(order), order).value());
    }
}
