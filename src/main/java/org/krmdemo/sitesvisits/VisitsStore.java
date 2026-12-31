package org.krmdemo.sitesvisits;

import java.util.List;
import java.util.Map;

/**
 * Where the counters and the site registry live. The real one is {@link DynamoVisitsStore};
 * tests use an in-memory one.
 *
 * <p>Table layout (one table for all sites):
 * <ul>
 *   <li>registry: {@code pk = "SITE"}, {@code sk = <site id>}, {@code origins} (string set), {@code zone};</li>
 *   <li>counters: {@code pk = "<site id>#<yyyy-mm-dd>"}, {@code sk = "country|region|city|device|os|browser|lang|version|page"},
 *       {@code n} (number), {@code lat}, {@code lon};</li>
 *   <li>totals of finished days: {@code pk = "<site id>#totals"}, {@code sk = <yyyy-mm-dd>}, {@code n} (see {@link Totals});</li>
 *   <li>reading times: {@code pk = "<site id>#reading#<yyyy-mm-dd>"},
 *       {@code sk = "page|lang|key of the section list"}, many numbers (see {@link Reading}), and
 *       {@code sk = "page|lang|go|target"}, {@code n}: links followed;</li>
 *   <li>answers kept for everybody: {@code pk = "<site id>#kept"}, {@code sk = "reading|<days>"}, {@code body} (JSON),
 *       {@code claimed} (epoch second of the last count).</li>
 * </ul>
 */
public interface VisitsStore {

    /** One counter row of a day. */
    record Row(String sortKey, long n, Double lat, Double lon) {
    }

    /** One item that holds named numbers. */
    record Numbers(String sortKey, Map<String, Long> values) {
    }

    /** All registered sites. */
    List<Site> sites();

    /** Adds one to the counter {@code (pk, sk)} and remembers the coordinates when known. */
    void increment(String pk, String sk, Double lat, Double lon);

    /** All counter rows of one partition (one site, one day). */
    List<Row> rows(String pk);

    /** Adds to the named numbers of one item, in one write; a missing item or number starts from zero. */
    void add(String pk, String sk, Map<String, Long> numbers);

    /** Sets the named numbers of one item. */
    void set(String pk, String sk, Map<String, Long> numbers);

    /** An answer kept for everybody; {@code body} is null until it is counted for the first time. */
    record Kept(long claimed, String body) {
    }

    /** The kept answer, or null. */
    Kept kept(String pk, String sk);

    /**
     * Says that the caller counts the kept answer anew. Only one of many callers gets {@code true}.
     *
     * @param before {@link Kept#claimed()} as the caller read it, or null when there was no answer
     */
    boolean claim(String pk, String sk, Long before, long now);

    /** Replaces the kept answer. */
    void keep(String pk, String sk, String body);

    /** All items of named numbers of one partition, in the order of their sort keys. */
    List<Numbers> numbers(String pk);
}
