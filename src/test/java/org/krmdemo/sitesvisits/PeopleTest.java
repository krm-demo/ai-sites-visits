package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Different visitors, robots and programs. */
class PeopleTest {

    MemoryStore store;
    AtomicReference<Instant> now;
    VisitsApi api;

    @BeforeEach
    void setUp() {
        store = new MemoryStore();
        store.sites.add(new Site("krm-demo.org", Set.of("https://krm-demo.org"), ZoneId.of("America/New_York")));
        now = new AtomicReference<>(Instant.parse("2026-12-30T17:00:00Z"));
        api = new VisitsApi(store, now::get);
    }

    void hit(String address, String... more) {
        Map<String, String> h = new HashMap<>(Map.of("origin", "https://krm-demo.org", "user-agent", VisitsApiTest.CHROME_MAC,
            "x-forwarded-for", address));
        for (int i = 0; i < more.length; i += 2) {
            h.put(more[i], more[i + 1]);
        }
        assertEquals(204, api.handle("GET", "/hit", h, Map.of("p", "/")).status());
    }

    String totals() {
        return api.ready("krm-demo.org").get("totals.json").replaceFirst("^.*\"views\":", "");
    }

    @Test
    void thePagesOfOneVisitorAreOneVisitADay() {
        hit("192.0.2.7");
        hit("192.0.2.7");
        hit("192.0.2.8");
        hit("192.0.2.8", "user-agent", "Mozilla/5.0 (iPhone) Safari/1");
        assertEquals("{\"today\":4,\"days7\":4,\"days30\":4,\"all\":4},"
            + "\"visitors\":{\"today\":3,\"days7\":3,\"days30\":3,\"since\":\"2026-12-30\"}}", totals());
        assertEquals(3, store.raises, "a visitor already known needs no write");
        now.set(Instant.parse("2026-12-31T17:00:00Z"));
        hit("192.0.2.7");
        assertEquals("{\"today\":1,\"days7\":5,\"days30\":5,\"all\":5},"
            + "\"visitors\":{\"today\":1,\"days7\":4,\"days30\":4,\"since\":\"2026-12-30\"}}", totals());
    }

    @Test
    void twoLambdasShareTheRandomNumberOfTheDay() {
        hit("192.0.2.7");
        api = new VisitsApi(store, now::get);
        hit("192.0.2.7");
        assertTrue(totals().contains("\"visitors\":{\"today\":1,"), totals());
        String before = store.randoms.get("krm-demo.org#random")[1];
        now.set(Instant.parse("2026-12-31T17:00:00Z"));
        hit("192.0.2.7");
        assertNotEquals(before, store.randoms.get("krm-demo.org#random")[1], "the number of the day before is gone");
    }

    @Test
    void nothingOfTheAddressIsKept() {
        hit("192.0.2.7");
        assertTrue(!store.numbers.toString().contains("192") && !store.counters.toString().contains("192"));
        assertEquals(1, store.numbers.get("krm-demo.org#people").get("2026-12-30").size());
    }

    @Test
    void robotsAndProgramsAreCountedApart() {
        hit("192.0.2.7");
        hit("192.0.2.9", "user-agent", "Mozilla/5.0 (compatible; Googlebot/2.1)");
        hit("192.0.2.10", "cloudfront-viewer-asn", "16509");
        hit("192.0.2.11", "cloudfront-viewer-asn", "7922");
        String summary = api.ready("krm-demo.org").get("summary-7.json");
        assertTrue(summary.contains("\"total\":2,\"by_day\""), summary);
        assertTrue(summary.endsWith("\"visitors\":{\"total\":2,\"since\":\"2026-12-30\",\"by_day\":{\"2026-12-30\":2}},\"robots\":1,\"programs\":1}"), summary);
    }

    @Test
    void theEstimateIsCloseEnough() {
        for (int n : new int[]{0, 1, 10, 100, 1_000, 5_000, 100_000}) {
            Map<String, Long> registers = new HashMap<>();
            for (int i = 0; i < n; i++) {
                People.Mark m = People.mark("day|" + i);
                registers.merge(People.register(m.register()), m.zeros(), Math::max);
            }
            assertEquals(n, People.estimate(registers), n * 0.12 + 0.5);
        }
    }

    @Test
    void addresses() {
        assertEquals("c0000207", People.network("192.0.2.7"));
        assertEquals(People.network("2001:db8:1:2:aaaa::1"), People.network("2001:db8:1:2:bbbb:cccc::2"));
        assertNotEquals(People.network("2001:db8:1:2::1"), People.network("2001:db8:1:3::1"));
        for (String none : new String[]{"", "unknown", "krm-demo.org", "999.1.1.1"}) {
            assertNull(People.network(none), none);
        }
    }
}
