package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        var r = api.handle("GET", "/hit", browser("https://www.facade-service-pro.com"), Map.of("l", "es", "v", "2026-12-03 08:10"));
        assertEquals(204, r.status());
        assertEquals("https://www.facade-service-pro.com", r.headers().get("access-control-allow-origin"));
        var row = store.rows("facade-service-pro.com#2026-12-04").get(0);
        assertEquals("ES|Madrid|Madrid|desktop|macOS|Chrome|es|2026-12-03 08:10", row.sortKey());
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
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru", "v", "v0.4.0.7"));
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru", "v", "v0.4.0.7"));
        api.handle("GET", "/hit", browser("https://krm-demo.org"), Map.of("l", "ru"));
        api.handle("GET", "/hit", browser("https://facade-service-pro.com"), Map.of("l", "es"));

        var r = api.handle("GET", "/stats", Map.of("origin", "https://krm-demo.org"), Map.of("days", "7"));
        assertEquals(200, r.status());
        assertTrue(r.body().startsWith("{\"site\":\"krm-demo.org\",\"zone\":\"America/New_York\",\"today\":\"2026-12-03\",\"days\":7"),
            r.body());
        assertTrue(r.body().contains("\"lang\":\"ru\",\"version\":\"v0.4.0.7\",\"n\":2,\"lat\":40.417,\"lon\":-3.704"), r.body());
        assertTrue(r.body().contains("\"lang\":\"ru\",\"version\":\"-\",\"n\":1"), "page views without a version");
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
    void daysAreLimited() {
        assertEquals(1, VisitsApi.days("0"));
        assertEquals(92, VisitsApi.days("1000"));
        assertEquals(30, VisitsApi.days("x"));
        assertEquals(30, VisitsApi.days(null));
    }

    @Test
    void beaconHealthAndUnknownPaths() {
        assertTrue(api.handle("GET", "/visits.js", Map.of(), Map.of()).body().contains("/hit?l="));
        assertEquals("ok", api.handle("GET", "/health", Map.of(), Map.of()).body());
        assertEquals(404, api.handle("GET", "/nothing", Map.of(), Map.of()).status());
        assertEquals(405, api.handle("POST", "/hit", Map.of(), Map.of()).status());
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
