package org.krmdemo.sitesvisits;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** {@link VisitsStore} in one DynamoDB table (key {@code pk}, {@code sk}; see {@link VisitsStore} for the layout). */
public final class DynamoVisitsStore implements VisitsStore {

    private final DynamoDbClient db;
    private final String table;

    public DynamoVisitsStore(DynamoDbClient db, String table) {
        this.db = db;
        this.table = table;
    }

    @Override
    public List<Site> sites() {
        List<Site> sites = new ArrayList<>();
        for (Map<String, AttributeValue> item : query(Site.REGISTRY_PK)) {
            Set<String> origins = new LinkedHashSet<>();
            AttributeValue o = item.get("origins");
            if (o != null && o.hasSs()) {
                origins.addAll(o.ss());
            }
            sites.add(new Site(item.get("sk").s(), origins, zone(item.get("zone")),
                item.containsKey("least") ? (int) number(item.get("least")) : Site.LEAST_READERS,
                item.containsKey("refresh") ? (int) number(item.get("refresh")) : Site.REFRESH_SECONDS));
        }
        return sites;
    }

    @Override
    public void increment(String pk, String sk, Double lat, Double lon) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":one", AttributeValue.fromN("1"));
        List<String> sets = new ArrayList<>();
        if (lat != null && lon != null) {
            values.put(":lat", AttributeValue.fromN(lat.toString()));
            values.put(":lon", AttributeValue.fromN(lon.toString()));
            sets.add("lat = :lat");
            sets.add("lon = :lon");
        }
        String expression = "ADD n :one" + (sets.isEmpty() ? "" : " SET " + String.join(", ", sets));
        db.updateItem(UpdateItemRequest.builder()
            .tableName(table)
            .key(Map.of("pk", AttributeValue.fromS(pk), "sk", AttributeValue.fromS(sk)))
            .updateExpression(expression)
            .expressionAttributeValues(values)
            .build());
    }

    @Override
    public List<Row> rows(String pk) {
        List<Row> rows = new ArrayList<>();
        for (Map<String, AttributeValue> item : query(pk)) {
            rows.add(new Row(item.get("sk").s(), number(item.get("n")), decimal(item.get("lat")), decimal(item.get("lon"))));
        }
        return rows;
    }

    @Override
    public void add(String pk, String sk, Map<String, Long> numbers) {
        update("ADD ", " ", pk, sk, numbers);
    }

    @Override
    public void set(String pk, String sk, Map<String, Long> numbers) {
        update("SET ", " = ", pk, sk, numbers);
    }

    @Override
    public Kept kept(String pk, String sk) {
        Map<String, AttributeValue> item = db.getItem(GetItemRequest.builder().tableName(table).key(key(pk, sk)).build()).item();
        if (item == null || item.isEmpty()) {
            return null;
        }
        AttributeValue body = item.get("body");
        return new Kept(number(item.get("claimed")), body == null ? null : body.s());
    }

    @Override
    public boolean claim(String pk, String sk, Long before, long now) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":now", AttributeValue.fromN(Long.toString(now)));
        if (before != null) {
            values.put(":before", AttributeValue.fromN(before.toString()));
        }
        try {
            db.updateItem(UpdateItemRequest.builder().tableName(table).key(key(pk, sk))
                .updateExpression("SET claimed = :now")
                .conditionExpression(before == null ? "attribute_not_exists(claimed)" : "claimed = :before")
                .expressionAttributeValues(values)
                .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    @Override
    public void keep(String pk, String sk, String body) {
        db.updateItem(UpdateItemRequest.builder().tableName(table).key(key(pk, sk))
            .updateExpression("SET body = :body")
            .expressionAttributeValues(Map.of(":body", AttributeValue.fromS(body)))
            .build());
    }

    private static Map<String, AttributeValue> key(String pk, String sk) {
        return Map.of("pk", AttributeValue.fromS(pk), "sk", AttributeValue.fromS(sk));
    }

    private void update(String verb, String between, String pk, String sk, Map<String, Long> numbers) {
        Map<String, String> names = new HashMap<>();
        Map<String, AttributeValue> values = new HashMap<>();
        List<String> parts = new ArrayList<>();
        numbers.forEach((name, n) -> {
            String i = Integer.toString(parts.size());
            names.put("#" + i, name);
            values.put(":" + i, AttributeValue.fromN(n.toString()));
            parts.add("#" + i + between + ":" + i);
        });
        db.updateItem(UpdateItemRequest.builder()
            .tableName(table)
            .key(Map.of("pk", AttributeValue.fromS(pk), "sk", AttributeValue.fromS(sk)))
            .updateExpression(verb + String.join(", ", parts))
            .expressionAttributeNames(names)
            .expressionAttributeValues(values)
            .build());
    }

    @Override
    public List<Numbers> numbers(String pk) {
        List<Numbers> out = new ArrayList<>();
        for (Map<String, AttributeValue> item : query(pk)) {
            Map<String, Long> values = new HashMap<>();
            item.forEach((name, v) -> {
                if (v.n() != null) {
                    values.put(name, Long.parseLong(v.n()));
                }
            });
            out.add(new Numbers(item.get("sk").s(), values));
        }
        return out;
    }

    private List<Map<String, AttributeValue>> query(String pk) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> start = null;
        do {
            QueryResponse r = db.query(QueryRequest.builder()
                .tableName(table)
                .keyConditionExpression("pk = :pk")
                .expressionAttributeValues(Map.of(":pk", AttributeValue.fromS(pk)))
                .exclusiveStartKey(start)
                .build());
            items.addAll(r.items());
            start = r.hasLastEvaluatedKey() && !r.lastEvaluatedKey().isEmpty() ? r.lastEvaluatedKey() : null;
        } while (start != null);
        return items;
    }

    private static ZoneId zone(AttributeValue v) {
        try {
            return v == null || v.s() == null ? ZoneOffset.UTC : ZoneId.of(v.s());
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static long number(AttributeValue v) {
        return v == null || v.n() == null ? 0 : Long.parseLong(v.n());
    }

    private static Double decimal(AttributeValue v) {
        return v == null || v.n() == null ? null : Double.valueOf(v.n());
    }
}
