package org.krmdemo.sitesvisits;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory {@link VisitsStore} for tests. */
final class MemoryStore implements VisitsStore {

    final List<Site> sites = new ArrayList<>();
    final Map<String, Map<String, Row>> counters = new ConcurrentHashMap<>();
    int siteReads;

    @Override
    public List<Site> sites() {
        siteReads++;
        return List.copyOf(sites);
    }

    @Override
    public synchronized void increment(String pk, String sk, Double lat, Double lon) {
        Map<String, Row> day = counters.computeIfAbsent(pk, k -> new TreeMap<>());
        Row old = day.get(sk);
        long n = old == null ? 1 : old.n() + 1;
        Double la = lat != null ? lat : old == null ? null : old.lat();
        Double lo = lon != null ? lon : old == null ? null : old.lon();
        day.put(sk, new Row(sk, n, la, lo));
    }

    @Override
    public List<Row> rows(String pk) {
        return List.copyOf(counters.getOrDefault(pk, Map.of()).values());
    }
}
