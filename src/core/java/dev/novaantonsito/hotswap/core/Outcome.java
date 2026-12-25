package dev.novaantonsito.hotswap.core;

import java.util.List;

/** How a request ended. */
public record Outcome(Kind kind, List<Reason> reasons) {
    public enum Kind {
        /** Applied and checked. */
        DONE,
        /** Nothing was touched. */
        REFUSED,
        /** It failed and the previous state is back, also checked. */
        ROLLED_BACK,
        /** It failed and going back failed too. Only a restart fixes it. */
        BROKEN
    }

    public boolean done() { return kind == Kind.DONE; }

    static Outcome refused(Reason... reasons) { return new Outcome(Kind.REFUSED, List.of(reasons)); }
}
