package org.krmdemo.sitesvisits;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rows of many days added up for a stats page: per day, page, place, device and so on. Its size depends on how many
 * pages and places there are, not on how many people came.
 */
final class Summary {

    /** Most entries of one list; the counts of places are exact even when a list is cut. */
    static final int MOST = 300;
    static final int MOST_OF_A_PAGE = 60;
    static final int MOST_PAGES_APART = 100;

    private static final class Place {
        long n;
        double lat;
        double lon;
        long located;
    }

    private final Map<String, Long> perDay = new LinkedHashMap<>();
    private final Map<String, Long> pages = new HashMap<>();
    private final Map<String, Long> countries = new HashMap<>();
    private final Map<List<String>, Place> cities = new HashMap<>();
    private final List<Map<String, Long>> rest = List.of(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
    private static final List<String> REST_NAMES = List.of("device", "os", "browser", "lang", "version");
    private final int most;
    private long total;

    /** @param most the longest list */
    Summary(int most) {
        this.most = most;
    }

    /** The pages with the most views. */
    Set<String> mostRead(int howMany) {
        return pages.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(howMany).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    void add(LocalDate day, List<VisitsStore.Row> rows) {
        long ofDay = 0;
        for (VisitsStore.Row row : rows) {
            String[] p = Visitor.parts(row.sortKey());
            pages.merge(p[8], row.n(), Long::sum);
            ofDay += row.n();
            countries.merge(p[0], row.n(), Long::sum);
            Place city = cities.computeIfAbsent(List.of(p[2], p[1], p[0]), k -> new Place());
            city.n += row.n();
            if (row.lat() != null && row.lon() != null) {
                city.lat += row.lat() * row.n();
                city.lon += row.lon() * row.n();
                city.located += row.n();
            }
            for (int i = 0; i < rest.size(); i++) {
                rest.get(i).merge(p[3 + i], row.n(), Long::sum);
            }
        }
        perDay.merge(day.toString(), ofDay, Long::sum);
        total += ofDay;
    }

    void writeTo(Map<String, Object> body) {
        body.put("total", total);
        body.put("by_day", perDay);
        body.put("pages", pages.size());
        body.put("countries", countries.keySet().stream().filter(c -> !c.equals("-")).count());
        body.put("cities", cities.keySet().stream().filter(c -> !c.get(0).equals("-")).count());
        body.put("page", list(pages));
        body.put("country", list(countries));
        List<Object> places = new ArrayList<>();
        cities.entrySet().stream()
            .sorted(Comparator.comparingLong((Map.Entry<List<String>, Place> e) -> -e.getValue().n)
                .thenComparing(e -> String.join("|", e.getKey())))
            .limit(most)
            .forEach(e -> {
                Place c = e.getValue();
                Map<String, Object> place = new LinkedHashMap<>();
                place.put("city", e.getKey().get(0));
                place.put("region", e.getKey().get(1));
                place.put("country", e.getKey().get(2));
                place.put("n", c.n);
                place.put("lat", c.located == 0 ? null : Math.round(1000 * c.lat / c.located) / 1000.0);
                place.put("lon", c.located == 0 ? null : Math.round(1000 * c.lon / c.located) / 1000.0);
                places.add(place);
            });
        body.put("city", places);
        for (int i = 0; i < rest.size(); i++) {
            body.put(REST_NAMES.get(i), list(rest.get(i)));
        }
    }

    /** {@code [["ru", 12], ["en", 7]]}, the most frequent first. */
    private List<Object> list(Map<String, Long> counts) {
        List<Object> out = new ArrayList<>();
        counts.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(most)
            .forEach(e -> out.add(List.of(e.getKey(), e.getValue())));
        return out;
    }
}
