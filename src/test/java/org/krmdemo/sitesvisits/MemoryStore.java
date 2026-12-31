package org.krmdemo.sitesvisits;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory {@link VisitsStore} for tests. */
class MemoryStore implements VisitsStore {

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
    public synchronized List<Row> rows(String pk) {
        rowReads++;
        return List.copyOf(counters.getOrDefault(pk, Map.of()).values());
    }

    final Map<String, Map<String, Map<String, Long>>> numbers = new ConcurrentHashMap<>();
    int rowReads;
    int numberReads;

    @Override
    public synchronized void add(String pk, String sk, Map<String, Long> add) {
        Map<String, Long> item = numbers.computeIfAbsent(pk, k -> new TreeMap<>()).computeIfAbsent(sk, k -> new TreeMap<>());
        add.forEach((name, n) -> item.merge(name, n, Long::sum));
    }

    @Override
    public synchronized void set(String pk, String sk, Map<String, Long> values) {
        numbers.computeIfAbsent(pk, k -> new TreeMap<>()).computeIfAbsent(sk, k -> new TreeMap<>()).putAll(values);
    }

    int raises;

    @Override
    public synchronized void raise(String pk, String sk, String name, long number) {
        raises++;
        numbers.computeIfAbsent(pk, k -> new TreeMap<>()).computeIfAbsent(sk, k -> new TreeMap<>()).merge(name, number, Math::max);
    }

    final Map<String, String[]> randoms = new ConcurrentHashMap<>();

    @Override
    public synchronized String random(String pk, String day, String fresh) {
        String[] kept = randoms.get(pk);
        if (kept == null || kept[0].compareTo(day) < 0) {
            randoms.put(pk, kept = new String[]{day, fresh});
        }
        return kept[1];
    }

    @Override
    public synchronized List<Numbers> numbers(String pk) {
        numberReads++;
        List<Numbers> out = new ArrayList<>();
        numbers.getOrDefault(pk, Map.of()).forEach((sk, values) -> out.add(new Numbers(sk, Map.copyOf(values))));
        return out;
    }
}
