package org.krmdemo.sitesvisits;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Page views per day, ready to be added up: the total of a finished day is counted once from its rows and kept
 * ({@code pk = "<site id>#totals"}). Today and yesterday are always counted from their rows, so a view that arrives
 * around midnight is never lost.
 */
final class Totals {

    /** How far back the first count of a site looks. */
    static final int FIRST_DAYS = 92;

    private Totals() {
    }

    /** Views per day, oldest first, without a gap from the first kept day. */
    static TreeMap<LocalDate, Long> perDay(VisitsStore store, Site site, LocalDate today) {
        TreeMap<LocalDate, Long> perDay = new TreeMap<>();
        for (VisitsStore.Numbers day : store.numbers(site.totalsKey())) {
            perDay.put(LocalDate.parse(day.sortKey()), day.values().getOrDefault("n", 0L));
        }
        List<LocalDate> missing = new ArrayList<>();
        LocalDate day = today.minusDays(FIRST_DAYS - 1L);
        if (!perDay.isEmpty() && perDay.firstKey().isBefore(day)) {
            day = perDay.firstKey();
        }
        for (; !day.isAfter(today); day = day.plusDays(1)) {
            if (day.isAfter(today.minusDays(2)) || !perDay.containsKey(day)) {
                missing.add(day);
            }
        }
        LocalDate firstUnfinished = today.minusDays(1);
        List<Long> counted = SideBySide.read(missing, d -> {
            long n = store.rows(site.dayKey(d)).stream().mapToLong(VisitsStore.Row::n).sum();
            if (d.isBefore(firstUnfinished)) {
                store.set(site.totalsKey(), d.toString(), Map.of("n", n));
            }
            return n;
        });
        for (int i = 0; i < missing.size(); i++) {
            perDay.put(missing.get(i), counted.get(i));
        }
        return perDay;
    }

    /** Views of the last {@code days} days, today included. */
    static long last(TreeMap<LocalDate, Long> perDay, LocalDate today, int days) {
        return sum(perDay.tailMap(today.minusDays(days - 1L), true));
    }

    static long sum(Map<LocalDate, Long> perDay) {
        return perDay.values().stream().mapToLong(Long::longValue).sum();
    }
}
