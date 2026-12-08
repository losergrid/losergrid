package org.losergrid.storage.cql;

import java.util.Arrays;
import java.util.Base64;
import org.losergrid.core.exception.BadRequestException;

/**
 * Encodes and decodes pagination state across bucketed {@code collection_members} partitions.
 *
 * <p>Binary format: byte 0 = bucket index (0..15), bytes 1..N = raw CQL paging state bytes
 * (may be empty when advancing to the start of the next non-empty bucket).
 */
public final class CollectionCursor {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    public record Decoded(int bucket, byte[] pagingState) {
    }

    private CollectionCursor() {
    }

    public static String encode(int bucket, byte[] pagingState) {
        if (bucket < 0 || bucket >= EntityRepository.NUM_BUCKETS) {
            throw new IllegalArgumentException("bucket out of range: " + bucket);
        }
        byte[] state = pagingState == null ? new byte[0] : pagingState;
        byte[] raw = new byte[1 + state.length];
        raw[0] = (byte) bucket;
        System.arraycopy(state, 0, raw, 1, state.length);
        return ENCODER.encodeToString(raw);
    }

    public static Decoded decode(String cursor) {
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
        int bucket = raw[0] & 0xFF;
        if (bucket >= EntityRepository.NUM_BUCKETS) {
            throw new BadRequestException("invalid_cursor", "Cursor bucket out of range: " + bucket);
        }
        byte[] state = raw.length > 1 ? Arrays.copyOfRange(raw, 1, raw.length) : new byte[0];
        return new Decoded(bucket, state);
    }
}
