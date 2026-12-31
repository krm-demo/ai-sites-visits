package org.krmdemo.sitesvisits;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How long each section of a page was on the screen, as sums only: no reader, place or device is kept with them.
 *
 * <p>One item per day, page, language and list of sections holds these numbers ({@code i} is the number of a section):
 * <ul>
 *   <li>{@code o} opened pages with a reader; {@code t} seconds of all of them; {@code b<k>} how many of them fell into
 *       bucket {@code k} of {@link #BOUNDS};</li>
 *   <li>{@code r<i>} readers who reached section {@code i}; {@code s<i>} its seconds; {@code b<i>_<k>} its buckets.</li>
 * </ul>
 * A page tells its times when it is hidden or closed, and again when it is hidden the next time; then it says what it had
 * told before, and the reader moves from the old bucket to the new one.
 */
final class Reading {

    /** Upper ends of the buckets, seconds. The last one is also the most that one opened page counts. */
    static final int[] BOUNDS = {3, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600, 1200, 3600};

    /** The most that one section counts for one opened page, seconds. */
    static final int MOST_PER_SECTION = 600;

    static final int MOST_SECTIONS = 60;
    static final int MOST_PAGES = 300;

    private static final Pattern KEY = Pattern.compile("[0-9a-f]{8}");
    /** {@code 3::12}: section 3, reached for the first time, 12 seconds; {@code 3:12:20}: 12 were told, now 20. */
    private static final Pattern PART = Pattern.compile("(\\d{1,2}):(\\d{0,4}):(\\d{1,4})");

    /** A page of the site, a host name, or the word {@code mailto}. */
    private static final Pattern TARGET = Pattern.compile("/[\\w./-]{0,99}|[a-z0-9.-]{1,60}");
    private static final String GO = "go";
    static final int MOST_LINKS = 30;

    private Reading() {
    }

    /** The sort key of a link followed from a page, or null when it is none. */
    static String linkKey(String page, String lang, String target) {
        String p = Visitor.page(page);
        String t = Visitor.clean(target, 100);
        if (p.equals("-") || t.equals("-") || !TARGET.matcher(t).matches()) {
            return null;
        }
        return String.join(Visitor.SEP, p, Visitor.clean(lang, 5), GO, t);
    }

    /** The sort key of the page's item, or null when the list of sections has no proper key. */
    static String sortKey(String page, String lang, String key) {
        String p = Visitor.page(page);
        if (key == null || !KEY.matcher(key).matches() || p.equals("-")) {
            return null;
        }
        return String.join(Visitor.SEP, p, Visitor.clean(lang, 5), key);
    }

    /**
     * What a beacon adds to the item.
     *
     * @param time     {@code 0::95}, the time of the whole page, in the form of a section
     * @param sections {@code 0::12,3:4:20}
     * @return empty when the beacon makes no sense
     */
    static Map<String, Long> numbers(String time, String sections) {
        Map<String, Long> add = new TreeMap<>();
        Matcher whole = PART.matcher(time == null ? "" : time);
        if (!whole.matches() || !part(add, whole, "", "o", "t", BOUNDS[BOUNDS.length - 1])) {
            return Map.of();
        }
        if (sections != null && !sections.isEmpty()) {
            String[] parts = sections.split(",", -1);
            if (parts.length > MOST_SECTIONS) {
                return Map.of();
            }
            for (String s : parts) {
                Matcher m = PART.matcher(s);
                if (!m.matches() || Integer.parseInt(m.group(1)) >= MOST_SECTIONS) {
                    return Map.of();
                }
                String i = Integer.toString(Integer.parseInt(m.group(1)));
                if (!part(add, m, i + "_", "r" + i, "s" + i, MOST_PER_SECTION)) {
                    return Map.of();
                }
            }
        }
        add.values().removeIf(n -> n == 0);
        return add;
    }

    private static boolean part(Map<String, Long> add, Matcher m, String prefix, String count, String seconds, int most) {
        int now = Math.min(most, Integer.parseInt(m.group(3)));
        if (m.group(2).isEmpty()) {
            add.merge(count, 1L, Long::sum);
            add.merge(seconds, (long) now, Long::sum);
        } else {
            int before = Math.min(most, Integer.parseInt(m.group(2)));
            if (before > now) {
                return false;
            }
            add.merge(seconds, (long) now - before, Long::sum);
            add.merge("b" + prefix + bucket(before), -1L, Long::sum);
        }
        add.merge("b" + prefix + bucket(now), 1L, Long::sum);
        return true;
    }

    static int bucket(int seconds) {
        int k = 0;
        while (k < BOUNDS.length - 1 && seconds > BOUNDS[k]) {
            k++;
        }
        return k;
    }

    /** The median of the buckets {@code <prefix>0}, {@code <prefix>1}, ... in seconds, straight between their ends. */
    static long median(Map<String, Long> n, String prefix) {
        long all = 0;
        long[] in = new long[BOUNDS.length];
        for (int k = 0; k < in.length; k++) {
            in[k] = Math.max(0, n.getOrDefault(prefix + k, 0L));
            all += in[k];
        }
        double half = all / 2.0;
        double below = 0;
        for (int k = 0; k < in.length; k++) {
            if (in[k] > 0 && below + in[k] >= half) {
                double from = k == 0 ? 0 : BOUNDS[k - 1];
                return Math.round(from + (BOUNDS[k] - from) * (half - below) / in[k]);
            }
            below += in[k];
        }
        return 0;
    }

    /** The items of many days as the pages of the report, the most read first. */
    static List<Object> pages(List<List<VisitsStore.Numbers>> days, int least) {
        Map<String, Map<String, Long>> perPage = new HashMap<>();
        Map<String, Map<String, Long>> links = new HashMap<>();
        for (List<VisitsStore.Numbers> day : days) {
            for (VisitsStore.Numbers item : day) {
                String[] part = item.sortKey().split("\\|", -1);
                if (part.length == 4 && part[2].equals(GO)) {
                    links.computeIfAbsent(part[0] + Visitor.SEP + part[1], x -> new HashMap<>())
                        .merge(part[3], item.values().getOrDefault("n", 0L), Long::sum);
                    continue;
                }
                Map<String, Long> sum = perPage.computeIfAbsent(item.sortKey(), k -> new HashMap<>());
                item.values().forEach((name, n) -> sum.merge(name, n, Long::sum));
            }
        }
        List<Object> out = new ArrayList<>();
        perPage.entrySet().stream()
            .sorted(Comparator.comparingLong((Map.Entry<String, Map<String, Long>> e) -> -e.getValue().getOrDefault("o", 0L))
                .thenComparing(Map.Entry::getKey))
            .limit(MOST_PAGES)
            .forEach(e -> out.add(page(e.getKey(), e.getValue(), least, links)));
        return out;
    }

    private static Map<String, Object> page(String sortKey, Map<String, Long> n, int least, Map<String, Map<String, Long>> links) {
        String[] key = sortKey.split("\\|", -1);
        long opens = Math.max(0, n.getOrDefault("o", 0L));
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("page", key[0]);
        page.put("lang", key[1]);
        page.put("key", key[2]);
        page.put("opens", opens);
        page.put("median", opens < least ? null : median(n, "b"));
        List<Object> sections = new ArrayList<>();
        for (int i = 0; i < MOST_SECTIONS; i++) {
            long reached = Math.max(0, n.getOrDefault("r" + i, 0L));
            if (reached == 0) {
                continue;
            }
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("i", i);
            section.put("reached", reached < least ? null : reached);
            section.put("median", reached < least ? null : median(n, "b" + i + "_"));
            sections.add(section);
        }
        page.put("sections", sections);
        Map<String, Long> followed = links.get(key[0] + Visitor.SEP + key[1]);
        if (followed != null) {
            page.put("links", followed.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(MOST_LINKS).map(e -> List.<Object>of(e.getKey(), e.getValue())).toList());
        }
        return page;
    }
}
