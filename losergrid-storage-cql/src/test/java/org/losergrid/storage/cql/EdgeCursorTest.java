package org.losergrid.storage.cql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;

class EdgeCursorTest {

    @Test
    void roundTripsPagingState() {
        byte[] state = new byte[] {10, 20, 30, 40};
        String encoded = EdgeCursor.encode(state);
        assertThat(EdgeCursor.decode(encoded)).containsExactly(state);
    }

    @Test
    void rejectsBlankAndMalformedCursors() {
        assertThatThrownBy(() -> EdgeCursor.encode(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EdgeCursor.encode(new byte[0])).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> EdgeCursor.decode(null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> EdgeCursor.decode(" ")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> EdgeCursor.decode("not!valid!base64")).isInstanceOf(BadRequestException.class);
    }
}
