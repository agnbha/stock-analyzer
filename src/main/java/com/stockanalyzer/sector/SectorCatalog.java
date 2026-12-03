package com.stockanalyzer.sector;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The 22 sectors of the NSE's classification of listed companies, which screener.in files every company under, and
 * the industries each holds. NSDL's fortnightly FPI report by sector uses the same 22 names, so a stock's sector and
 * the foreign money going into that sector can be put side by side.
 *
 * <p>A sector's code is screener.in's second level of the classification (IN0101 is Chemicals; the first level, IN01,
 * is the broad group Commodities). The list is {@code sector-industries.csv}: one row a screener.in industry, the
 * deepest level a company page names, which sector it sits under. It was read off screener.in's market index; an
 * industry it does not list leaves a stock unclassified until a row is added.
 */
public final class SectorCatalog {

    private static final String RESOURCE = "sector-industries.csv";
    private static final SectorCatalog STANDARD = load(RESOURCE);

    /** One sector: screener.in's code for it and the name the NSE and NSDL both use. */
    public record Sector(String code, String name) {
    }

    /** One industry of a sector. */
    public record Industry(String sectorCode, String name) {
    }

    private final Map<String, Sector> sectors = new LinkedHashMap<>();
    private final List<Industry> industries = new ArrayList<>();

    /** The catalog shipped in the jar. */
    public static SectorCatalog standard() {
        return STANDARD;
    }

    static SectorCatalog load(String resource) {
        SectorCatalog catalog = new SectorCatalog();
        try (InputStream in = SectorCatalog.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + resource);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String header = reader.readLine();
            if (header == null || !header.equals("sector_code|sector|industry")) {
                throw new IllegalStateException(resource + " does not start with its header: " + header);
            }
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (line.isBlank()) {
                    continue;
                }
                String[] cells = line.split("\\|", -1);
                if (cells.length != 3 || cells[0].isBlank() || cells[1].isBlank() || cells[2].isBlank()) {
                    throw new IllegalStateException(resource + " has a malformed row: " + line);
                }
                Sector sector = catalog.sectors.computeIfAbsent(cells[0], code -> new Sector(code, cells[1]));
                if (!sector.name().equals(cells[1])) {
                    throw new IllegalStateException(resource + " names " + cells[0] + " both " + sector.name()
                            + " and " + cells[1]);
                }
                catalog.industries.add(new Industry(cells[0], cells[2]));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return catalog;
    }

    /** The sectors in the order of their codes. */
    public List<Sector> sectors() {
        return List.copyOf(sectors.values());
    }

    public List<Industry> industries() {
        return List.copyOf(industries);
    }

    /** The sector with this name, however it is capitalised or spaced: NSDL's names are matched to ours this way. */
    public Optional<Sector> byName(String name) {
        String wanted = normalise(name);
        return sectors.values().stream().filter(sector -> normalise(sector.name()).equals(wanted)).findFirst();
    }

    private static String normalise(String name) {
        return name == null ? "" : name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
