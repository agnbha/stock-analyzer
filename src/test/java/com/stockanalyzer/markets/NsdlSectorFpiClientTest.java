package com.stockanalyzer.markets;

import com.stockanalyzer.sector.SectorCatalog;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * NSDL's fortnightly sector-wise FPI report, from pages laid out as NSDL lays them out: four blocks of columns (AUC at
 * the start, net investment over the fortnight before, over the report's own fortnight, AUC at its end), each twelve
 * columns in rupees crore then twelve in US dollars, equity first. The figures are invented.
 */
class NsdlSectorFpiClientTest {

    private static final SectorCatalog CATALOG = SectorCatalog.standard();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * A report whose own fortnight ends on {@code end}: every sector of the catalog with the given net equity
     * investment (the same for all unless {@code net} names one) and equity AUC ten times the sector's position, plus
     * NSDL's rows that belong to no sector. The other columns hold decoys, so a wrong column shows.
     */
    static String report(String previousEnd, String end, String fortnight, Map<String, String> net) {
        StringBuilder page = new StringBuilder("<html><body><table>");
        page.append("<tr><td></td><td></td>")
                .append("<td colspan='24'>AUC as on ").append(previousEnd).append("</td>")
                .append("<td colspan='24'>Net Investment previous fortnight</td>")
                .append("<td colspan='24'>Net Investment ").append(fortnight).append("</td>")
                .append("<td colspan='24'>AUC as on ").append(end).append("</td></tr>");
        page.append("<tr><td></td><td></td>");
        for (int block = 0; block < 4; block++) {
            page.append("<td colspan='12'>IN INR Cr.</td><td colspan='12'>IN USD Mn</td>");
        }
        page.append("</tr><tr><td>Sr. No.</td><td>Sectors</td>");
        for (int column = 0; column < 96; column++) {
            page.append("<td>").append(column % 12 == 0 ? "Equity" : "Other").append("</td>");
        }
        page.append("</tr>");
        int number = 1;
        List<SectorCatalog.Sector> sectors = new ArrayList<>(CATALOG.sectors());
        for (SectorCatalog.Sector sector : sectors) {
            row(page, String.valueOf(number), sector.name().replace("&", "&amp;"),
                    net.getOrDefault(sector.name(), net.getOrDefault("*", "0")), (number * 10) + ",000");
            number++;
        }
        row(page, String.valueOf(number++), "Sovereign", "9,99,999", "9,99,999");
        row(page, String.valueOf(number), "Others", "9,99,999", "9,99,999");
        row(page, "", "Grand Total", "9,99,999", "9,99,999");
        return page.append("</table><table><tr><td>Sr. No.</td><td>Companies</td></tr></table></body></html>").toString();
    }

    private static void row(StringBuilder page, String number, String name, String net, String auc) {
        page.append("<tr><td>").append(number).append("</td><td>").append(name).append("</td>");
        for (int block = 0; block < 8; block++) {
            for (int column = 0; column < 12; column++) {
                String value = "77";
                if (column == 0 && block == 4) {
                    value = net;
                } else if (column == 0 && block == 6) {
                    value = auc;
                }
                page.append("<td>").append(value).append("</td>");
            }
        }
        page.append("</tr>");
    }

    @Test
    @DisplayName("each sector's equity bought less sold in the report's fortnight, and held at its end")
    void readsTheReportsOwnFortnight() {
        String page = report("October 31, 2026", "November 15, 2026", "November 01-15, 2026",
                Map.of("*", "1,234", "Financial Services", "-43,102", "Metals & Mining", "(5)"));

        NsdlSectorFpiClient.Report report = NsdlSectorFpiClient.parse(page, CATALOG);

        assertEquals(LocalDate.of(2026, 11, 15), report.date(), "the last AUC block's date");
        assertEquals(22, report.netEquity().size(), "no sovereign, others or total");
        assertEquals(-43_102.0, report.netEquity().get(code("Financial Services")));
        assertEquals(1_234.0, report.netEquity().get(code("Chemicals")));
        assertEquals(-5.0, report.netEquity().get(code("Metals & Mining")), "a net sale in brackets too");
        assertEquals(10_000.0, report.equityAuc().get(code("Chemicals")), "the first sector in the table");
        assertEquals(220_000.0, report.equityAuc().get(code("Diversified")), "the last");
    }

    @Test
    @DisplayName("a page without the header naming its fortnight, or short of a sector, is an error")
    void brokenPages() {
        assertThrows(MarketDataException.class,
                () -> NsdlSectorFpiClient.parse("<html><table><tr><td>nothing</td></tr></table></html>", CATALOG));
        String page = report("October 31, 2026", "November 15, 2026", "November 01-15, 2026", Map.of())
                .replace("<td>Textiles</td>", "<td>Textile Products</td>");
        assertThrows(MarketDataException.class, () -> NsdlSectorFpiClient.parse(page, CATALOG),
                "a sector renamed would silently go missing otherwise");
    }

    @Test
    @DisplayName("the listing names each report's file however it is spelled, under the site's root")
    void listing() {
        String page = """
                <select name="ddlDate">
                  <option value="~/StaticReports/Fortnightly_Sector_wise_FII_Investment_Data/FIIInvestSector_Nov152026.html">NOV 15, 2026</option>
                  <option value="~/StaticReports/Fortnightly_Sector_wise_FII_Investment_Data/FIIInvestSector_June302026.html">JUNE 30, 2026</option>
                  <option value="~/StaticReports/Fortnightly_Sector_wise_FII_Investment_Data/FIIInvestSectorMay152020.html">May 15, 2020</option>
                  <option value="~/StaticReports/Fortnightly_Sector_wise_FII_Investment_Data/FIIInvestSector_Feb152015.htm">Feb 15, 2015</option>
                  <option value="0">Select</option>
                </select>""";

        SortedMap<LocalDate, URI> files = NsdlSectorFpiClient.parseListing(page,
                URI.create("https://www.fpi.nsdl.co.in/Reports/FPI_Fortnightly_Selection.aspx"));

        assertEquals(List.of(LocalDate.of(2015, 2, 15), LocalDate.of(2020, 5, 15), LocalDate.of(2026, 6, 30),
                LocalDate.of(2026, 11, 15)), List.copyOf(files.keySet()));
        assertEquals(URI.create("https://www.fpi.nsdl.co.in/StaticReports/Fortnightly_Sector_wise_FII_Investment_Data/"
                + "FIIInvestSector_Nov152026.html"), files.get(LocalDate.of(2026, 11, 15)));
    }

    @Test
    @DisplayName("the listing is read once and each report once, however many sectors and figures are asked for")
    void eachPageOnce() throws IOException {
        List<String> asked = new CopyOnWriteArrayList<>();
        serve(asked, Map.of(
                "/StaticReports/FIIInvestSector_Oct312026.html", report("October 15, 2026", "October 31, 2026",
                        "October 16-31, 2026", Map.of("*", "100")),
                "/StaticReports/FIIInvestSector_Nov152026.html", report("October 31, 2026", "November 15, 2026",
                        "November 01-15, 2026", Map.of("*", "-200"))));
        NsdlSectorFpiClient client = new NsdlSectorFpiClient(HttpClient.newHttpClient(),
                "http://localhost:" + server.getAddress().getPort() + "/Reports/FPI_Fortnightly_Selection.aspx",
                Duration.ZERO, CATALOG);

        assertEquals(List.of(new Observation(LocalDate.of(2026, 10, 31), 100.0),
                        new Observation(LocalDate.of(2026, 11, 15), -200.0)),
                client.fetch(NsdlSectorFpiClient.Figure.NET_EQUITY, code("Realty"), LocalDate.of(2026, 10, 20)));
        assertEquals(List.of(new Observation(LocalDate.of(2026, 11, 15), 10_000.0)),
                client.fetch(NsdlSectorFpiClient.Figure.EQUITY_AUC, code("Chemicals"), LocalDate.of(2026, 11, 1)),
                "only the reports from the day asked for on");
        assertEquals(List.of("/Reports/FPI_Fortnightly_Selection.aspx", "/StaticReports/FIIInvestSector_Oct312026.html",
                "/StaticReports/FIIInvestSector_Nov152026.html"), asked);
    }

    private static String code(String name) {
        return CATALOG.byName(name).orElseThrow().code();
    }

    private void serve(List<String> asked, Map<String, String> reports) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            assertEquals("stock-analyzer/1.0", exchange.getRequestHeaders().getFirst("User-Agent"));
            String path = exchange.getRequestURI().getPath();
            asked.add(path);
            String body;
            if (path.equals("/Reports/FPI_Fortnightly_Selection.aspx")) {
                StringBuilder options = new StringBuilder("<select>");
                reports.keySet().forEach(file -> options.append("<option value=\"~").append(file).append("\">x</option>"));
                body = options.append("</select>").toString();
            } else {
                body = reports.get(path);
            }
            byte[] bytes = (body == null ? "missing" : body).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
