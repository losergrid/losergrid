package org.losergrid.storage.cql;

import java.util.Base64;
import org.losergrid.core.exception.BadRequestException;

/**
 * Encodes and decodes CQL paging state for graph edge traversals.
 */
public final class EdgeCursor {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private EdgeCursor() {
    }

    public static String encode(byte[] pagingState) {
        if (pagingState == null || pagingState.length == 0) {
            throw new IllegalArgumentException("pagingState must not be empty");
        }
        return ENCODER.encodeToString(pagingState);
    }

    public static byte[] decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            throw new BadRequestException("invalid_cursor", "cursor must not be blank");
        }
        byte[] raw;
        try {
            raw = DECODER.decode(cursor);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid_cursor", "Malformed pagination cursor", e);
        }
        if (raw.length == 0) {
            throw new BadRequestException("invalid_cursor", "Empty pagination cursor");
        }
        return raw;
    }
}
