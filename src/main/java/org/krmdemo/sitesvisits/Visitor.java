package org.krmdemo.sitesvisits;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What one page view tells about its visitor, taken from the request headers that CloudFront adds
 * ({@code CloudFront-Viewer-*}, {@code CloudFront-Is-*-Viewer}) and from the User-Agent.
 * No cookie is read; the address of the visitor only in {@link People}, which does not keep it.
 *
 * @param country two-letter country code, or "-"
 * @param region  region (state, province), or "-"
 * @param city    city, or "-"
 * @param device  desktop, mobile, tablet or tv
 * @param os      operating system family
 * @param browser browser family
 * @param lang    page language sent by the beacon (up to 5 characters), or "-"
 * @param version version of the site the page belongs to, sent by the beacon (up to 40 characters), or "-"
 * @param page    path of the page ({@code /fft.en.html}, {@code /} for the home page; up to 120 characters), or "-"
 * @param lat     approximate latitude (3 decimals), or null
 * @param lon     approximate longitude (3 decimals), or null
 */
public record Visitor(String country, String region, String city, String device, String os, String browser,
                      String lang, String version, String page, Double lat, Double lon) {

    /** Number of parts in the sort key. */
    public static final int PARTS = 9;

    /** Separator of the parts of the sort key; removed from every part. */
    public static final String SEP = "|";

    private static final List<String> BOTS = List.of(
        "bot", "crawl", "spider", "slurp", "preview", "curl", "wget", "python", "headless", "lighthouse",
        "facebookexternalhit", "whatsapp", "telegram", "slack", "discord", "scan", "monitor", "java/", "okhttp");

    private static final List<String[]> OS = List.of(
        new String[]{"iphone", "iOS"}, new String[]{"ipad", "iOS"}, new String[]{"android", "Android"},
        new String[]{"windows", "Windows"}, new String[]{"mac os", "macOS"}, new String[]{"cros", "ChromeOS"},
        new String[]{"linux", "Linux"});

    private static final List<String> TV = List.of("smart-tv", "smarttv", "appletv", "googletv", "web0s", "hbbtv", "roku");

    // Order matters: Edge, Opera and others also say "chrome", Chrome also says "safari".
    private static final List<String[]> BROWSERS = List.of(
        new String[]{"edg/", "Edge"}, new String[]{"opr/", "Opera"}, new String[]{"samsungbrowser", "Samsung"},
        new String[]{"yabrowser", "Yandex"}, new String[]{"firefox", "Firefox"}, new String[]{"fxios", "Firefox"},
        new String[]{"crios", "Chrome"}, new String[]{"chrome", "Chrome"}, new String[]{"safari", "Safari"});

    /** True when the User-Agent is empty or belongs to a robot, a link preview or a script. */
    public static boolean isBot(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return true;
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        return BOTS.stream().anyMatch(ua::contains);
    }

    /**
     * Builds the visitor from lower-cased request headers and the beacon's parameters.
     *
     * @param headers request headers, names in lower case
     * @param lang    the {@code l} query parameter (page language), may be null
     * @param version the {@code v} query parameter (site version), may be null
     * @param page    the {@code p} query parameter (page path), may be null
     */
    public static Visitor of(Map<String, String> headers, String lang, String version, String page) {
        String ua = headers.getOrDefault("user-agent", "").toLowerCase(Locale.ROOT);
        return new Visitor(
            clean(headers.get("cloudfront-viewer-country"), 2),
            clean(headers.get("cloudfront-viewer-country-region-name"), 60),
            clean(headers.get("cloudfront-viewer-city"), 60),
            device(headers), pick(ua, OS), pick(ua, BROWSERS),
            clean(lang, 5),
            clean(version, 40),
            page(page),
            coordinate(headers.get("cloudfront-viewer-latitude")),
            coordinate(headers.get("cloudfront-viewer-longitude")));
    }

    /** Sort key of this visitor's daily counter: {@code country|region|city|device|os|browser|lang|version|page}. */
    public String sortKey() {
        return String.join(SEP, country, region, city, device, os, browser, lang, version, page);
    }

    /**
     * The page path as counted: decoded, without query and fragment, starting with "/", "index.html" dropped
     * (so {@code /}, {@code /index.html} and {@code /?x=1} are one page), at most 120 characters.
     */
    static String page(String path) {
        String p = clean(path, 400);
        if (p.equals("-")) {
            return p;
        }
        p = p.replaceFirst("[?#].*$", "");
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        if (p.endsWith("/index.html")) {
            p = p.substring(0, p.length() - "index.html".length());
        }
        return p.length() > 120 ? p.substring(0, 120) : p;
    }

    /** Splits a sort key back into its {@value #PARTS} parts (missing parts are "-"). */
    public static String[] parts(String sortKey) {
        String[] parts = new String[PARTS];
        String[] found = sortKey.split("\\|", -1);
        for (int i = 0; i < parts.length; i++) {
            parts[i] = i < found.length && !found[i].isEmpty() ? found[i] : "-";
        }
        return parts;
    }

    static String device(Map<String, String> headers) {
        if ("true".equals(headers.get("cloudfront-is-tablet-viewer"))) {
            return "tablet";
        }
        if ("true".equals(headers.get("cloudfront-is-mobile-viewer"))) {
            return "mobile";
        }
        String ua = headers.getOrDefault("user-agent", "").toLowerCase(Locale.ROOT);
        if ("true".equals(headers.get("cloudfront-is-smarttv-viewer")) || TV.stream().anyMatch(ua::contains)) {
            return "tv";
        }
        return "desktop";
    }

    private static String pick(String ua, List<String[]> table) {
        for (String[] row : table) {
            if (ua.contains(row[0])) {
                return row[1];
            }
        }
        return "other";
    }

    /** URL-decodes, removes the key separator, trims and cuts to {@code size}; empty becomes "-". */
    static String clean(String value, int size) {
        if (value == null) {
            return "-";
        }
        String v;
        try {
            v = URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            v = value;
        }
        v = v.replace(SEP, " ").strip();
        if (v.length() > size) {
            v = v.substring(0, size);
        }
        return v.isEmpty() ? "-" : v;
    }

    private static Double coordinate(String value) {
        if (value == null) {
            return null;
        }
        try {
            double d = Double.parseDouble(value.strip());
            return Double.isFinite(d) ? Math.round(d * 1000) / 1000.0 : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
