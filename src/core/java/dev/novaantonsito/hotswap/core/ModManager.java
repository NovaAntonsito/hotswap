package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Turns mods on and off and replaces them. Requests block and must not come from the game thread.
 * Every change is checked first, applied whole or not at all, and only reported as done after
 * looking at the game again.
 */
public final class ModManager<R, P> {
    /** A row of the list. */
    public record Entry(String id, String name, String version, ModState state, List<Reason> reasons) {}

    private record Waiting(InstalledMod mod, List<Reason> reasons) {}

    private record Off(InstalledMod mod, Path source, boolean closesWorld) {}

    private final Platform<R, P> platform;
    private final JarInspector inspector;
    private final JarCopies copies;
    private final BiConsumer<String, Throwable> log;
    private final Map<String, Off> off = new LinkedHashMap<>();
    /** Where each mod loaded by us came from, since what runs is a copy. */
    private final Map<String, Path> sources = new LinkedHashMap<>();
    /** Where the jars of running mods were put away, by mod. */
    private final Map<String, Path> moved = new ConcurrentHashMap<>();
    private final Map<String, Waiting> waiting = new LinkedHashMap<>();
    /** Mods running from one of our copies. */
    private final Collection<InstalledMod> knownCopies = new ArrayList<>();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean broken;
    private volatile BiConsumer<String, String> steps = (step, mod) -> {};

    public ModManager(Platform<R, P> platform, JarInspector inspector, JarCopies copies, BiConsumer<String, Throwable> log) {
        this.platform = platform;
        this.inspector = inspector;
        this.copies = copies;
        this.log = log;
    }

    /** Told about each step of a change as it happens: remove, start, check or back, and the name of the mod. */
    public void onStep(BiConsumer<String, String> steps) { this.steps = steps; }

    public boolean isBusy() { return busy.get(); }

    /** True after a failed rollback: nothing else is attempted until the game restarts. */
    public boolean isBroken() { return broken; }

    public synchronized List<Entry> list() {
        List<Entry> entries = new ArrayList<>();
        for (InstalledMod mod : platform.mods()) {
            Waiting w = waiting.get(mod.id());
            entries.add(new Entry(mod.id(), mod.name(), mod.version(),
                    w == null ? ModState.ACTIVE : ModState.NEEDS_RESTART, w == null ? List.of() : w.reasons));
        }
        off.forEach((id, o) -> entries.add(new Entry(id, o.mod.name(), o.mod.version(), ModState.OFF, List.of())));
        waiting.forEach((id, w) -> {
            if (entries.stream().noneMatch(e -> e.id().equals(id))) {
                entries.add(new Entry(id, w.mod.name(), w.mod.version(), ModState.NEEDS_RESTART, w.reasons));
            }
        });
        return entries;
    }

    /** The jar this mod came from, which is not the copy that runs. Null when there is none. */
    public synchronized Path sourceOf(String id) {
        if (off.containsKey(id)) return off.get(id).source;
        InstalledMod mod = find(platform.mods(), id);
        return sources.getOrDefault(id, mod == null ? null : mod.jar());
    }

    /** Names of the running mods that use this one. */
    public List<String> usersOf(String id) { return DependencyCheck.usersOf(id, platform.mods()).stream().map(InstalledMod::name).toList(); }

    /** Whether turning this mod on or off closes the world first. */
    public boolean closesWorld(String id) {
        synchronized (this) { if (off.containsKey(id)) return off.get(id).closesWorld; }
        return find(platform.mods(), id) != null && platform.closesWorldToRemove(platform.running(id));
    }

    /** Why this running mod cannot be turned off or reloaded live. Reads its jar, so not for every frame. */
    public List<Reason> blockers(String id) {
        InstalledMod mod = find(platform.mods(), id);
        if (mod == null) return List.of(Reason.of("not_running"));
        R running = platform.running(id);
        List<Reason> reasons = new ArrayList<>(platform.blockersToRemove(running));
        for (InstalledMod user : DependencyCheck.usersOf(id, platform.mods())) reasons.add(Reason.of("used_by", user.name()));
        Path jar = moved.getOrDefault(id, mod.jar());
        if (jar == null) {
            if (reasons.isEmpty()) reasons.add(Reason.of("no_jar"));
        } else {
            try {
                reasons.addAll(platform.stillStoppingRemoval(running, inspector.inspect(jar)));
            } catch (IOException e) {
                log.accept("Cannot read " + jar, e);
                reasons.add(Reason.of("unreadable", jar.getFileName().toString()));
            }
        }
        return reasons.stream().distinct().toList();
    }

    public Outcome turnOff(String id) {
        return exclusive(() -> {
            InstalledMod mod = find(platform.mods(), id);
            Path source = sourceOf(id); // before the change forgets it
            boolean closesWorld = closesWorld(id);
            Outcome outcome = change(id, null, false);
            if (outcome.done()) {
                synchronized (this) { off.put(id, new Off(mod, source, closesWorld)); }
            }
            return outcome;
        });
    }

    public Outcome turnOn(String id) {
        Off o;
        synchronized (this) { o = off.get(id); }
        return o == null ? Outcome.refused(Reason.of("not_off")) : exclusive(() -> change(null, o.source, false));
    }

    /** Loads the mod again from the jar it came from, which may have changed since. */
    public Outcome reload(String id) {
        return exclusive(() -> {
            if (find(platform.mods(), id) == null) return Outcome.refused(Reason.of("not_running"));
            Path source = sourceOf(id);
            return source == null ? Outcome.refused(Reason.of("no_jar")) : change(id, source, false);
        });
    }

    /** Adds the mod in {@code jar}, or replaces the running one with the same id. */
    public Outcome load(Path jar) {
        return exclusive(() -> change(null, jar, true));
    }

    /**
     * What would happen with some jars that would enter the mods folder together. {@code problems}
     * would also stop them after a restart; {@code restart} only stops them from entering live.
     * {@code closesWorld} means that entering live closes the world first.
     */
    public record Review(List<InstalledMod> mods, List<Reason> problems, List<Reason> restart, boolean closesWorld) {}

    /** Checks the jars without running their code. {@code afterRestart} are the ids any other jar of the folder brings. */
    public Review review(List<Path> jars, Collection<String> afterRestart) {
        List<InstalledMod> mods = new ArrayList<>();
        List<Reason> problems = new ArrayList<>();
        List<Reason> restart = new ArrayList<>();
        boolean closesWorld = false;
        for (Path jar : jars) {
            try {
                List<Reason> reasons = inspector.inspect(jar);
                if (reasons.contains(Reason.of("not_a_mod"))) {
                    restart.add(Reason.of("library")); // a wrapper around other jars, which only the loader opens
                    continue;
                }
                P prepared = platform.prepare(jar, reasons);
                try {
                    restart.addAll(platform.stillStopping(prepared, reasons));
                    closesWorld |= platform.closesWorldToStart(prepared);
                    mods.add(platform.describe(prepared));
                    restart.addAll(platform.blockersToStart(prepared));
                } finally {
                    platform.discard(prepared);
                }
            } catch (Throwable t) {
                log.accept("Cannot read " + jar, t);
                problems.add(Reason.of("unreadable", jar.getFileName().toString()));
            }
        }
        Map<String, InstalledMod> now = new LinkedHashMap<>();
        for (InstalledMod mod : platform.mods()) now.put(mod.id(), mod);
        Map<String, InstalledMod> later = new LinkedHashMap<>(now);
        synchronized (this) {
            off.forEach((id, o) -> later.put(id, o.mod));
            waiting.forEach((id, w) -> later.put(id, w.mod));
        }
        for (InstalledMod mod : mods) {
            if (now.containsKey(mod.id())) {
                restart.addAll(blockers(mod.id()));
                closesWorld |= closesWorld(mod.id());
            }
            now.put(mod.id(), mod);
            later.put(mod.id(), mod);
        }
        for (InstalledMod mod : mods) {
            for (Reason reason : DependencyCheck.problems(mod, now.values().stream().filter(m -> !m.id().equals(mod.id())).toList())) {
                boolean waits = isMissing(reason) && (later.containsKey(reason.args().getFirst()) || afterRestart.contains(reason.args().getFirst()));
                restart.add(waits ? Reason.of("waits_for", reason.args().getFirst()) : reason);
            }
            for (Reason reason : DependencyCheck.problems(mod, later.values().stream().filter(m -> !m.id().equals(mod.id())).toList())) {
                boolean brought = isMissing(reason) && afterRestart.contains(reason.args().getFirst());
                if (!brought) problems.add(reason);
            }
        }
        return new Review(mods, problems.stream().distinct().toList(), restart.stream().distinct().toList(), closesWorld);
    }

    private static boolean isMissing(Reason reason) { return reason.key().equals(Reason.of("missing_dependency").key()); }

    /** Lists these mods as waiting for a restart, because their jars are in place but do not run yet. */
    public synchronized void waitForRestart(List<InstalledMod> mods, List<Reason> reasons) {
        for (InstalledMod mod : mods) waiting.put(mod.id(), new Waiting(mod, reasons));
    }

    public synchronized void stopWaiting(List<InstalledMod> mods) {
        for (InstalledMod mod : mods) waiting.remove(mod.id());
    }

    /** The jars of those of these mods that run are at {@code to} now, and still tell whether they can leave. */
    public void jarMoved(List<InstalledMod> mods, Path to) {
        for (InstalledMod mod : mods) if (find(platform.mods(), mod.id()) != null) moved.put(mod.id(), to);
    }

    public void jarBack(List<InstalledMod> mods) { for (InstalledMod mod : mods) moved.remove(mod.id()); }

    /** Null when a change could be tried now. */
    public Reason unavailable() { return broken ? Reason.of("broken") : platform.unavailable(); }

    /**
     * Loads jars that need each other, in this order. If one does not load, those before it leave
     * again. Only the last one may replace a running mod, since a replaced version does not come back.
     */
    public Outcome loadAll(List<Path> jars) {
        return exclusive(() -> {
            List<String> added = new ArrayList<>();
            for (Path jar : jars) {
                Outcome outcome = change(null, jar, true);
                if (!outcome.done()) {
                    for (String id : added.reversed()) {
                        Outcome back = change(id, null, false);
                        if (!back.done()) return broken(new IllegalStateException(id + " did not leave: " + back));
                    }
                    return outcome;
                }
                synchronized (this) {
                    sources.forEach((id, source) -> { if (source.equals(jar)) added.add(id); });
                }
            }
            return new Outcome(Outcome.Kind.DONE, List.of());
        });
    }

    private interface Request { Outcome run() throws Throwable; }

    private Outcome exclusive(Request request) {
        if (broken) return Outcome.refused(Reason.of("broken"));
        Reason unavailable = platform.unavailable();
        if (unavailable != null) return Outcome.refused(unavailable);
        if (!busy.compareAndSet(false, true)) return Outcome.refused(Reason.of("busy"));
        try {
            return request.run();
        } catch (Throwable t) {
            log.accept("Request failed before changing anything", t);
            return Outcome.refused(Reason.of("failed", describe(t)));
        } finally {
            busy.set(false);
        }
    }

    /**
     * One change: {@code oldId} leaves if not null and {@code source} enters if not null.
     * {@code newJar} means the jar will run after a restart anyway, so the list says it is waiting.
     */
    private Outcome change(String oldId, Path source, boolean newJar) throws Throwable {
        P prepared = null;
        Path copy = null;
        boolean keep = false;
        try {
            InstalledMod incoming = null;
            if (source != null) {
                if (!Files.isRegularFile(source)) return Outcome.refused(Reason.of("jar_gone", source.getFileName().toString()));
                copy = copies.copy(source);
                List<Reason> reasons = new ArrayList<>(inspector.inspect(copy));
                if (reasons.contains(Reason.of("not_a_mod"))) return new Outcome(Outcome.Kind.REFUSED, reasons);
                prepared = platform.prepare(copy, reasons);
                reasons = new ArrayList<>(platform.stillStopping(prepared, reasons));
                incoming = platform.describe(prepared);
                if (oldId != null && !oldId.equals(incoming.id())) return Outcome.refused(Reason.of("other_mod", incoming.name()));
                reasons.addAll(platform.blockersToStart(prepared));
                if (!reasons.isEmpty()) return refuse(newJar ? incoming : null, reasons);
                if (find(platform.mods(), incoming.id()) != null) oldId = incoming.id();
            }
            if (oldId != null) {
                List<Reason> reasons = blockers(oldId);
                if (!reasons.isEmpty()) return refuse(newJar ? incoming : null, reasons);
            }
            if (incoming != null) {
                String id = incoming.id();
                List<Reason> reasons = DependencyCheck.problems(incoming, platform.mods().stream().filter(m -> !m.id().equals(id)).toList());
                if (!reasons.isEmpty()) return new Outcome(Outcome.Kind.REFUSED, reasons);
            }

            R old = oldId == null ? null : platform.running(oldId);
            InstalledMod leaving = oldId == null ? null : find(platform.mods(), oldId);
            if ((prepared != null && platform.closesWorldToStart(prepared)) || (old != null && platform.closesWorldToRemove(old))) platform.closeWorld();
            Outcome outcome = apply(old, prepared, leaving, incoming);
            if (outcome.done()) {
                keep = prepared != null;
                InstalledMod before = oldId == null ? null : find(knownCopies, oldId);
                if (before != null) { drop(before.jar()); knownCopies.remove(before); }
                synchronized (this) {
                    if (oldId != null) { sources.remove(oldId); waiting.remove(oldId); moved.remove(oldId); }
                    if (incoming != null) {
                        off.remove(incoming.id());
                        waiting.remove(incoming.id());
                        sources.put(incoming.id(), source);
                        knownCopies.add(incoming);
                    }
                }
            }
            return outcome;
        } finally {
            if (prepared != null && !keep) platform.discard(prepared);
            if (copy != null && !keep) drop(copy);
        }
    }

    private void drop(Path copy) {
        copies.delete(copy);
        inspector.forget(copy);
    }

    private synchronized Outcome refuse(InstalledMod waitingMod, List<Reason> reasons) {
        List<Reason> distinct = reasons.stream().distinct().toList();
        if (waitingMod != null) waiting.put(waitingMod.id(), new Waiting(waitingMod, distinct));
        return new Outcome(Outcome.Kind.REFUSED, distinct);
    }

    private Outcome apply(R old, P incoming, InstalledMod leaving, InstalledMod entering) throws Throwable {
        String subject = entering != null ? nameOf(entering) : nameOf(leaving);
        Transaction tx = new Transaction();
        List<R> started = new ArrayList<>();
        List<Reason> problems = new ArrayList<>();
        try {
            platform.whilePaused(() -> {
                try {
                    if (old != null) {
                        steps.accept("remove", nameOf(leaving));
                        platform.remove(old, tx);
                    }
                    if (incoming != null) {
                        steps.accept("start", nameOf(entering));
                        started.add(platform.start(incoming, tx));
                    }
                } catch (Throwable t) {
                    // Undone here, before the world moves again, so no tick ever sees half a change.
                    try {
                        tx.rollback();
                    } catch (Transaction.BrokenUndoException e) {
                        e.addSuppressed(t);
                        throw e;
                    }
                    throw t;
                }
            });
            steps.accept("check", subject);
            platform.refresh();
            if (old != null) problems.addAll(platform.verifyGone(old));
            for (R mod : started) problems.addAll(platform.verifyRunning(mod));
        } catch (Transaction.BrokenUndoException e) {
            return broken(e);
        } catch (Throwable t) {
            log.accept("The change failed, going back", t);
            problems.add(t instanceof NeedsRestartException e ? e.reason() : Reason.of("failed", describe(t)));
        }
        if (problems.isEmpty()) {
            tx.commit();
            if (old != null) platform.release(old);
            return new Outcome(Outcome.Kind.DONE, List.of());
        }
        steps.accept("back", nameOf(leaving != null ? leaving : entering));
        try {
            platform.whilePaused(tx::rollback);
            platform.refresh();
            List<Reason> left = new ArrayList<>();
            if (old != null) left.addAll(platform.verifyRunning(old));
            for (R mod : started) left.addAll(platform.verifyGone(mod));
            if (!left.isEmpty()) throw new IllegalStateException("Still wrong after going back: " + left);
        } catch (Throwable t) {
            return broken(t);
        }
        started.forEach(platform::release);
        return new Outcome(Outcome.Kind.ROLLED_BACK, problems);
    }

    private Outcome broken(Throwable t) {
        log.accept("Could not go back to the previous state", t);
        broken = true;
        return new Outcome(Outcome.Kind.BROKEN, List.of(Reason.of("failed", describe(t))));
    }

    private static String nameOf(InstalledMod mod) { return mod.name() + " " + mod.version(); }

    private static InstalledMod find(Collection<InstalledMod> mods, String id) {
        return mods.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
    }

    private static String describe(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage().lines().findFirst().orElse(""));
    }
}
