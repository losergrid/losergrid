package org.losergrid.storage.cql;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import org.losergrid.core.exception.BadRequestException;

/**
 * Time resolutions for application counters. Buckets are aligned to UTC.
 */
public enum CounterResolution {
    ALL,
    MINUTE,
    HOUR,
    DAY,
    MONTH;

    /** Parses a resolution name such as {@code day}. Case-insensitive; blank means {@link #ALL}. */
    public static CounterResolution parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return ALL;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid_request",
                    "Unknown counter resolution '" + raw + "'; use all, minute, hour, day or month");
        }
    }

    /** Lower-case name as stored in Cassandra and returned by the API. */
    public String cqlValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Start of the bucket that contains {@code epochMillis}; 0 for {@link #ALL}. */
    public long bucketStart(long epochMillis) {
        return switch (this) {
            case ALL -> 0L;
            case MINUTE -> Math.floorDiv(epochMillis, 60_000L) * 60_000L;
            case HOUR -> Math.floorDiv(epochMillis, 3_600_000L) * 3_600_000L;
            case DAY -> Math.floorDiv(epochMillis, 86_400_000L) * 86_400_000L;
            case MONTH -> ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC)
                    .withDayOfMonth(1)
                    .truncatedTo(ChronoUnit.DAYS)
                    .toInstant()
                    .toEpochMilli();
        };
    }
}
