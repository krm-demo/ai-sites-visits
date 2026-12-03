package org.krmdemo.sitesvisits;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

/**
 * One connected site, as registered in the table ({@code pk = "SITE"}, {@code sk = <site id>}).
 *
 * @param id      the site id, usually its domain ({@code krm-demo.org}); first part of every counter key
 * @param origins browser origins whose page views count for this site ({@code https://krm-demo.org}, ...)
 * @param zone    time zone that decides where a "day" starts for this site
 */
public record Site(String id, Set<String> origins, ZoneId zone) {

    /** Partition key of the registry items. */
    public static final String REGISTRY_PK = "SITE";

    /** The site's current day. */
    public LocalDate today(Instant now) {
        return now.atZone(zone).toLocalDate();
    }

    /** Partition key of this site's counters for one day: {@code <site id>#<yyyy-mm-dd>}. */
    public String dayKey(LocalDate day) {
        return id + "#" + day;
    }
}
