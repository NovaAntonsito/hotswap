package dev.novaantonsito.relevo.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private record Off(InstalledMod mod, Path source) {}

    private final Platform<R, P> platform;
    private final JarInspector inspector;
    private final JarCopies copies;
    private final BiConsumer<String, Throwable> log;
    private final Map<String, Off> off = new LinkedHashMap<>();
    /** Where each mod loaded by us came from, since what runs is a copy. */
    private final Map<String, Path> sources = new LinkedHashMap<>();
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

    /** Why this running mod cannot be turned off or reloaded live. Reads its jar, so not for every frame. */
    public List<Reason> blockers(String id) {
        InstalledMod mod = find(platform.mods(), id);
        if (mod == null) return List.of(Reason.of("not_running"));
        List<Reason> reasons = new ArrayList<>(platform.blockersToRemove(platform.running(id)));
        for (InstalledMod user : DependencyCheck.usersOf(id, platform.mods())) reasons.add(Reason.of("used_by", user.name()));
        if (mod.jar() == null) {
            if (reasons.isEmpty()) reasons.add(Reason.of("no_jar"));
        } else {
            try {
                reasons.addAll(inspector.inspect(mod.jar()));
            } catch (IOException e) {
                log.accept("Cannot read " + mod.jar(), e);
                reasons.add(Reason.of("unreadable", mod.jar().getFileName().toString()));
            }
        }
        return reasons.stream().distinct().toList();
    }

    /** What a jar brings. {@code mod} is null when it is not a mod. {@code reasons} is empty when it can be loaded now. */
    public record Preview(InstalledMod mod, List<Reason> reasons) {}

    /** Reads a jar that is not running and starts nothing. */
    public Preview preview(Path jar) throws Throwable {
        Path copy = copies.copy(jar);
        P prepared = null;
        try {
            List<Reason> reasons = new ArrayList<>(inspector.inspect(copy));
            if (reasons.contains(Reason.of("not_a_mod"))) return new Preview(null, reasons);
            prepared = platform.prepare(copy);
            InstalledMod mod = platform.describe(prepared);
            reasons.addAll(platform.blockersToStart(prepared));
            if (find(platform.mods(), mod.id()) != null) reasons.addAll(blockers(mod.id()));
            reasons.addAll(DependencyCheck.problems(mod, platform.mods().stream().filter(m -> !m.id().equals(mod.id())).toList()));
            return new Preview(mod, reasons.stream().distinct().toList());
        } finally {
            if (prepared != null) platform.discard(prepared);
            drop(copy);
        }
    }

    public Outcome turnOff(String id) {
        return exclusive(() -> {
            InstalledMod mod = find(platform.mods(), id);
            Path source = sourceOf(id); // before the change forgets it
            Outcome outcome = change(id, null, false);
            if (outcome.done()) {
                synchronized (this) { off.put(id, new Off(mod, source)); }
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
                prepared = platform.prepare(copy);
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
            Outcome outcome = apply(old, prepared, leaving, incoming);
            if (outcome.done()) {
                keep = prepared != null;
                InstalledMod before = oldId == null ? null : find(knownCopies, oldId);
                if (before != null) { drop(before.jar()); knownCopies.remove(before); }
                synchronized (this) {
                    if (oldId != null) { sources.remove(oldId); waiting.remove(oldId); }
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
