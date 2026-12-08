package org.losergrid.ql.ast;

import java.util.Objects;
import java.util.UUID;

public sealed interface QlValue permits QlValue.Str, QlValue.Int, QlValue.Dec, QlValue.Bool, QlValue.UuidVal {

    record Str(String value) implements QlValue {
        public Str {
            Objects.requireNonNull(value, "value");
        }
    }

    record Int(long value) implements QlValue {
    }

    record Dec(double value) implements QlValue {
    }

    record Bool(boolean value) implements QlValue {
    }

    record UuidVal(UUID value) implements QlValue {
        public UuidVal {
            Objects.requireNonNull(value, "value");
        }
    }
}
