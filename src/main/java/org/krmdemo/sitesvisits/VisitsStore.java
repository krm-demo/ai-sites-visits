package org.krmdemo.sitesvisits;

import java.util.List;

/**
 * Where the counters and the site registry live. The real one is {@link DynamoVisitsStore};
 * tests use an in-memory one.
 *
 * <p>Table layout (one table for all sites):
 * <ul>
 *   <li>registry: {@code pk = "SITE"}, {@code sk = <site id>}, {@code origins} (string set), {@code zone};</li>
 *   <li>counters: {@code pk = "<site id>#<yyyy-mm-dd>"}, {@code sk = "country|region|city|device|os|browser|lang|version|page"},
 *       {@code n} (number), {@code lat}, {@code lon}.</li>
 * </ul>
 */
public interface VisitsStore {

    /** One counter row of a day. */
    record Row(String sortKey, long n, Double lat, Double lon) {
    }

    /** All registered sites. */
    List<Site> sites();

    /** Adds one to the counter {@code (pk, sk)} and remembers the coordinates when known. */
    void increment(String pk, String sk, Double lat, Double lon);

    /** All counter rows of one partition (one site, one day). */
    List<Row> rows(String pk);
}
