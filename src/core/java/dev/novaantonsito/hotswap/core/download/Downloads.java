package dev.novaantonsito.hotswap.core.download;

import dev.novaantonsito.hotswap.core.InstalledMod;
import dev.novaantonsito.hotswap.core.JarIds;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.Outcome;
import dev.novaantonsito.hotswap.core.Reason;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.DoubleConsumer;

/**
 * Brings mods from Modrinth into the mods folder. A request goes through {@link #plan}, which only
 * asks, {@link #fetch}, which downloads and checks away from the mods folder, and {@link #install}.
 * Blocks, and is used by one thread at a time.
 */
public class Downloads {
    /** A mod of the folder that Modrinth knows. */
    public record Installed(Path jar, Modrinth.Version version) {}

    public record Item(Modrinth.Project project, Modrinth.Version version) {}

    /** The items in the order they have to load, with the requested one last. {@code replaces} may be null. */
    public record Plan(List<Item> items, Installed replaces, List<Reason> problems) {
        public long size() { return items.stream().mapToLong(i -> i.version.size()).sum(); }
    }

    public record Fetched(Plan plan, List<Path> files, ModManager.Review review) {
        public boolean live() { return review.problems().isEmpty() && review.restart().isEmpty(); }
    }

    public record Update(Modrinth.Project project, Installed installed, Modrinth.Version version) {}

    public enum Result {
        /** Running and checked. */
        LIVE,
        /** The jars are in place and the next start loads them. */
        AT_RESTART,
        /** The old jar is locked, so the new one takes its place when the game closes. */
        ON_CLOSE,
        /** Nothing changed. */
        NOTHING,
        /** The jars are as before, but the running game could not go back. */
        BROKEN
    }

    public record Installation(Result result, List<Reason> reasons) {}

    /** Told about every jar that enters the folder, so that nobody asks about it again. */
    public interface Arrival { void accept(Path jar) throws IOException; }

    private record Known(long size, long modified, String sha512, JarIds ids) {}

    private final Modrinth modrinth;
    private final ModManager<?, ?> manager;
    private final Path mods;
    private final String metadataPath;
    private final Path staging;
    private final Path replaced;
    private final Path helper;
    private final Path onClose;
    private final Arrival arrival;
    private final BiConsumer<String, Throwable> log;
    private final Map<Path, Known> known = new HashMap<>();
    private boolean helperStarted;

    public Downloads(Modrinth modrinth, ModManager<?, ?> manager, Path mods, Path data, String metadataPath, Arrival arrival, BiConsumer<String, Throwable> log) throws IOException {
        this.modrinth = modrinth;
        this.manager = manager;
        this.mods = mods.toAbsolutePath().normalize();
        this.metadataPath = metadataPath;
        this.arrival = arrival;
        this.log = log;
        Path folder = data.toAbsolutePath().normalize();
        staging = Files.createDirectories(folder.resolve("downloads"));
        replaced = Files.createDirectories(folder.resolve("replaced"));
        helper = folder.resolve("helper");
        onClose = folder.resolve("on-close.txt");
        clean();
        if (Files.exists(onClose)) startHelper(); // the last game closed before the change could be made
    }

    /** Deletes downloads nobody waits for and replaced versions older than a month. */
    private void clean() throws IOException {
        long now = System.currentTimeMillis();
        Set<Path> wanted = new HashSet<>();
        for (List<Path[]> group : onClose()) for (Path[] move : group) wanted.add(move[0]);
        for (Path folder : List.of(staging, replaced)) {
            // Another running game may be downloading into the same folder, so a day has to pass.
            long age = folder == staging ? 86_400_000L : 30 * 86_400_000L;
            try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
                for (Path file : files) {
                    if (!wanted.contains(file) && now - Files.getLastModifiedTime(file).toMillis() > age) Files.deleteIfExists(file);
                }
            }
        }
    }

    public Modrinth modrinth() { return modrinth; }

    // --- what is there ---

    private Map<Path, Known> folder() throws IOException {
        Map<Path, Known> now = new LinkedHashMap<>();
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(mods, "*.jar")) {
            for (Path jar : jars) {
                if (!Files.isRegularFile(jar)) continue;
                long size = Files.size(jar);
                long modified = Files.getLastModifiedTime(jar).toMillis();
                Known k = known.get(jar);
                if (k == null || k.size != size || k.modified != modified) {
                    JarIds ids;
                    try {
                        ids = JarIds.read(jar, metadataPath);
                    } catch (IOException e) {
                        log.accept("Cannot read " + jar, e);
                        ids = new JarIds(Set.of(), Set.of());
                    }
                    k = new Known(size, modified, hash(jar), ids);
                }
                now.put(jar, k);
            }
        }
        known.clear();
        known.putAll(now);
        return now;
    }

    private static String hash(Path jar) throws IOException {
        var digest = Modrinth.sha512();
        try (InputStream in = Files.newInputStream(jar)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** By Modrinth project. */
    public Map<String, Installed> installed() throws IOException {
        Map<String, Path> byHash = new LinkedHashMap<>();
        folder().forEach((jar, k) -> byHash.put(k.sha512, jar));
        Map<String, Installed> found = new HashMap<>();
        modrinth.identify(byHash.keySet()).forEach((hash, version) -> {
            Path jar = byHash.get(hash);
            if (jar != null) found.put(version.projectId(), new Installed(jar, version));
        });
        return found;
    }

    public List<Update> updates() throws IOException {
        Map<String, Installed> installed = installed();
        Set<Path> queued = new HashSet<>();
        for (List<Path[]> group : onClose()) for (Path[] move : group) queued.add(move[0]);
        Map<String, String> hashes = new LinkedHashMap<>();
        for (var entry : installed.entrySet()) {
            if (!queued.contains(entry.getValue().jar)) hashes.put(known.get(entry.getValue().jar).sha512, entry.getKey());
        }
        Map<String, Modrinth.Version> newer = new LinkedHashMap<>();
        modrinth.newest(hashes.keySet()).forEach((hash, newest) -> {
            String id = hashes.get(hash);
            if (id != null && isUpdate(installed.get(id).version, newest)) newer.put(id, newest);
        });
        Map<String, Modrinth.Project> projects = modrinth.projects(newer.keySet());
        List<Update> updates = new ArrayList<>();
        newer.forEach((id, version) -> { if (projects.containsKey(id)) updates.add(new Update(projects.get(id), installed.get(id), version)); });
        updates.sort((a, b) -> a.project.title().compareToIgnoreCase(b.project.title()));
        return updates;
    }

    /** Someone who chose a beta newer than the last release is not sent back. */
    private static boolean isUpdate(Modrinth.Version now, Modrinth.Version newest) {
        return !newest.id().equals(now.id()) && newest.published().isAfter(now.published());
    }

    // --- plan ---

    public Plan plan(Modrinth.Project project) throws IOException {
        Map<String, Installed> installed = installed();
        Map<String, Modrinth.Version> chosen = new LinkedHashMap<>();
        Set<String> missing = new LinkedHashSet<>();
        Set<String> incompatible = new LinkedHashSet<>();
        Modrinth.Version newest = modrinth.newest(project.id());
        Installed current = installed.get(project.id());
        if (newest == null) {
            missing.add(project.id());
        } else {
            choose(newest, installed, chosen, missing, incompatible, new HashSet<>());
        }
        for (var other : installed.values()) {
            if (current != null && other.version.projectId().equals(project.id())) continue;
            for (Modrinth.Need need : other.version.needs()) {
                if (need.incompatible() && need.versionId() == null && chosen.containsKey(need.projectId())) incompatible.add(other.version.projectId());
            }
        }
        Set<String> names = new LinkedHashSet<>(chosen.keySet());
        names.addAll(missing);
        names.addAll(incompatible);
        names.remove(project.id());
        Map<String, Modrinth.Project> projects = new HashMap<>(modrinth.projects(names));
        projects.put(project.id(), project);
        List<Reason> problems = new ArrayList<>();
        for (String id : missing) problems.add(Reason.of("no_version", title(projects, id)));
        for (String id : incompatible) problems.add(Reason.of("incompatible", title(projects, id)));
        List<Item> items = new ArrayList<>();
        chosen.forEach((id, version) -> {
            if (projects.containsKey(id)) items.add(new Item(projects.get(id), version));
            else problems.add(Reason.of("no_version", id));
        });
        return new Plan(List.copyOf(items), current, List.copyOf(problems));
    }

    private static String title(Map<String, Modrinth.Project> projects, String id) {
        return projects.containsKey(id) ? projects.get(id).title() : id;
    }

    /** Adds what the version needs before the version itself. */
    private void choose(Modrinth.Version version, Map<String, Installed> installed, Map<String, Modrinth.Version> chosen,
                        Set<String> missing, Set<String> incompatible, Set<String> visiting) throws IOException {
        if (chosen.containsKey(version.projectId()) || !visiting.add(version.projectId())) return;
        for (Modrinth.Need need : version.needs()) {
            if (need.incompatible()) {
                // One that names a single version is left to the check of the jar itself, which knows ranges.
                if (need.versionId() == null && (installed.containsKey(need.projectId()) || chosen.containsKey(need.projectId()))) incompatible.add(need.projectId());
                continue;
            }
            Modrinth.Version needed = null;
            if (need.versionId() != null && !installed.containsKey(need.projectId())) needed = modrinth.version(need.versionId());
            String id = needed != null ? needed.projectId() : need.projectId();
            if (id == null || installed.containsKey(id) || chosen.containsKey(id) || visiting.contains(id)) continue;
            if (needed == null) needed = modrinth.newest(id);
            if (needed == null) missing.add(id);
            else choose(needed, installed, chosen, missing, incompatible, visiting);
        }
        chosen.put(version.projectId(), version);
    }

    // --- download ---

    /** {@code progress} goes from 0 to 1. */
    public Fetched fetch(Plan plan, DoubleConsumer progress) throws IOException {
        if (!plan.problems.isEmpty() || plan.items.isEmpty()) throw new IllegalArgumentException("This plan cannot be installed: " + plan.problems);
        List<Path> files = new ArrayList<>();
        boolean complete = false;
        try {
            double size = plan.size();
            long before = 0;
            for (Item item : plan.items) {
                Path file = Files.createTempFile(staging, "", ".jar");
                files.add(file);
                long start = before;
                modrinth.download(item.version, file, bytes -> progress.accept((start + bytes) / size));
                before += item.version.size();
            }
            ModManager.Review review = review(plan, files);
            complete = true;
            return new Fetched(plan, List.copyOf(files), review);
        } finally {
            if (!complete) delete(files);
        }
    }

    private ModManager.Review review(Plan plan, List<Path> files) throws IOException {
        Map<String, Path> own = new HashMap<>();
        Set<String> present = new HashSet<>();
        folder().forEach((jar, k) -> {
            if (plan.replaces != null && jar.equals(plan.replaces.jar)) return;
            for (String id : k.ids.own()) own.put(id, jar);
            present.addAll(k.ids.all());
        });
        List<Reason> problems = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            JarIds ids = JarIds.read(files.get(i), metadataPath);
            present.addAll(ids.all());
            for (String id : ids.own()) {
                // With the same mod twice, only one of them would run.
                Path twin = own.putIfAbsent(id, Path.of(plan.items.get(i).version.fileName()));
                if (twin != null) problems.add(Reason.of("duplicate", id, twin.getFileName().toString()));
            }
            Path target = target(plan.items.get(i).version);
            if (Files.exists(target) && (plan.replaces == null || !target.equals(plan.replaces.jar))) {
                problems.add(Reason.of("name_taken", target.getFileName().toString()));
            }
        }
        ModManager.Review review = manager.review(files, present);
        problems.addAll(review.problems());
        return new ModManager.Review(review.mods(), problems.stream().distinct().toList(), review.restart(), review.closesWorld());
    }

    private Path target(Modrinth.Version version) { return mods.resolve(version.fileName()); }

    public void discard(Fetched fetched) { delete(fetched.files); }

    private void delete(Collection<Path> files) {
        for (Path file : files) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                log.accept("Left for the next cleaning: " + file, e);
            }
        }
    }

    // --- install ---

    /** With {@code live}, also tries to load the mods into the running game when nothing forbids it. */
    public Installation install(Fetched fetched, boolean live) throws IOException {
        if (!fetched.review.problems().isEmpty()) throw new IllegalArgumentException("Cannot be installed: " + fetched.review.problems());
        Plan plan = fetched.plan;
        List<Path[]> moves = new ArrayList<>();
        Path old = plan.replaces == null ? null : plan.replaces.jar;
        if (old != null) moves.add(new Path[] {old, replaced.resolve(System.currentTimeMillis() + "-" + old.getFileName())});
        List<Path> jars = new ArrayList<>();
        for (int i = 0; i < plan.items.size(); i++) {
            Path target = target(plan.items.get(i).version);
            moves.add(new Path[] {fetched.files.get(i), target});
            jars.add(target);
        }
        try {
            move(moves);
        } catch (IOException e) {
            if (old == null || !Files.exists(old)) {
                discard(fetched);
                throw e;
            }
            log.accept("The old jar cannot be moved yet, so this waits until the game closes", e);
            try {
                List<List<Path[]>> groups = new ArrayList<>(onClose());
                groups.add(moves);
                Swap.write(onClose, groups);
                startHelper();
            } catch (IOException again) {
                discard(fetched);
                throw again;
            }
            List<Reason> why = List.of(Reason.of("locked", old.getFileName().toString()));
            manager.waitForRestart(fetched.review.mods(), why);
            return new Installation(Result.ON_CLOSE, why);
        }
        if (old != null) manager.jarMoved(fetched.review.mods(), moves.getFirst()[1]);
        for (Path jar : jars) arrival.accept(jar);
        if (!live || !fetched.live()) {
            List<Reason> why = fetched.live() ? List.of(Reason.of("not_asked")) : fetched.review.restart();
            manager.waitForRestart(fetched.review.mods(), why);
            return new Installation(Result.AT_RESTART, why);
        }
        Outcome outcome = manager.loadAll(jars);
        if (outcome.done()) return new Installation(Result.LIVE, List.of());
        if (outcome.kind() != Outcome.Kind.BROKEN && outcome.reasons().stream().noneMatch(Downloads::isFailure)) {
            manager.waitForRestart(fetched.review.mods(), outcome.reasons());
            return new Installation(Result.AT_RESTART, outcome.reasons());
        }
        // The new version does not work here, so the next start must not find it either.
        manager.stopWaiting(fetched.review.mods());
        Swap.undo(moves);
        discard(fetched);
        if (old != null) {
            manager.jarBack(fetched.review.mods());
            arrival.accept(old);
        }
        return new Installation(outcome.kind() == Outcome.Kind.BROKEN ? Result.BROKEN : Result.NOTHING, outcome.reasons());
    }

    /** Apart so that a test can play a locked jar. */
    void move(List<Path[]> moves) throws IOException { Swap.apply(moves); }

    private static boolean isFailure(Reason reason) {
        return List.of("failed", "not_verified", "left_behind").stream().anyMatch(key -> reason.key().equals(Reason.of(key).key()));
    }

    private List<List<Path[]>> onClose() throws IOException { return Files.exists(onClose) ? Swap.read(onClose) : List.of(); }

    /** It runs from a copy of its class, because the jar of HotSwap may be the one to replace. */
    private void startHelper() throws IOException {
        if (helperStarted) return;
        String file = Swap.class.getName().replace('.', '/') + ".class";
        Path copy = helper.resolve(file);
        Files.createDirectories(copy.getParent());
        try (InputStream in = Swap.class.getResourceAsStream("Swap.class")) {
            Files.write(copy, in.readAllBytes());
        }
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.exists(bin.resolve("javaw.exe")) ? bin.resolve("javaw.exe") : bin.resolve("java");
        new ProcessBuilder(java.toString(), "-Xmx32m", "-cp", helper.toString(), Swap.class.getName(), Long.toString(ProcessHandle.current().pid()), onClose.toString())
                .redirectErrorStream(true).redirectOutput(helper.resolve("log.txt").toFile()).start();
        helperStarted = true;
    }
}
