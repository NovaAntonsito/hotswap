package dev.novaantonsito.hotswap.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

/** A loader made of a list, which can be told to fail at any point. */
public final class FakePlatform implements Platform<FakePlatform.Mod, FakePlatform.Mod> {
    public static final class Mod {
        final InstalledMod info;
        boolean closed;
        Mod(InstalledMod info) { this.info = info; }
        @Override public String toString() { return info.id() + " " + info.version(); }
    }

    public enum Fail { REMOVE, START, REFRESH, VERIFY_RUNNING, VERIFY_GONE, UNDO }

    public final List<Mod> running = new ArrayList<>();
    public final List<Mod> released = new ArrayList<>();
    public final List<Mod> opened = new ArrayList<>();
    public final List<Fail> failures = new ArrayList<>();
    Reason unavailable;
    Reason blocker;
    public NeedsRestartException atStart;
    /** The id of a mod that fails to start. */
    public String failStartOf;
    int changes;
    private boolean paused;

    private void maybe(Fail fail) { if (failures.remove(fail)) throw new IllegalStateException(fail.name()); }

    public List<String> names() { return running.stream().map(Mod::toString).sorted().toList(); }

    @Override public Reason unavailable() { return unavailable; }
    @Override public List<InstalledMod> mods() { return running.stream().map(m -> m.info).toList(); }
    @Override public Mod running(String id) { return running.stream().filter(m -> m.info.id().equals(id)).findFirst().orElseThrow(); }
    @Override public List<Reason> blockersToRemove(Mod mod) { return blocker == null ? List.of() : List.of(blocker); }
    @Override public List<Reason> blockersToStart(Mod mod) { return List.of(); }
    @Override public InstalledMod describe(Mod prepared) { return prepared.info; }

    /** Dependencies are written as {@code id:kind:version}, with {@code *} for any version. */
    public static Mod read(Path jar) throws Exception {
        String[] words;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            words = new String(zip.getInputStream(zip.getEntry("mod.txt")).readAllBytes(), StandardCharsets.UTF_8).split(" ");
        }
        List<Dependency> dependencies = new ArrayList<>();
        for (int i = 2; i < words.length; i++) {
            String[] d = words[i].split(":");
            dependencies.add(new Dependency(d[0], Dependency.Kind.valueOf(d[1]), d[2], v -> d[2].equals("*") || d[2].equals(v)));
        }
        return new Mod(new InstalledMod(words[0], words[0], words[1], jar, dependencies));
    }

    @Override public Mod prepare(Path copy) throws Exception { Mod mod = read(copy); opened.add(mod); return mod; }
    @Override public void discard(Mod prepared) { prepared.closed = true; }

    @Override
    public void whilePaused(Transaction.Action action) throws Throwable {
        paused = true;
        try { action.run(); } finally { paused = false; }
    }

    @Override
    public void remove(Mod mod, Transaction tx) throws Throwable {
        if (!paused) throw new AssertionError("The world is moving");
        changes++;
        tx.step(() -> running.remove(mod), () -> { maybe(Fail.UNDO); running.add(mod); });
        maybe(Fail.REMOVE);
    }

    @Override
    public Mod start(Mod prepared, Transaction tx) throws Throwable {
        if (!paused) throw new AssertionError("The world is moving");
        changes++;
        tx.step(() -> running.add(prepared), () -> running.remove(prepared));
        maybe(Fail.START);
        if (prepared.info.id().equals(failStartOf)) throw new IllegalStateException("START");
        if (atStart != null) throw atStart;
        return prepared;
    }

    @Override public void refresh() { maybe(Fail.REFRESH); }

    @Override
    public List<Reason> verifyRunning(Mod mod) {
        return failures.remove(Fail.VERIFY_RUNNING) || !running.contains(mod) ? List.of(Reason.of("not_verified", mod.toString())) : List.of();
    }

    @Override
    public List<Reason> verifyGone(Mod mod) {
        return failures.remove(Fail.VERIFY_GONE) || running.contains(mod) ? List.of(Reason.of("left_behind", mod.toString())) : List.of();
    }

    @Override public void release(Mod mod) { released.add(mod); mod.closed = true; }
}
