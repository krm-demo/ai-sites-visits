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
 */
public record Site(String id, Set<String> origins, ZoneId zone, int least) {

    /** {@link #least} of a site that does not say otherwise. */
    public static final int LEAST_READERS = 10;

    /** A site with the usual {@link #LEAST_READERS}. */
    public Site(String id, Set<String> origins, ZoneId zone) {
        this(id, origins, zone, LEAST_READERS);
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

    /** Partition key of the marks of different visitors, one item per day (see {@link People}). */
    public String peopleKey() {
        return id + "#people";
    }

    /** Partition key of the random number of the current day. */
    public String randomKey() {
        return id + "#random";
    }

    /** Partition key of the views that were no people's, one item per day: {@code robots}, {@code programs}. */
    public String programsKey() {
        return id + "#programs";
    }

    /** Partition key of the reading times of one day. */
    public String readingKey(LocalDate day) {
        return id + "#reading#" + day;
    }
}
