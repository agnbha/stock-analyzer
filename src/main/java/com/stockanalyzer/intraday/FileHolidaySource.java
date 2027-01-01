package com.stockanalyzer.intraday;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Reads holidays from classpath files of {@code YYYY-MM-DD  # description}
 * lines, one file a year. The NSE publishes its list annually; keeping it as an
 * editable file means updating it is a new file, not a code change. Several
 * files are read together (comma-separated), so the year that is ending keeps
 * its last holidays while the next year's are added.
 */
public final class FileHolidaySource implements HolidaySource {

    private static final Logger log = LoggerFactory.getLogger(FileHolidaySource.class);

    private final Set<LocalDate> holidays;

    private FileHolidaySource(Set<LocalDate> holidays) {
        this.holidays = holidays;
    }

    /**
     * @param resources one classpath file, or several separated by commas; a file not found is skipped with a warning
     */
    public static FileHolidaySource fromClasspath(String resources) {
        Set<LocalDate> dates = new LinkedHashSet<>();
        for (String resource : resources.split(",")) {
            resource = resource.trim();
            if (!resource.isEmpty()) {
                read(resource, dates);
            }
        }
        if (dates.isEmpty()) {
            log.warn("No holidays read from '{}'; only weekends will be skipped", resources);
        }
        return new FileHolidaySource(dates);
    }

    private static void read(String resource, Set<LocalDate> dates) {
        try (InputStream in = FileHolidaySource.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                log.warn("Holiday file '{}' not found on the classpath", resource);
                return;
            }
            new String(in.readAllBytes()).lines()
                    .map(FileHolidaySource::stripComment)
                    .filter(line -> !line.isEmpty())
                    .forEach(line -> dates.add(LocalDate.parse(line)));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read holiday file " + resource, e);
        }
    }

    /** Everything from the first {@code #} onward is a comment, including a whole line of it. */
    private static String stripComment(String line) {
        int comment = line.indexOf('#');
        return (comment < 0 ? line : line.substring(0, comment)).trim();
    }

    @Override
    public Set<LocalDate> holidays() {
        return holidays;
    }

    @Override
    public Optional<LocalDate> coveredUntil() {
        return holidays.stream().max(LocalDate::compareTo);
    }
}
