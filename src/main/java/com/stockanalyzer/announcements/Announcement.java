package com.stockanalyzer.announcements;

/**
 * One corporate announcement of a company with shares listed on NSE, as NSE's announcements feed gives it.
 *
 * @param id          this app's key for it: the feed numbers nothing, so a digest of the company, the time and NSE's line
 * @param symbol      the company's NSE symbol, found from its name in NSE's lists of listed companies
 * @param company     the company's name as NSE gives it
 * @param category    NSE's subject for it, such as "Bagging/Receiving of orders/contracts"
 * @param announcedAt when NSE disseminated it, epoch seconds
 * @param text        NSE's line on it, often a sentence or two on what the document says; null when there is none
 * @param fileUrl     the document filed (a PDF, now and then a ZIP), or null when there is none
 */
public record Announcement(String id, String symbol, String company, String category, long announcedAt, String text,
                           String fileUrl) {
}
