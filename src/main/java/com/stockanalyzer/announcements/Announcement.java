package com.stockanalyzer.announcements;

/**
 * One corporate announcement of a listed company, as an exchange's announcements feed gives it.
 *
 * @param id          this app's key for it: neither feed numbers its items, so a digest of the item
 * @param exchange    the exchange whose feed it came from, NSE or BSE
 * @param symbol      the company's NSE symbol (its BSE symbol when NSE does not list it), found from its name in NSE's
 *                    lists of listed companies or from BSE's scrip code
 * @param company     the company's name as the exchange gives it
 * @param category    NSE's subject for it, such as "Bagging/Receiving of orders/contracts"; for a BSE filing, which
 *                    comes without one, the subject its headline names ({@link BseSubject})
 * @param announcedAt when the exchange disseminated it, epoch seconds
 * @param text        NSE's line on it, often a sentence or two on what the document says, or BSE's headline; null when
 *                    there is none
 * @param fileUrl     the document filed (a PDF, now and then a ZIP), or null when there is none
 */
public record Announcement(String id, String exchange, String symbol, String company, String category,
                           long announcedAt, String text, String fileUrl) {
}
