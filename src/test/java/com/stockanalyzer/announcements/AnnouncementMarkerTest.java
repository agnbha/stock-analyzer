package com.stockanalyzer.announcements;

import com.stockanalyzer.announcements.AnnouncementMarker.Marker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Green, red or neither, on summaries written the way NSE writes them. The companies are made up. */
class AnnouncementMarkerTest {

    private final AnnouncementMarker marker = new AnnouncementMarker();

    private int mark(String category, String text) {
        return marker.mark(category, text).value();
    }

    @Test
    @DisplayName("the subject settles it for orders, defaults, regulators' actions, resignations and the routine")
    void bySubject() {
        assertEquals(1, mark("Bagging/Receiving of orders/contracts", "Acme Ltd has informed the Exchange"));
        assertEquals(1, mark("Commencement of commercial production/operations", null));
        assertEquals(-1, mark("Action(s) taken or orders passed", "the penalty has no material impact"));
        assertEquals(-1, mark("Corporate Insolvency Resolution Process", null));
        assertEquals(-1, mark("Resignation of Director/KMP/SMP", "Acme Ltd has informed the Exchange about Resignation"));
        assertEquals(0, mark("Copy of Newspaper Publication", "results published; profit rose 40 percent"),
                "a newspaper copy of good results is still only a copy");
        assertEquals(0, mark("Analysts/Institutional Investor Meet/Con. Call Updates", "a call on the order win"));
        Marker routine = marker.mark("  shareholders MEETING ", null);
        assertEquals(new Marker(0, "routine: shareholders MEETING"), routine, "however NSE capitalises it");
    }

    @Test
    @DisplayName("for the rest, the summary's words: more good signs than bad is green, more bad than good is red")
    void byWords() {
        assertEquals(1, mark("Credit Rating- Revision", "Acme Ltd's long-term rating was upgraded to AA from AA- with a "
                + "Stable outlook, reflecting improved credit metrics."));
        assertEquals(-1, mark("Credit Rating- Revision", "The agency downgraded Bolt Ltd's rating to BBB and revised the "
                + "outlook to negative."));
        assertEquals(1, mark("Press Release", "Crane Ltd secured a major order for a metro project and launched a new "
                + "range of products."));
        assertEquals(1, mark("Outcome of Board Meeting", "The board declared an interim dividend of Rs 5 per share."));
        assertEquals(-1, mark("Updates", "Delta Ltd received a demand notice for Rs 11 crore after search operations."));
        assertEquals(1, mark("Integrated Filing- Financial", "Net profit rose 28 percent to Rs 170 crore."));
        assertEquals(-1, mark("General Updates", "Echo Ltd reported a net loss as revenue declined 12 percent."));
        assertEquals(0, mark("General Updates", "Foxtrot Ltd has informed the Exchange about an update."),
                "nothing either way");
    }

    @Test
    @DisplayName("routine wording that only looks bad is not counted against the company")
    void falseAlarms() {
        assertEquals(0, mark("Amalgamation/Merger", "The transferor company is dissolved without winding up."));
        assertEquals(0, mark("Updates", "Shares were moved to the IEPF; share certificates were cancelled and "
                + "substituted with the depository."));
        assertEquals(0, mark("Updates", "As of November 30, zero requests were received, processed, approved, or rejected."));
        assertEquals(0, mark("General Updates", "BSE issued an observation letter with no adverse observations."));
        assertEquals(0, mark("General Updates", "The auditors reviewed the results without any adverse remarks."));
        assertEquals(0, mark("General Updates", "India Fine Chemicals Ltd has informed the Exchange about a board meeting."));
        assertEquals(0, mark("General Updates", "Options were granted at a strike price of Rs 10."));
        assertEquals(-1, mark("General Updates", "The order was cancelled by the customer."));
        assertEquals(-1, mark("General Updates", "The panel rejected the company's objections."));
    }

    @Test
    @DisplayName("a dispute is bad news unless its outcome went the company's way")
    void disputes() {
        String pending = "Pendency of Litigation(s)/dispute(s) or the outcome impacting the Company";
        assertEquals(-1, mark(pending, "A suit was filed against Golf Ltd."));
        assertEquals(1, mark(pending, "The tribunal ruled in favour of Golf Ltd and quashed the demand."));
        assertEquals(-1, mark("Pendency of any litigation(s) or dispute(s)", "A suit was filed against Golf Ltd."),
                "the feed's wording of the same subject");
    }

    @Test
    @DisplayName("the reason names what decided the mark")
    void reasons() {
        assertEquals("subject: Bagging/Receiving of orders/contracts",
                marker.mark("Bagging/Receiving of orders/contracts", null).reason());
        String reason = marker.mark("Press Release", "Hotel Ltd won an order worth Rs 50 crore.").reason();
        assertTrue(reason.contains("won") && reason.contains("order worth"), reason);
        assertEquals("no sign either way", marker.mark("Updates", null).reason());
    }
}
