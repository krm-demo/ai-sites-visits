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
 * @param least   reading times of a page or section with fewer readers than this are not shown to everybody
 * @param refresh seconds between two counts of the reading times shown to everybody
 */
public record Site(String id, Set<String> origins, ZoneId zone, int least, int refresh) {

    /** {@link #least} of a site that does not say otherwise. */
    public static final int LEAST_READERS = 10;

    /** {@link #refresh} of a site that does not say otherwise: an hour. */
    public static final int REFRESH_SECONDS = 3600;

    /** A site with the usual {@link #LEAST_READERS} and {@link #REFRESH_SECONDS}. */
    public Site(String id, Set<String> origins, ZoneId zone) {
        this(id, origins, zone, LEAST_READERS, REFRESH_SECONDS);
    }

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

    /** Partition key of the totals of this site's finished days. */
    public String totalsKey() {
        return id + "#totals";
    }

    /** Partition key of the reading times of one day. */
    public String readingKey(LocalDate day) {
        return id + "#reading#" + day;
    }

    /** Partition key of the answers kept for everybody. */
    public String keptKey() {
        return id + "#kept";
    }
}
