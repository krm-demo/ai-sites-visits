package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        store.sites.add(new Site("krm-demo.org", Set.of(SITE), ZoneId.of("America/New_York"), 2, 3600));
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

    @Test
    void totalsAreExactAndFinishedDaysAreCountedOnce() {
        views("2026-12-31", "/", 3);
        views("2026-12-30", "/", 5);
        views("2026-12-20", "/", 7);
        views("2026-10-10", "/", 11);
        var r = get("/totals");
        assertEquals(200, r.status(), r.body());
        assertEquals("{\"site\":\"krm-demo.org\",\"zone\":\"America/New_York\",\"today\":\"2026-12-31\",\"since\":\"2026-10-10\","
            + "\"views\":{\"today\":3,\"days7\":8,\"days30\":15,\"all\":26}}", r.body());
        assertEquals("public, max-age=120", r.headers().get("cache-control"));
        assertEquals(92, store.rowReads);

        views("2026-12-31", "/", 1);
        views("2026-12-30", "/", 1);   // a view that came around midnight
        store.rowReads = 0;
        assertTrue(get("/totals").body().contains("\"today\":4,\"days7\":10,\"days30\":17,\"all\":28"));
        assertEquals(2, store.rowReads, "only today and yesterday");

        now.set(now.get().plus(Duration.ofDays(120)));
        assertTrue(get("/totals").body().contains("\"days30\":0,\"all\":28"), "older days stay in the total");
    }

    @Test
    void totalsOfANewSite() {
        assertTrue(get("/totals").body().contains("\"since\":null,\"views\":{\"today\":0,\"days7\":0,\"days30\":0,\"all\":0}"));
        assertEquals(400, get("/totals", "days", "7").status());
    }

    @Test
    void summaryAddsUpTheRows() {
        views("2026-12-31", "/fft.ru.html", 2);
        views("2026-12-30", "/", 3);
        store.increment("krm-demo.org#2026-12-30", "-|-|-|mobile|iOS|Safari|ru|v2", null, null);
        String all = get("/summary", "days", "7").body();
        assertTrue(all.contains("\"total\":6,\"by_day\":{\"2026-12-25\":0,"), all);
        assertTrue(all.contains("\"2026-12-30\":4,\"2026-12-31\":2}"), all);
        assertTrue(all.contains("\"countries\":1,\"cities\":1,\"page\":[[\"/\",3],[\"/fft.ru.html\",2],[\"-\",1]]"), all);
        assertTrue(all.contains("{\"city\":\"Ames\",\"region\":\"Iowa\",\"country\":\"US\",\"n\":5,\"lat\":42.0,\"lon\":-93.6}"), all);
        assertTrue(all.contains("\"browser\":[[\"Chrome\",5],[\"Safari\",1]]"), all);

        String one = get("/summary", "days", "7", "page", "/fft.ru.html").body();
        assertTrue(one.contains("\"only\":\"/fft.ru.html\",\"total\":2,"), one);
        assertTrue(one.contains("\"page\":[[\"/\",3],[\"/fft.ru.html\",2],[\"-\",1]]"), "the list of pages stays whole: " + one);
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
        String body = get("/reading", "days", "7").body();
        assertTrue(body.contains("\"counted\":\"2026-12-31T17:00:00Z\",\"refresh\":3600,\"least\":2,"), body);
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
    void everybodyGetsTheKeptAnswerForAnHour() {
        read("0::10", "0::10");
        read("0::10", "0::10");
        String first = get("/reading").body();
        read("0::10", "0::10");
        now.set(now.get().plusSeconds(3599));
        store.numberReads = 0;
        assertEquals(first, get("/reading").body());
        for (String[] trick : new String[][] {{"days", "29"}, {"fresh", "1"}, {"days", "30", "x", "1"}}) {
            assertEquals(400, get("/reading", trick).status());
        }
        assertEquals(0, store.numberReads, "nobody can force a new count");
        assertTrue(api.freshReading("krm-demo.org", 30).contains("\"opens\":3"), "the owner's numbers are of this moment");
        now.set(now.get().plusSeconds(1));
        String next = get("/reading").body();
        assertTrue(next.contains("\"opens\":3") && next.contains("\"counted\":\"2026-12-31T18:00:00Z\""), next);
    }

    @Test
    void whileOneCountsTheOthersGetTheOldAnswer() {
        read("0::10", "0::10");
        String first = get("/reading").body();
        now.set(now.get().plusSeconds(3600));
        var kept = store.kept("krm-demo.org#kept", "reading|30");
        assertTrue(store.claim("krm-demo.org#kept", "reading|30", kept.claimed(), now.get().getEpochSecond()));
        assertFalse(store.claim("krm-demo.org#kept", "reading|30", kept.claimed(), now.get().getEpochSecond()));
        assertEquals(first, get("/reading").body());
    }

    @Test
    void linksFollowed() {
        read("0::10", "0::10");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "/steiner3d.html");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "/steiner3d.html");
        get("/read", "p", "/fft.ru.html", "l", "ru", "g", "github.com");
        String body = get("/reading").body();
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
