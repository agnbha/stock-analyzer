package com.stockanalyzer.announcements;

/**
 * One corporate announcement as NSE lists it on its Corporate Filings page.
 *
 * @param seqId       NSE's own number for the filing, unique across all of them
 * @param category    NSE's subject for it, such as "Bagging/Receiving of orders/contracts"
 * @param announcedAt when it was disseminated, epoch seconds
 * @param oneLiner    NSE's line on it ("... has informed the Exchange about ..."), often no more than the subject
 * @param summary     NSE's own summary of the attached document, a paragraph of four or five sentences; null where NSE
 *                    gives none (filings before late November 2026, and those with no document to read)
 * @param fileUrl     the attached document (a PDF, now and then a ZIP), or null when there is none
 * @param fileSize    as NSE gives it ("400.88 KB"), or null
 */
public record Announcement(String seqId, String symbol, String company, String isin, String category,
                           long announcedAt, String oneLiner, String summary, String fileUrl, String fileSize) {
}
