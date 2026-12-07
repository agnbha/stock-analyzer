package com.stockanalyzer.store;

import com.stockanalyzer.model.Instrument;

import java.util.List;
import java.util.Optional;

public interface InstrumentRepository {

    /** Returns the local id for this instrument, inserting it the first time it is seen. */
    long findOrCreate(String symbol, String exchange, String segment);

    Optional<Instrument> find(String symbol, String exchange, String segment);

    Optional<Instrument> byId(long id);

    List<Instrument> findAll();

    /**
     * Gives the instruments held of a segment the names a list has for them, by symbol and exchange, so the pages can
     * find a stock by its company's name; one not held yet is left for a later call. Returns how many names changed.
     */
    int name(String segment, List<Named> names);

    /** A listing's company name, as its exchange's list gives it. */
    record Named(String symbol, String exchange, String name) {
    }
}
