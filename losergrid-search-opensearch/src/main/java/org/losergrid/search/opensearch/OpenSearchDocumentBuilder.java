package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.losergrid.search.IndexDocument;

/**
 * Converts an engine-neutral {@link IndexDocument} into an OpenSearch JSON document using the
 * shared {@code p.<path>_<suffix>} dynamic field convention.
 */
public final class OpenSearchDocumentBuilder {

    private final ObjectMapper mapper;

    public OpenSearchDocumentBuilder(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public ObjectNode build(IndexDocument source) {
        Objects.requireNonNull(source, "source");

        ObjectNode doc = mapper.createObjectNode();
        doc.put("id", OpenSearchDocumentIds.of(source.appId(), source.entityId()));
        doc.put("app_id_s", source.appId().toString());
        doc.put("entity_id_s", source.entityId().toString());
        doc.put("col_s", source.collection());
        doc.put("type_s", source.type());
        doc.put("version_l", source.version());

        doc.put("p.created_l", source.created().toEpochMilli());
        doc.put("p.created_dt", DateTimeFormatter.ISO_INSTANT.format(source.created()));
        doc.put("p.modified_l", source.modified().toEpochMilli());
        doc.put("p.modified_dt", DateTimeFormatter.ISO_INSTANT.format(source.modified()));

        for (Map.Entry<String, Object> entry : source.flattenedFields().entrySet()) {
            putValue(doc, entry.getKey(), entry.getValue());
        }

        if (!source.edgesIn().isEmpty()) {
            ArrayNode edgesIn = doc.putArray("edges_in_ss");
            for (String token : source.edgesIn()) {
                edgesIn.add(token);
            }
        }
        if (!source.edgesOut().isEmpty()) {
            ArrayNode edgesOut = doc.putArray("edges_out_ss");
            for (String token : source.edgesOut()) {
                edgesOut.add(token);
            }
        }

        return doc;
    }

    private void putValue(ObjectNode doc, String field, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof List<?> list) {
            ArrayNode arr = doc.putArray(field);
            for (Object item : list) {
                addScalar(arr, item);
            }
            return;
        }
        switch (value) {
            case String s -> doc.put(field, s);
            case Long l -> doc.put(field, l);
            case Integer i -> doc.put(field, i.longValue());
            case Double d -> doc.put(field, d);
            case Float f -> doc.put(field, f.doubleValue());
            case Boolean b -> doc.put(field, b);
            case Date d -> doc.put(field, DateTimeFormatter.ISO_INSTANT.format(d.toInstant()));
            case Instant inst -> doc.put(field, DateTimeFormatter.ISO_INSTANT.format(inst));
            default -> doc.put(field, value.toString());
        }
    }

    private static void addScalar(ArrayNode arr, Object item) {
        if (item == null) {
            return;
        }
        switch (item) {
            case String s -> arr.add(s);
            case Long l -> arr.add(l);
            case Integer i -> arr.add(i.longValue());
            case Double d -> arr.add(d);
            case Float f -> arr.add(f.doubleValue());
            case Boolean b -> arr.add(b);
            case Date d -> arr.add(DateTimeFormatter.ISO_INSTANT.format(d.toInstant()));
            case Instant inst -> arr.add(DateTimeFormatter.ISO_INSTANT.format(inst));
            default -> arr.add(item.toString());
        }
    }
}
