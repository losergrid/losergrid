package org.losergrid.core.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.losergrid.core.model.Entity;

/**
 * Deterministic recursive flattener that maps arbitrary entity JSON properties
 * onto typed dynamic search fields ({@code p.<path>_<suffix>}).
 */
public final class JsonFlattener {

    public static final int DEFAULT_MAX_FIELDS = 256;
    public static final int DEFAULT_MAX_DEPTH = 8;

    private final int maxFields;
    private final int maxDepth;
    private final Set<String> excludedPaths;

    public JsonFlattener() {
        this(DEFAULT_MAX_FIELDS, DEFAULT_MAX_DEPTH, Set.of());
    }

    public JsonFlattener(int maxFields, int maxDepth, Set<String> excludedPaths) {
        if (maxFields < 1) {
            throw new IllegalArgumentException("maxFields must be >= 1");
        }
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxDepth must be >= 1");
        }
        this.maxFields = maxFields;
        this.maxDepth = maxDepth;
        this.excludedPaths = excludedPaths == null ? Set.of() : Set.copyOf(excludedPaths);
    }

    public Map<String, Object> flatten(ObjectNode properties) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (properties == null) {
            return out;
        }
        flattenObjectFields(null, properties, 1, false, out);
        return out;
    }

    private void flattenObjectFields(
            String prefix, ObjectNode obj, int depth, boolean multiValued, Map<String, Object> out) {
        if (depth > maxDepth) {
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = obj.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (key == null || key.isBlank() || value == null || value.isNull()) {
                continue;
            }
            if (depth == 1 && Entity.RESERVED_FIELDS.contains(key)) {
                continue;
            }
            String path = (prefix == null) ? key : prefix + "." + key;
            if (excludedPaths.contains(path)) {
                continue;
            }
            flattenValue(path, value, depth, multiValued, out);
        }
    }

    private void flattenValue(
            String path, JsonNode node, int depth, boolean multiValued, Map<String, Object> out) {
        if (node == null || node.isNull()) {
            return;
        }

        if (node instanceof ObjectNode obj) {
            if (!multiValued) {
                emitGeoIfPresent(path, obj, out);
            }
            if (depth < maxDepth) {
                flattenObjectFields(path, obj, depth + 1, multiValued, out);
            }
            return;
        }

        if (node instanceof ArrayNode arr) {
            for (JsonNode elem : arr) {
                if (elem == null || elem.isNull()) {
                    continue;
                }
                if (elem instanceof ObjectNode elemObj) {
                    if (depth < maxDepth) {
                        flattenObjectFields(path, elemObj, depth + 1, true, out);
                    }
                } else if (!elem.isArray()) {
                    flattenScalar(path, elem, true, out);
                }
            }
            return;
        }

        flattenScalar(path, node, multiValued, out);
    }

    private void flattenScalar(String path, JsonNode node, boolean multiValued, Map<String, Object> out) {
        if (node.isTextual()) {
            String text = node.asText();
            emit(out, IndexFieldType.STRING.fieldName(path, multiValued),
                    text.toLowerCase(Locale.ROOT), multiValued);
            emit(out, IndexFieldType.TEXT.fieldName(path, multiValued), text, multiValued);
            if (!multiValued) {
                parseIsoDate(text).ifPresent(instant ->
                        emit(out, IndexFieldType.DATE.fieldName(path, false), Date.from(instant), false));
            }
        } else if (node.isIntegralNumber()) {
            emit(out, IndexFieldType.LONG.fieldName(path, multiValued), node.longValue(), multiValued);
        } else if (node.isFloatingPointNumber()) {
            emit(out, IndexFieldType.DOUBLE.fieldName(path, multiValued), node.doubleValue(), multiValued);
        } else if (node.isBoolean()) {
            emit(out, IndexFieldType.BOOLEAN.fieldName(path, multiValued), node.booleanValue(), multiValued);
        }
    }

    private void emitGeoIfPresent(String path, ObjectNode obj, Map<String, Object> out) {
        JsonNode latNode = obj.get("latitude");
        JsonNode lonNode = obj.get("longitude");
        if (latNode != null && latNode.isNumber() && lonNode != null && lonNode.isNumber()) {
            double lat = latNode.doubleValue();
            double lon = lonNode.doubleValue();
            if (Double.isFinite(lat) && Double.isFinite(lon)
                    && lat >= -90.0 && lat <= 90.0
                    && lon >= -180.0 && lon <= 180.0) {
                emit(out, IndexFieldType.GEO_POINT.fieldName(path, false), lat + "," + lon, false);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void emit(Map<String, Object> out, String fieldName, Object value, boolean multiValued) {
        Objects.requireNonNull(value, "value");
        if (!out.containsKey(fieldName) && out.size() >= maxFields) {
            return;
        }
        if (multiValued) {
            Object existing = out.get(fieldName);
            List<Object> list;
            if (existing instanceof List<?> existingList) {
                list = (List<Object>) existingList;
            } else {
                list = new ArrayList<>();
                out.put(fieldName, list);
            }
            list.add(value);
        } else {
            out.put(fieldName, value);
        }
    }

    private static Optional<Instant> parseIsoDate(String text) {
        if (text == null || text.length() < 11 || text.indexOf('T') < 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeParseException ignored) {
            try {
                return Optional.of(OffsetDateTime.parse(text).toInstant());
            } catch (DateTimeParseException ignored2) {
                return Optional.empty();
            }
        }
    }
}
