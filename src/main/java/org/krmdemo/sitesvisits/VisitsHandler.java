package org.krmdemo.sitesvisits;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/**
 * AWS Lambda entry point (function URL, payload format 2.0):
 * {@code org.krmdemo.sitesvisits.VisitsHandler::handleRequest}. Invoked directly with
 * {@code {"count": "ready", "site": "<site id>"}} it answers the files of {@link VisitsApi#ready}, with {@code "fresh"} those
 * of {@link VisitsApi#freshReading}, with {@code "sites"} the ids of the sites.
 *
 * <p>Everything heavy is created once, in the static initializer: with SnapStart that work is part of the snapshot,
 * so a cold start does not repeat it. Environment: {@code TABLE} (DynamoDB table name), {@code AWS_REGION} (set by Lambda).
 */
public final class VisitsHandler implements RequestHandler<Map<String, Object>, Map<String, Object>> {

    private static final VisitsApi API = new VisitsApi(
        new DynamoVisitsStore(
            DynamoDbClient.builder()
                .httpClient(UrlConnectionHttpClient.create())
                .region(Region.of(System.getenv().getOrDefault("AWS_REGION", "us-east-1")))
                .build(),
            System.getenv().getOrDefault("TABLE", "sites-visits")),
        Instant::now);

    @Override
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        // The schedule of infra/visits-api.yaml invokes the function directly. A request through the function URL always has
        // "requestContext" and cannot add a field of its own beside it.
        if (!event.containsKey("requestContext") && event.get("count") instanceof String what) {
            return switch (what) {
                case "sites" -> Map.of("sites", API.siteIds());
                case "ready" -> Map.of("files", API.ready((String) event.get("site")));
                case "fresh" -> Map.of("files", API.freshReading((String) event.get("site")));
                default -> throw new IllegalArgumentException(what);
            };
        }
        Map<String, String> headers = lowerCase(strings(event.get("headers")));
        Map<String, String> query = strings(event.get("queryStringParameters"));
        String path = event.get("rawPath") instanceof String p ? p : "/";
        String method = method(event);

        VisitsApi.Response r = API.handle(method, path, headers, query);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statusCode", r.status());
        out.put("headers", r.headers());
        out.put("body", "HEAD".equalsIgnoreCase(method) ? "" : r.body());
        return out;
    }

    private static String method(Map<String, Object> event) {
        if (event.get("requestContext") instanceof Map<?, ?> rc && rc.get("http") instanceof Map<?, ?> http
            && http.get("method") instanceof String m) {
            return m;
        }
        return "GET";
    }

    private static Map<String, String> strings(Object value) {
        Map<String, String> out = new HashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (k != null && v != null) {
                    out.put(k.toString(), v.toString());
                }
            });
        }
        return out;
    }

    private static Map<String, String> lowerCase(Map<String, String> headers) {
        Map<String, String> out = new HashMap<>();
        headers.forEach((k, v) -> out.put(k.toLowerCase(Locale.ROOT), v));
        return out;
    }
}
