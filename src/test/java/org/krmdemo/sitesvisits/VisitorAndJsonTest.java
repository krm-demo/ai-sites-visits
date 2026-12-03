package org.krmdemo.sitesvisits;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class VisitorAndJsonTest {

    @Test
    void browsersAndSystems() {
        assertEquals("Edge", Visitor.of(Map.of("user-agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0 Safari/537.36 Edg/131.0"), null, null, null).browser());
        Visitor iphone = Visitor.of(Map.of("user-agent",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) Version/18.1 Mobile Safari/604.1",
            "cloudfront-is-mobile-viewer", "true"), "uk", null, "/fft.ru.html?utm=x");
        assertEquals("iOS|Safari|mobile|uk", iphone.os() + "|" + iphone.browser() + "|" + iphone.device() + "|" + iphone.lang());
        assertEquals("/fft.ru.html", iphone.page());
        assertEquals("Android", Visitor.of(Map.of("user-agent", "Mozilla/5.0 (Linux; Android 15) Chrome/131"), null, null, null).os());
    }

    @Test
    void robots() {
        assertTrue(Visitor.isBot(null));
        assertTrue(Visitor.isBot("curl/8.7.1"));
        assertTrue(Visitor.isBot("TelegramBot (like TwitterBot)"));
        assertFalse(Visitor.isBot(VisitsApiTest.CHROME_MAC));
    }

    @Test
    void cleaningKeepsTheKeyIntact() {
        assertEquals("S o Paulo", Visitor.clean("S|o Paulo", 60));
        assertEquals("São Paulo", Visitor.clean("S%C3%A3o%20Paulo", 60));
        assertEquals("-", Visitor.clean("  ", 60));
        assertEquals("abcde", Visitor.clean("abcdefgh", 5));
        // Rows written before versions were counted have seven parts: their version reads as "-".
        assertArrayEquals(new String[]{"UA", "-", "Kharkiv", "-", "-", "-", "-", "-", "-"}, Visitor.parts("UA||Kharkiv"));
        assertEquals("-", Visitor.parts("UA|Kharkiv|Kharkiv|mobile|iOS|Safari|uk")[7]);
        assertEquals("-", Visitor.parts("UA|Kharkiv|Kharkiv|mobile|iOS|Safari|uk|v1")[8], "rows from before pages were counted");
        assertEquals(9, Arrays.stream(Visitor.parts("a|b|c|d|e|f|g|h|i|j")).count());
    }

    @Test
    void pages() {
        assertEquals("-", Visitor.page(null));
        assertEquals("-", Visitor.page("  "));
        assertEquals("/", Visitor.page("/"));
        assertEquals("/", Visitor.page("/index.html"));
        assertEquals("/", Visitor.page("/?x=1#top"));
        assertEquals("/docs/", Visitor.page("docs/index.html"));
        assertEquals("/a b.html", Visitor.page("/a%20b.html"));
        assertEquals("/x y", Visitor.page("/x|y"));
        assertEquals(120, Visitor.page("/" + "a".repeat(300)).length());
    }

    @Test
    void json() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "a\"b\\c\n</script>");
        m.put("n", 3);
        m.put("d", 1.5);
        m.put("nan", Double.NaN);
        m.put("null", null);
        m.put("list", java.util.List.of(true, "x"));
        assertEquals("{\"s\":\"a\\\"b\\\\c\\n\\u003c/script>\",\"n\":3,\"d\":1.5,\"nan\":null,\"null\":null,"
            + "\"list\":[true,\"x\"]}", Json.write(m));
    }
}
