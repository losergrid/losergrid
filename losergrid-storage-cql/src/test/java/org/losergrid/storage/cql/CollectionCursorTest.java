package org.losergrid.storage.cql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;

class CollectionCursorTest {

    @Test
    void roundTripsWithPagingState() {
        byte[] state = new byte[] {1, 2, 3, 4, 5};
        String encoded = CollectionCursor.encode(7, state);
        CollectionCursor.Decoded decoded = CollectionCursor.decode(encoded);

        assertThat(decoded.bucket()).isEqualTo(7);
        assertThat(decoded.pagingState()).containsExactly(state);
    }

    @Test
    void roundTripsWithEmptyPagingState() {
        String encoded = CollectionCursor.encode(15, new byte[0]);
        CollectionCursor.Decoded decoded = CollectionCursor.decode(encoded);

        assertThat(decoded.bucket()).isEqualTo(15);
        assertThat(decoded.pagingState()).isEmpty();
    }

    @Test
    void rejectsInvalidCursors() {
        assertThatThrownBy(() -> CollectionCursor.decode("not valid base64!"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionCursor.decode(" "))
                .isInstanceOf(BadRequestException.class);

        String outOfRange = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[] {16, 1, 2});
        assertThatThrownBy(() -> CollectionCursor.decode(outOfRange))
                .isInstanceOf(BadRequestException.class);

        String emptyRaw = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> CollectionCursor.decode(emptyRaw))
                .isInstanceOf(BadRequestException.class);
    }
}
