package dev.novaantonsito.hotswap.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** Steps that are all applied or all undone, newest first. */
public final class Transaction {
    public interface Action { void run() throws Throwable; }

    /** An undo failed: the game is in a state nobody planned. */
    public static final class BrokenUndoException extends Exception {
        public BrokenUndoException(Throwable cause) { super("Could not undo a change", cause); }
    }

    private final Deque<Action> undos = new ArrayDeque<>();

    /** {@code undo} must also clean up after a {@code apply} that stopped halfway, so it is recorded first. */
    public void step(Action apply, Action undo) throws Throwable {
        undos.push(undo);
        apply.run();
    }

    /** Runs every undo even if one of them fails. */
    public void rollback() throws BrokenUndoException {
        Throwable failure = null;
        while (!undos.isEmpty()) {
            try {
                undos.pop().run();
            } catch (Throwable t) {
                if (failure == null) failure = t;
                else if (failure != t) failure.addSuppressed(t);
            }
        }
        if (failure != null) throw new BrokenUndoException(failure);
    }

    public void commit() { undos.clear(); }
}
