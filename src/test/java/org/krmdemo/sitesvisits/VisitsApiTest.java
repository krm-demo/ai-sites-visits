package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VisitsApiTest {

    static final String CHROME_MAC = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/131.0 Safari/537.36";

    MemoryStore store;
    AtomicReference<Instant> now;
    VisitsApi api;

    @BeforeEach
    void setUp() {
        store = new MemoryStore();
        store.sites.add(new Site("krm-demo.org", Set.of("https://krm-demo.org"), ZoneId.of("America/New_York")));
        store.sites.add(new Site("facade-service-pro.com",
            Set.of("https://facade-service-pro.com", "https://www.facade-service-pro.com"), ZoneId.of("Europe/Madrid")));
        // 2026-12-03 23:30 UTC is already 00:30 on the 4th in Madrid, but still 18:30 on the 3rd in New York.
        now = new AtomicReference<>(Instant.parse("2026-12-03T23:30:00Z"));
        api = new VisitsApi(store, now::get);
    }

    Map<String, String> browser(String origin) {
        Map<String, String> h = new HashMap<>();
        h.put("origin", origin);
        h.put("user-agent", CHROME_MAC);
        h.put("cloudfront-viewer-country", "ES");
        h.put("cloudfront-viewer-country-region-name", "Madrid");
        h.put("cloudfront-viewer-city", "Madrid");
        h.put("cloudfront-viewer-latitude", "40.41678");
        h.put("cloudfront-viewer-longitude", "-3.70379");
        return h;
    }

    @Test
    void hitCountsForTheSiteOfTheOriginInItsOwnTimeZone() {
        var r = api.handle("GET", "/hit", browser("https://www.facade-service-pro.com"), Map.of("l", "es", "v", "2026-12-03 08:10", "p", "/es/index.html"));
        assertEquals(204, r.status());
        assertEquals("https://www.facade-service-pro.com", r.headers().get("access-control-allow-origin"));
        var row = store.rows("facade-service-pro.com#2026-12-04").get(0);
        assertEquals("ES|Madrid|Madrid|desktop|macOS|Chrome|es|2026-12-03 08:10|/es/", row.sortKey());
        assertEquals(1, row.n());
        assertEquals(40.417, row.lat());

        api.handle("GET", "/api/hit", browser("https://krm-demo.org"), Map.of("l", "en"));
        assertEquals(1, store.rows("krm-demo.org#2026-12-03").size());
    }

    @Test
    void theQueryCannotChooseTheSite() {
        api.handle("GET", "/hit", browser("https://krm-demo.github.io"), Map.of("site", "krm-demo.org"));
        assertTrue(store.counters.isEmpty(), "previews and foreign origins are not counted");
    }

    @Test
    void robotsAreNotCounted() {
        Map<String, String> h = browser("https://krm-demo.org");
        h.put("user-agent", "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)");
        assertEquals(204, api.handle("GET", "/hit", h, Map.of()).status());
        h.remove("user-agent");
        api.handle("GET", "/hit", h, Map.of());
        assertTrue(store.counters.isEmpty());
    }

    @Test
    void statsReturnsTheRowsOfTheAskingSite() {
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru", "v", "v0.4.0.7", "p", "/fft.ru.html"));
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru", "v", "v0.4.0.7", "p", "/fft.ru.html"));
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru"));
        api.handle("GET", "/hit", browser("https://facade-service-pro.com"), Map.of("l", "es"));

        var r = api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.org"), Map.of("days", "7"));
        assertEquals(200, r.status());
        assertTrue(r.body().startsWith("{\"site\":\"krm-demo.org\",\"zone\":\"America/New_York\",\"today\":\"2026-12-03\",\"days\":7"),
            r.body());
        assertTrue(r.body().contains("\"lang\":\"ru\",\"version\":\"v0.4.0.7\",\"page\":\"/fft.ru.html\",\"n\":2,\"lat\":40.417,\"lon\":-3.704"), r.body());
        assertTrue(r.body().contains("\"lang\":\"ru\",\"version\":\"-\",\"page\":\"-\",\"n\":1"), "page views without a version");
        assertFalse(r.body().contains("\"lang\":\"es\""), "no rows of the other site");
    }

    @Test
    void statsCanBeReadByHandWithASiteParameter() {
        var r = api.handle("GET", "/stats", Map.of(), Map.of("site", "facade-service-pro.com"));
        assertEquals(200, r.status());
        assertNull(r.headers().get("access-control-allow-origin"));
        assertEquals(404, api.handle("GET", "/stats", Map.of(), Map.of("site", "nope.example")).status());
    }

    @Test
    void daysMustBeInRange() {
        assertEquals(30, VisitsApi.days(null));
        assertEquals(1, VisitsApi.days("1"));
        assertEquals(92, VisitsApi.days(" 92 "));
        for (String bad : new String[] {"0", "93", "1000", "-1", "x", "", "7.5"}) {
            var r = api.handle("GET", "/stats", Map.of(), Map.of("site", "krm-demo.org", "days", bad));
            assertEquals(400, r.status(), bad);
            assertTrue(r.body().startsWith("{\"error\":\"days must be a whole number from 1 to 92"), r.body());
            assertTrue(r.body().endsWith(",\"help\":\"/help\"}"), r.body());
        }
    }

    @Test
    void statsRefusesUnknownParametersAndUnclearSites() {
        var r = api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.org"), Map.of("day", "7", "x", "1"));
        assertEquals(400, r.status());
        assertTrue(r.body().contains("unknown parameter(s): day, x"), r.body());
        assertEquals("https://krm-demo.org", r.headers().get("access-control-allow-origin"), "the page can read the error");

        r = api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.org"), Map.of("site", "facade-service-pro.com"));
        assertEquals(400, r.status(), "the query cannot read another site's numbers either");
        assertEquals(200, api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.org"),
            Map.of("site", "krm-demo.org")).status());

        r = api.handle("GET", "/stats", Map.of(), Map.of());
        assertEquals(400, r.status());
        assertTrue(r.body().contains("?site=SITE_ID"), r.body());

        r = api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.github.io"), Map.of());
        assertEquals(404, r.status());
        assertTrue(r.body().contains("origin not registered: https://krm-demo.github.io"), r.body());
    }

    @Test
    void hitNeverFailsOnParameters() {
        var r = api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("zzz", "1", "l", "x".repeat(500)));
        assertEquals(204, r.status());
    }

    @Test
    void helpDescribesTheApi() {
        for (String path : new String[] {"/help", "/", "/api/help", "/api"}) {
            var r = api.handle("GET", path, Map.of(), Map.of());
            assertEquals(200, r.status(), path);
            assertTrue(r.body().contains("\"path\":\"GET /stats\""), r.body());
            assertTrue(r.body().contains("\"days\":\"1-92, default 30\""), r.body());
            assertTrue(r.body().contains("\"403\":\"a method other than GET, HEAD, OPTIONS: refused by CloudFront"), r.body());
            assertFalse(r.body().contains("405"), "405 never reaches callers behind CloudFront");
        }
    }

    @Test
    void beaconHealthAndUnknownPaths() {
        assertTrue(api.handle("GET", "/visits.js", Map.of(), Map.of()).body().contains("/hit?l="));
        assertEquals("ok", api.handle("GET", "/health", Map.of(), Map.of("cache", "bust")).body());
        var r = api.handle("GET", "/nothing", Map.of(), Map.of());
        assertEquals(404, r.status());
        assertEquals("{\"error\":\"not found: /nothing\",\"help\":\"/help\"}", r.body());
        r = api.handle("POST", "/hit", Map.of(), Map.of());
        assertEquals(405, r.status());
        assertEquals("GET, HEAD, OPTIONS", r.headers().get("allow"));
    }

    @Test
    void failuresAnswerJson500() {
        VisitsStore broken = new VisitsStore() {
            @Override
            public List<Site> sites() {
                return store.sites();
            }

            @Override
            public void increment(String pk, String sk, Double lat, Double lon) {
                store.increment(pk, sk, lat, lon);
            }

            @Override
            public List<Row> rows(String pk) {
                throw new IllegalStateException("DynamoDB is down");
            }
        };
        var r = new VisitsApi(broken, now::get).handle("GET", "/stats", Map.of(), Map.of("site", "krm-demo.org"));
        assertEquals(500, r.status());
        assertEquals("{\"error\":\"internal error\",\"help\":\"/help\"}", r.body());
    }

    @Test
    void registryIsCachedForAFewMinutes() {
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of());
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of());
        assertEquals(1, store.siteReads);
        now.set(now.get().plus(SiteRegistry.TTL).plusSeconds(1));
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of());
        assertEquals(2, store.siteReads);
    }
}
