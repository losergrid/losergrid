package org.losergrid.indexer;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.apache.solr.common.SolrInputDocument;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;

/**
 * Builds a Solr 9 {@link SolrInputDocument} from a canonical {@link Entity} and its graph edge tokens.
 */
public final class SolrDocumentBuilder {

    private final JsonFlattener flattener;

    public SolrDocumentBuilder(JsonFlattener flattener) {
        this.flattener = Objects.requireNonNull(flattener, "flattener");
    }

    public SolrInputDocument build(UUID appId, Entity entity, List<String> edgesIn, List<String> edgesOut) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entity, "entity");

        SolrInputDocument doc = new SolrInputDocument();
        doc.setField("id", SolrDocumentIds.of(appId, entity.uuid()));
        doc.setField("app_id_s", appId.toString());
        doc.setField("entity_id_s", entity.uuid().toString());
        doc.setField("col_s", entity.collection());
        doc.setField("type_s", entity.type());
        doc.setField("version_l", entity.version());

        doc.setField("p.created_l", entity.created().toEpochMilli());
        doc.setField("p.created_dt", Date.from(entity.created()));
        doc.setField("p.modified_l", entity.modified().toEpochMilli());
        doc.setField("p.modified_dt", Date.from(entity.modified()));

        Map<String, Object> flat = flattener.flatten(entity.properties());
        for (Map.Entry<String, Object> entry : flat.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof List<?> list) {
                for (Object item : list) {
                    doc.addField(entry.getKey(), item);
                }
            } else {
                doc.setField(entry.getKey(), value);
            }
        }

        if (edgesIn != null) {
            for (String token : edgesIn) {
                doc.addField("edges_in_ss", token);
            }
        }
        if (edgesOut != null) {
            for (String token : edgesOut) {
                doc.addField("edges_out_ss", token);
            }
        }

        return doc;
    }
}
