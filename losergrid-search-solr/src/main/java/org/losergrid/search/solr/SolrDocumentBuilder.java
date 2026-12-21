package org.losergrid.search.solr;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.solr.common.SolrInputDocument;
import org.losergrid.search.IndexDocument;

/**
 * Converts an engine-neutral {@link IndexDocument} into a Solr 9 {@link SolrInputDocument}.
 */
public final class SolrDocumentBuilder {

    public SolrInputDocument build(IndexDocument source) {
        Objects.requireNonNull(source, "source");

        SolrInputDocument doc = new SolrInputDocument();
        doc.setField("id", SolrDocumentIds.of(source.appId(), source.entityId()));
        doc.setField("app_id_s", source.appId().toString());
        doc.setField("entity_id_s", source.entityId().toString());
        doc.setField("col_s", source.collection());
        doc.setField("type_s", source.type());
        doc.setField("version_l", source.version());

        doc.setField("p.created_l", source.created().toEpochMilli());
        doc.setField("p.created_dt", Date.from(source.created()));
        doc.setField("p.modified_l", source.modified().toEpochMilli());
        doc.setField("p.modified_dt", Date.from(source.modified()));

        for (Map.Entry<String, Object> entry : source.flattenedFields().entrySet()) {
            Object value = entry.getValue();
            if (value instanceof List<?> list) {
                for (Object item : list) {
                    doc.addField(entry.getKey(), item);
                }
            } else {
                doc.setField(entry.getKey(), value);
            }
        }

        for (String token : source.edgesIn()) {
            doc.addField("edges_in_ss", token);
        }
        for (String token : source.edgesOut()) {
            doc.addField("edges_out_ss", token);
        }

        return doc;
    }
}
