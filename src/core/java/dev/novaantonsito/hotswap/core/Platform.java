package dev.novaantonsito.hotswap.core;

import java.nio.file.Path;
import java.util.List;

/**
 * Everything that depends on the loader or on the game.
 *
 * @param <R> a running mod, as the loader sees it
 * @param <P> a jar that was read but not started
 */
public interface Platform<R, P> {
    /** Null when mods can be changed now; otherwise why not, such as being connected to a server. */
    Reason unavailable();

    List<InstalledMod> mods();

    R running(String id);

    /** Why this mod cannot leave a running game, without looking inside its jar. Changes nothing. */
    List<Reason> blockersToRemove(R mod);

    /** Reads the jar. Runs none of its code. {@code found} is what {@link JarInspector} said about it. */
    P prepare(Path copy, List<Reason> found) throws Throwable;

    InstalledMod describe(P prepared);

    /** Why this jar cannot start in a running game, from what {@link #prepare} read. */
    List<Reason> blockersToStart(P prepared);

    /** What is left of the reasons {@link JarInspector} found, without the ones this platform can deal with for this jar. */
    default List<Reason> stillStopping(P prepared, List<Reason> found) { return found; }

    /** The same for a mod that runs and should leave. */
    default List<Reason> stillStoppingRemoval(R mod, List<Reason> found) { return found; }

    /** Whether no world may be open while this jar starts. */
    default boolean closesWorldToStart(P prepared) { return false; }

    /** Whether no world may be open while this mod leaves. */
    default boolean closesWorldToRemove(R mod) { return false; }

    /** Saves and closes the open world, if there is one, and waits for it. */
    default void closeWorld() throws Throwable {}

    /** Closes a jar that will not be started. */
    void discard(P prepared);

    /** Runs on the game thread with the world stopped. */
    void whilePaused(Transaction.Action action) throws Throwable;

    /** Takes the mod out, adding every step to {@code tx}. */
    void remove(R mod, Transaction tx) throws Throwable;

    /** Starts the mod, adding every step to {@code tx}. */
    R start(P prepared, Transaction tx) throws Throwable;

    /** Reloads resources and data and waits for them. */
    void refresh() throws Throwable;

    /** What is wrong with a mod that should be running. Empty means it was checked and works. */
    List<Reason> verifyRunning(R mod) throws Throwable;

    /** What is still left of a mod that should be gone. Empty means it was checked. */
    List<Reason> verifyGone(R mod) throws Throwable;

    /** Lets go of a mod that is gone for good, closing its jar if it came from a copy. */
    void release(R mod);
}
