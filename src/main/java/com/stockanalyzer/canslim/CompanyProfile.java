package com.stockanalyzer.canslim;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;

/**
 * What a screener.in company page says about the business, for showing next to its chart: the headline
 * ratios, growth, the last quarters' revenue and profit, the last years' cash flows, who holds the shares, and what
 * the company does.
 * Every figure is nullable: a page carries only what the company reports (an ETF has almost none, a bank
 * has no "Sales").
 *
 * <p>The price-dependent ratios (market cap, P/E, dividend yield) are as they stood when the page was read,
 * alongside that price, so they can be restated at today's price from the figures that do not move with
 * it: earnings per share, book value and the share count.
 *
 * @param marketCapCr    market capitalisation, in crore rupees, at {@code price}
 * @param price          the share price the page showed
 * @param high52w        the page's 52-week high and low, rounded as the page rounds them
 * @param dividendYield  percent, at {@code price}
 * @param epsTtm         earnings per share over the trailing twelve months, falling back to the last
 *                       financial year when the page shows no trailing column
 * @param debtToEquity   borrowings over equity capital plus reserves, from the latest balance sheet
 * @param salesGrowthTtm compounded growth figures as the page prints them, in percent
 * @param quarters       the latest reported quarters, oldest first
 * @param holdings       the latest quarters of the shareholding pattern, oldest first
 * @param announcements  the filings the page lists under Announcements, newest first
 * @param concalls       the latest earnings calls the page lists, newest first
 * @param cashFlows      the latest financial years' cash flows, oldest first: screener.in publishes them a year at a
 *                       time, not a quarter
 */
public record CompanyProfile(String about,
                             String classification,
                             Double marketCapCr,
                             Double price,
                             Double high52w,
                             Double low52w,
                             Double pe,
                             Double bookValue,
                             Double dividendYield,
                             Double roce,
                             Double roe,
                             Double faceValue,
                             Double epsTtm,
                             Double debtToEquity,
                             Double salesGrowthTtm,
                             Double salesGrowth3y,
                             Double profitGrowthTtm,
                             Double profitGrowth3y,
                             YearMonth resultsQuarter,
                             YearMonth holdingQuarter,
                             List<Quarter> quarters,
                             List<Holding> holdings,
                             List<Announcement> announcements,
                             List<Concall> concalls,
                             List<CashFlow> cashFlows) {

    /** One reported quarter, in crore rupees except per-share earnings. */
    public record Quarter(YearMonth period, Double sales, Double netProfit, Double eps) {
    }

    /** The shareholding pattern at the end of a quarter, in percent of shares, and the number of holders. */
    public record Holding(YearMonth period, Double promoters, Double fiis, Double diis, Double government,
                          Double publicShare, Double others, Double shareholders) {
    }

    /**
     * A filing as the page lists it under Announcements.
     *
     * @param at      when it was filed, from the page's timestamp; null if the page gave none
     * @param title   the filing's subject, as the exchange records it
     * @param summary screener.in's one line on what it says, which most filings carry and routine ones do not
     * @param url     the filing itself, on the exchange's site
     */
    public record Announcement(Instant at, String title, String summary, String url) {
    }

    /**
     * An earnings call as the page lists it under Concalls, with the links screener.in gives for it. Signed out,
     * the transcript and screener.in's summary are labels without a link, so only the presentation has one.
     *
     * @param period          the month of the call
     * @param transcriptUrl   the call's transcript, when the page links it
     * @param presentationUrl the investor presentation for the call
     * @param recordingUrl    the call's recording
     * @param summaryUrl      where screener.in's summary of the call is read from, when the page links it
     */
    public record Concall(YearMonth period, String transcriptUrl, String presentationUrl, String recordingUrl,
                          String summaryUrl) {
    }

    /**
     * A financial year's cash flows, in crore rupees, as the page's Cash Flows table prints them.
     *
     * @param period     the month the year ended (March for most companies)
     * @param operating  cash from operating activity: what the business itself brought in
     * @param investing  cash from investing activity: spent on plant and investments (negative) or raised by selling them
     * @param financing  cash from financing activity: borrowed or raised from shareholders (positive), or repaid and
     *                   paid out as dividends (negative)
     * @param net        the year's change in cash, the three together
     * @param free       free cash flow as screener.in works it out: operating cash less what was spent on fixed assets
     * @param cfoEbitda  operating cash (before tax) as a percentage of operating profit: how much of the profit came in
     *                   as cash
     */
    public record CashFlow(YearMonth period, Double operating, Double investing, Double financing, Double net,
                           Double free, Double cfoEbitda) {
    }

    /** A profile read before the page's cash flows were kept, or of a page without them. */
    public CompanyProfile(String about, String classification, Double marketCapCr, Double price, Double high52w,
                          Double low52w, Double pe, Double bookValue, Double dividendYield, Double roce, Double roe,
                          Double faceValue, Double epsTtm, Double debtToEquity, Double salesGrowthTtm,
                          Double salesGrowth3y, Double profitGrowthTtm, Double profitGrowth3y, YearMonth resultsQuarter,
                          YearMonth holdingQuarter, List<Quarter> quarters, List<Holding> holdings,
                          List<Announcement> announcements, List<Concall> concalls) {
        this(about, classification, marketCapCr, price, high52w, low52w, pe, bookValue, dividendYield, roce, roe,
                faceValue, epsTtm, debtToEquity, salesGrowthTtm, salesGrowth3y, profitGrowthTtm, profitGrowth3y,
                resultsQuarter, holdingQuarter, quarters, holdings, announcements, concalls, List.of());
    }

    public CompanyProfile {
        quarters = List.copyOf(quarters);
        holdings = List.copyOf(holdings);
        announcements = List.copyOf(announcements);
        concalls = List.copyOf(concalls);
        cashFlows = List.copyOf(cashFlows);
    }

    /**
     * A page with no figures on it: an ETF, or a symbol screener.in does not carry. The shareholding alone
     * does not make a profile: screener.in's consolidated page for an insurer can carry that table and
     * nothing else, with every ratio blank, while the standalone page has it all.
     */
    public boolean isEmpty() {
        return marketCapCr == null && quarters.isEmpty();
    }
}
