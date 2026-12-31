package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The ready totals, the summary for the stats page and the reading times. */
class TotalsAndReadingTest {

    static final String SITE = "https://krm-demo.org";
    static final String KEY = "0a1b2c3d";

    MemoryStore store;
    AtomicReference<Instant> now;
    VisitsApi api;

    @BeforeEach
    void setUp() {
        store = new MemoryStore();
        store.sites.add(new Site("krm-demo.org", Set.of(SITE), ZoneId.of("America/New_York"), 2));
        now = new AtomicReference<>(Instant.parse("2026-12-31T17:00:00Z"));
        api = new VisitsApi(store, now::get);
    }

    void views(String day, String page, int n) {
        for (int i = 0; i < n; i++) {
            store.increment("krm-demo.org#" + day, "US|Iowa|Ames|desktop|macOS|Chrome|en|v1|" + page, 42.0, -93.6);
        }
    }

    VisitsApi.Response get(String path, String... query) {
        Map<String, String> q = new HashMap<>();
        for (int i = 0; i < query.length; i += 2) {
            q.put(query[i], query[i + 1]);
        }
        return api.handle("GET", path, Map.of("origin", SITE, "user-agent", VisitsApiTest.CHROME_MAC), q);
    }

    String file(String name) {
        return api.ready("krm-demo.org").get(name);
    }

    @Test
    void totalsAreExactAndFinishedDaysAreCountedOnce() {
        views("2026-12-31", "/", 3);
        views("2026-12-30", "/", 5);
        views("2026-12-20", "/", 7);
        views("2026-10-10", "/", 11);
        assertEquals("{\"site\":\"krm-demo.org\",\"zone\":\"America/New_York\",\"today\":\"2026-12-31\","
            + "\"counted\":\"2026-12-31T17:00:00Z\",\"since\":\"2026-10-10\","
            + "\"views\":{\"today\":3,\"days7\":8,\"days30\":15,\"all\":26},"
            + "\"visitors\":{\"today\":0,\"days7\":0,\"days30\":0,\"since\":null}}", file("totals.json"));
        views("2026-12-31", "/", 1);
        views("2026-12-30", "/", 1);   // a view that came around midnight
        store.rowReads = 0;
        assertTrue(file("totals.json").contains("\"today\":4,\"days7\":10,\"days30\":17,\"all\":28"));
        assertEquals(4, store.rowReads, "today and yesterday, for the totals and for the summaries");

        now.set(now.get().plus(Duration.ofDays(120)));
        assertTrue(file("totals.json").contains("\"days30\":0,\"all\":28"), "older days stay in the total");
    }

    @Test
    void aNewSiteHasFilesToo() {
        var files = api.ready("krm-demo.org");
        assertEquals(Set.of("totals.json", "summary-7.json", "summary-30.json", "summary-92.json", "pages-7.json", "pages-30.json",
            "pages-92.json", "reading-7.json", "reading-30.json", "reading-92.json"), files.keySet());
        assertTrue(files.get("totals.json").contains("\"since\":null,\"views\":{\"today\":0,\"days7\":0,\"days30\":0,\"all\":0}"));
    }

    @Test
    void noRequestCountsAnything() {
        for (String path : new String[] {"/totals", "/summary", "/reading", "/ready/krm-demo.org/totals.json"}) {
            assertEquals(404, get(path).status(), path);
        }
        assertEquals(0, store.rowReads + store.numberReads);
    }

    @Test
    void summaryAddsUpTheRows() {
        views("2026-12-31", "/fft.ru.html", 2);
        views("2026-12-30", "/", 3);
        store.increment("krm-demo.org#2026-12-30", "-|-|-|mobile|iOS|Safari|ru|v2", null, null);
        String all = file("summary-7.json");
        assertTrue(all.contains("\"total\":6,\"by_day\":{\"2026-12-25\":0,"), all);
        assertTrue(all.contains("\"2026-12-30\":4,\"2026-12-31\":2}"), all);
        assertTrue(all.contains("\"countries\":1,\"cities\":1,\"page\":[[\"/\",3],[\"/fft.ru.html\",2],[\"-\",1]]"), all);
        assertTrue(all.contains("{\"city\":\"Ames\",\"region\":\"Iowa\",\"country\":\"US\",\"n\":5,\"lat\":42.0,\"lon\":-93.6}"), all);
        assertTrue(all.contains("\"browser\":[[\"Chrome\",5],[\"Safari\",1]]"), all);

        String apart = file("pages-7.json");
        String one = apart.substring(apart.indexOf("\"/fft.ru.html\":{"));
        assertTrue(one.startsWith("\"/fft.ru.html\":{\"total\":2,\"by_day\":{\"2026-12-25\":0,"), one);
        assertTrue(one.contains("\"browser\":[[\"Chrome\",2]]"), one);
    }

    @Test
    void statsNeverOutgrowsLambda() {
        for (int i = 0; i < VisitsApi.MAX_ROWS + 5; i++) {
            store.increment("krm-demo.org#2026-12-31", "US|-|" + i + "|desktop|macOS|Chrome|en|v1|/", null, null);
        }
        String body = get("/stats", "days", "1").body();
        assertTrue(body.contains("\"all_rows\":" + (VisitsApi.MAX_ROWS + 5)));
        assertTrue(body.length() < 6_000_000, "" + body.length());
    }

    void read(String time, String sections) {
        assertEquals(204, get("/read", "p", "/fft.ru.html", "l", "ru", "k", KEY, "t", time, "s", sections).status());
    }

    @Test
    void readingTimesPerSection() {
        read("0::100", "0::20,1::80");
        read("0::40", "0::40");
        read("0::4", "0::4");
        String body = file("reading-7.json");
        assertTrue(body.contains("\"counted\":\"2026-12-31T17:00:00Z\",\"days\":7,\"least\":2,"), body);
        assertTrue(body.contains("\"page\":\"/fft.ru.html\",\"lang\":\"ru\",\"key\":\"0a1b2c3d\",\"opens\":3,"), body);
        assertTrue(body.contains("{\"i\":0,\"reached\":3,\"median\":18}"), body);
        assertTrue(body.contains("{\"i\":1,\"reached\":null,\"median\":null}"), "one reader is not shown: " + body);
    }

    @Test
    void aReaderWhoComesBackIsCountedOnce() {
        read("0::10", "0::10");
        read("0:10:50", "0:10:12,2::38");
        var item = store.numbers.get("krm-demo.org#reading#2026-12-31").get("/fft.ru.html|ru|" + KEY);
        assertEquals(1, item.get("o"));
        assertEquals(50, item.get("t"));
        assertEquals(1, item.get("r0"));
        assertEquals(12, item.get("s0"));
        assertEquals(0, item.get("b0_" + Reading.bucket(10)));
        assertEquals(1, item.get("b0_" + Reading.bucket(12)));
        assertEquals(38, item.get("s2"));
    }

    @Test
    void nonsenseIsNotCounted() {
        for (String[] bad : new String[][] {{null, "0::1"}, {"0::x", ""}, {"0::5", "0:9:3"}, {"0::5", "77::3"}, {"0::5", "a"},
            {"0::5", "0::1,".repeat(61) + "0::1"}}) {
            Map<String, String> q = new HashMap<>(Map.of("p", "/a.html", "k", KEY));
            if (bad[0] != null) {
                q.put("t", bad[0]);
            }
            q.put("s", bad[1]);
            assertEquals(204, api.handle("GET", "/read", Map.of("origin", SITE, "user-agent", VisitsApiTest.CHROME_MAC), q).status());
        }
        get("/read", "p", "/a.html", "k", "zz", "t", "0::5");
        get("/read", "p", "/a.html", "g", "javascript:alert(1)");
        api.handle("GET", "/read", Map.of("origin", "https://elsewhere.example", "user-agent", VisitsApiTest.CHROME_MAC),
            Map.of("p", "/a.html", "k", KEY, "t", "0::5"));
        api.handle("GET", "/read", Map.of("origin", SITE, "user-agent", "SomeBot/1"), Map.of("p", "/a.html", "k", KEY, "t", "0::5"));
        assertTrue(store.numbers.isEmpty(), store.numbers.toString());
        read("0::999", "1::9999");
        var item = store.numbers.get("krm-demo.org#reading#2026-12-31").get("/fft.ru.html|ru|" + KEY);
        assertEquals(Reading.MOST_PER_SECTION, item.get("s1"));
    }

    @Test
    void theOwnerSeesEveryNumber() {
        read("0::10", "0::10");
        assertTrue(file("reading-30.json").contains("\"opens\":1,\"median\":null"));
        assertTrue(api.freshReading("krm-demo.org").get("reading-30.json").contains("\"least\":1,\"pages\":[{\"page\":\"/fft.ru.html\",\"lang\":\"ru\","
            + "\"key\":\"0a1b2c3d\",\"opens\":1,\"median\":8,"));
    }

    @Test
    void finishedDaysAreReadOnce() {
        read("0::10", "0::10");
        now.set(now.get().plus(Duration.ofDays(3)));
        String first = file("reading-7.json");
        store.numberReads = 0;
        assertEquals(first, file("reading-7.json"));
        assertEquals(5, store.numberReads, "today, yesterday, the list of totals, the visitors and the programs");
    }

    @Test
    void linksFollowed() {
        read("0::10", "0::10");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "/steiner3d.html");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "/steiner3d.html");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "github.com");
        String body = file("reading-30.json");
        assertTrue(body.contains("\"links\":[[\"/steiner3d.html\",2],[\"github.com\",1]]"), body);
    }

    @Test
    void median() {
        assertEquals(0, Reading.median(Map.of(), "b"));
        assertEquals(Reading.BOUNDS.length - 1, Reading.bucket(100_000));
        assertEquals(0, Reading.bucket(3));
        assertEquals(1, Reading.bucket(4));
        assertEquals(53, Reading.median(Map.of("b7", 10L), "b"), "in the middle of 45..60");
    }

    @Test
    void theReadingBeaconIsServed() {
        var r = get("/reading.js");
        assertEquals("text/javascript; charset=utf-8", r.headers().get("content-type"));
        assertTrue(r.body().contains("globalPrivacyControl"));
    }
}
