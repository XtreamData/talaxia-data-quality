package org.talaxia.dq;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Times as dq.db keeps them: ISO-8601 in UTC, to the millisecond, so text order is time order. */
public final class Times {
    private Times() {}

    public static String now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    public static String daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
