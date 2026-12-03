package com.stockanalyzer.sector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sectors shipped in the jar, and the industries filed under them. */
class SectorCatalogTest {

    private final SectorCatalog catalog = SectorCatalog.standard();

    @Test
    @DisplayName("the 22 sectors, named exactly as NSDL's sector-wise FPI report names them")
    void theNsdlSectors() {
        assertEquals(Set.of("Automobile and Auto Components", "Capital Goods", "Chemicals", "Construction",
                        "Construction Materials", "Consumer Durables", "Consumer Services", "Diversified",
                        "Fast Moving Consumer Goods", "Financial Services", "Forest Materials", "Healthcare",
                        "Information Technology", "Media, Entertainment & Publication", "Metals & Mining",
                        "Oil, Gas & Consumable Fuels", "Power", "Realty", "Services", "Telecommunication", "Textiles",
                        "Utilities"),
                Set.copyOf(catalog.sectors().stream().map(SectorCatalog.Sector::name).toList()));
        assertEquals(22, catalog.sectors().size());
        assertTrue(catalog.sectors().stream().allMatch(sector -> sector.code().matches("IN\\d{4}")),
                "screener.in's second level of the classification");
    }

    @Test
    @DisplayName("every industry once, under a sector the catalog has, and every sector with at least one")
    void industries() {
        Set<String> names = new HashSet<>();
        Set<String> codes = new HashSet<>(catalog.sectors().stream().map(SectorCatalog.Sector::code).toList());
        Set<String> used = new HashSet<>();
        for (SectorCatalog.Industry industry : catalog.industries()) {
            assertTrue(names.add(industry.name()), "listed twice: " + industry.name());
            assertTrue(codes.contains(industry.sectorCode()), industry.toString());
            assertTrue(!industry.name().contains("›") && !industry.name().contains("|"), industry.name());
            used.add(industry.sectorCode());
        }
        assertEquals(codes, used);
        assertTrue(catalog.industries().size() > 180, "about 190 of screener.in's industries");
    }

    @Test
    @DisplayName("a sector is found by its name however it is capitalised or spaced")
    void byName() {
        assertEquals("IN0501", catalog.byName("  financial   SERVICES ").orElseThrow().code());
        assertEquals("Metals & Mining", catalog.byName("Metals & Mining").orElseThrow().name());
        assertTrue(catalog.byName("Sovereign").isEmpty(), "NSDL's rows that are no sector");
        assertEquals(List.of(), catalog.byName(null).stream().toList());
    }
}
