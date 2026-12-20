package org.losergrid.core.index;

import java.util.Optional;

/**
 * Dynamic field types used by the "index everything" pipeline across search backends.
 *
 * <p>Every flattened entity property is written to a field named
 * {@code p.<path>_<suffix>}. Because the type is encoded in the field name,
 * two documents can hold different JSON types for the same property
 * ({@code "age": "42"} vs {@code "age": 42}) without breaking the schema.
 *
 * <p>Must stay in sync with {@code solr/configset/losergrid/conf/managed-schema.xml}
 * and any other search backend's dynamic templates.
 */
public enum IndexFieldType {
    STRING("s", "ss"),
    TEXT("txt", "txts"),
    LONG("l", "ls"),
    DOUBLE("d", "ds"),
    BOOLEAN("b", "bs"),
    DATE("dt", null),
    GEO_POINT("p", null);

    /** Prefix applied to every entity property field in search indexes. */
    public static final String PROPERTY_PREFIX = "p.";

    private final String singleSuffix;
    private final String multiSuffix;

    IndexFieldType(String singleSuffix, String multiSuffix) {
        this.singleSuffix = singleSuffix;
        this.multiSuffix = multiSuffix;
    }

    public String singleSuffix() {
        return singleSuffix;
    }

    /** Suffix for multivalued (array) fields, if this type supports them. */
    public Optional<String> multiSuffix() {
        return Optional.ofNullable(multiSuffix);
    }

    /**
     * Builds the search index field name for an entity property path.
     *
     * @param propertyPath dotted JSON path, e.g. {@code address.city}
     * @param multiValued  whether the value is an array
     */
    public String fieldName(String propertyPath, boolean multiValued) {
        if (propertyPath == null || propertyPath.isBlank()) {
            throw new IllegalArgumentException("propertyPath must not be blank");
        }
        String suffix = multiValued
                ? multiSuffix().orElseThrow(() ->
                        new IllegalArgumentException(name() + " does not support multivalued fields"))
                : singleSuffix;
        return PROPERTY_PREFIX + propertyPath + "_" + suffix;
    }
}
