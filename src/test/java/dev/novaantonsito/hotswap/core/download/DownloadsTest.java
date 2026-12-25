package dev.novaantonsito.hotswap.core.download;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.novaantonsito.hotswap.core.FakePlatform;
import dev.novaantonsito.hotswap.core.JarCopies;
import dev.novaantonsito.hotswap.core.JarInspector;
import dev.novaantonsito.hotswap.core.Jars;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.ModState;
import dev.novaantonsito.hotswap.core.NeedsRestartException;
import dev.novaantonsito.hotswap.core.Reason;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Against a small Modrinth of our own. */
@SuppressWarnings("unchecked")
class DownloadsTest {
    private static final String TOML = "ids.toml";

    @TempDir Path dir;
    private Path mods;
    private HttpServer server;
    private URI address;
    private final Map<String, Map<String, Object>> versions = new LinkedHashMap<>();
    private final Map<String, byte[]> files = new HashMap<>();
    private final List<String> agents = new ArrayList<>();
    private int status = 200;
    private final FakePlatform platform = new FakePlatform();
    private ModManager<?, ?> manager;
    private final List<Path> arrived = new ArrayList<>();
    private boolean locked;
    private Downloads downloads;

    @BeforeEach
    void start() throws IOException {
        mods = Files.createDirectories(dir.resolve("mods"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        address = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        server.createContext("/", exchange -> {
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            String path = exchange.getRequestURI().getPath();
            byte[] answer = path.startsWith("/files/") ? files.get(path.substring(7))
                    : new Gson().toJson(answer(path, exchange.getRequestURI().getQuery(), new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        manager = new ModManager<>(platform, new JarInspector(Jars.RULES), new JarCopies(dir.resolve("data")), (text, t) -> {});
        downloads = make();
    }

    private Downloads make() throws IOException {
        Modrinth modrinth = new Modrinth(address.resolve("api/"), address, "test agent", "neoforge", "1.21.1");
        return new Downloads(modrinth, manager, mods, dir.resolve("data"), TOML, arrived::add, (text, t) -> {}) {
            @Override
            void move(List<Path[]> moves) throws IOException {
                if (locked) throw new IOException("locked");
                super.move(moves);
            }
        };
    }

    @AfterEach
    void stop() { server.stop(0); }

    private Object answer(String path, String query, String body) {
        String[] words = path.substring("/api/".length()).split("/");
        if (words[0].equals("version_files")) {
            Map<String, Object> found = new HashMap<>();
            var request = JsonParser.parseString(body).getAsJsonObject();
            for (var e : request.getAsJsonArray("hashes")) {
                Map<String, Object> same = versions.values().stream().filter(v -> v.get("hash").equals(e.getAsString())).findFirst().orElse(null);
                if (same == null) continue;
                if (words.length > 1) {
                    boolean releases = request.has("version_types");
                    same = versions.values().stream().filter(v -> v.get("project_id").equals(files(e.getAsString())))
                            .filter(v -> !releases || v.get("version_type").equals("release")).reduce((a, b) -> b).orElse(null);
                }
                if (same != null) found.put(e.getAsString(), same);
            }
            return found;
        }
        if (words[0].equals("version")) return versions.get(words[1]);
        if (words[0].equals("project")) return versions.values().stream().filter(v -> v.get("project_id").equals(words[1])).toList();
        if (words[0].equals("projects")) {
            return versions.values().stream().map(v -> (String) v.get("project_id")).distinct().filter(id -> query.contains("\"" + id + "\""))
                    .map(id -> Map.of("id", id, "slug", id, "title", "Title " + id, "description", "", "downloads", 1)).toList();
        }
        throw new IllegalArgumentException(path);
    }

    private String files(String hash) { return (String) versions.values().stream().filter(v -> v.get("hash").equals(hash)).findFirst().orElseThrow().get("project_id"); }

    /** A mod whose id is its project. Its jar needs the same mods as its page, unless {@code jar} says otherwise. */
    private Map<String, Object> publish(String id, int number, String type, String description, Map<String, Object>... needs) throws IOException {
        Path jar = Jars.write(dir.resolve("made.jar"), description == null ? id + " " + number : description,
                Map.of(TOML, ("[[mods]]\nmodId=\"" + id + "\"\n").getBytes(StandardCharsets.UTF_8)));
        return publish(id, number, type, Files.readAllBytes(jar), needs);
    }

    private Map<String, Object> publish(String id, int number, String type, byte[] bytes, Map<String, Object>... needs) {
        String name = id + "-" + number + ".jar";
        files.put(name, bytes);
        String hash = HexFormat.of().formatHex(Modrinth.sha512().digest(bytes));
        Map<String, Object> file = new HashMap<>(Map.of("filename", name, "url", address + "files/" + name, "primary", true, "size", bytes.length, "hashes", Map.of("sha512", hash)));
        Map<String, Object> version = new HashMap<>(Map.of("id", id + "-v" + number, "project_id", id, "version_number", "" + number, "version_type", type,
                "date_published", "2026-01-%02dT00:00:00Z".formatted(number), "loaders", List.of("neoforge"), "game_versions", List.of("1.21.1"),
                "dependencies", List.of(needs), "files", List.of(file), "hash", hash));
        versions.put(id + "-v" + number, version);
        return file;
    }

    private static Map<String, Object> needs(String id) { return Map.of("project_id", id, "dependency_type", "required"); }

    private static Modrinth.Project project(String id) { return new Modrinth.Project(id, id, "Title " + id, "", "", 1); }

    private Path have(String id, int number) throws Exception {
        Path jar = mods.resolve(id + "-" + number + ".jar");
        Files.write(jar, files.get(id + "-" + number + ".jar"));
        platform.running.add(FakePlatform.read(jar));
        return jar;
    }

    private Downloads.Installation install(String id) throws IOException { return downloads.install(downloads.fetch(downloads.plan(project(id)), part -> {}), true); }

    private List<String> in(String folder) throws IOException {
        try (Stream<Path> found = Files.list(dir.resolve(folder))) {
            return found.map(p -> p.getFileName().toString().replaceFirst("^\\d{10,}-", "")).sorted().toList();
        }
    }

    private static List<String> names(Downloads.Plan plan) { return plan.items().stream().map(i -> i.version().id()).toList(); }

    @Test
    void takesTheNewestReleaseAndWhatItNeedsFirst() throws IOException {
        publish("base", 1, "release", (String) null);
        publish("lib", 1, "release", (String) null, needs("base"));
        publish("mod", 1, "release", "mod 1 lib:REQUIRED:*", needs("lib"), needs("base"));
        publish("mod", 2, "release", "mod 2 lib:REQUIRED:*", needs("lib"), needs("base"));
        publish("mod", 3, "beta", (String) null);
        Downloads.Plan plan = downloads.plan(project("mod"));
        assertEquals(List.of("base-v1", "lib-v1", "mod-v2"), names(plan));
        assertEquals(Downloads.Result.LIVE, downloads.install(downloads.fetch(plan, part -> {}), true).result());
        assertEquals(List.of("base 1", "lib 1", "mod 2"), platform.names());
        assertEquals(List.of("base-1.jar", "lib-1.jar", "mod-2.jar"), in("mods"));
        assertEquals(3, arrived.size());
        assertEquals(List.of(), in("data/downloads"));
        assertEquals(List.of("test agent"), agents.stream().distinct().toList());
    }

    @Test
    void takesABetaOnlyWhenThereIsNothingElse() throws IOException {
        publish("mod", 1, "beta", (String) null);
        assertEquals(List.of("mod-v1"), names(downloads.plan(project("mod"))));
    }

    @Test
    void whatIsInstalledIsNotDownloadedAgain() throws Exception {
        publish("lib", 1, "release", (String) null);
        publish("lib", 2, "release", (String) null);
        publish("mod", 1, "release", "mod 1 lib:REQUIRED:*", needs("lib"));
        have("lib", 1);
        assertEquals(List.of("mod-v1"), names(downloads.plan(project("mod"))));
    }

    @Test
    void mutualNeedsEnd() throws IOException {
        publish("a", 1, "release", (String) null, needs("b"));
        publish("b", 1, "release", (String) null, needs("a"));
        assertEquals(List.of("b-v1", "a-v1"), names(downloads.plan(project("a"))));
    }

    @Test
    void saysWhatIsMissingOrIncompatible() throws Exception {
        publish("enemy", 1, "release", (String) null);
        have("enemy", 1);
        publish("mod", 1, "release", (String) null, needs("nowhere"), Map.of("project_id", "enemy", "dependency_type", "incompatible"));
        assertEquals(List.of(Reason.of("no_version", "nowhere"), Reason.of("incompatible", "Title enemy")), downloads.plan(project("mod")).problems());
    }

    @Test
    void aDamagedFileLeavesNothing() throws IOException {
        publish("lib", 1, "release", (String) null);
        publish("mod", 1, "release", (String) null, needs("lib"));
        byte[] bytes = files.get("mod-1.jar").clone();
        bytes[40] ^= 1;
        files.put("mod-1.jar", bytes);
        assertThrows(Modrinth.DamagedException.class, () -> install("mod"));
        files.put("mod-1.jar", new byte[bytes.length + 5]);
        assertThrows(Modrinth.DamagedException.class, () -> install("mod"));
        assertEquals(List.of(), in("data/downloads"));
        assertEquals(List.of(), in("mods"));
    }

    @Test
    void filesOnlyComeFromModrinth() throws IOException {
        publish("mod", 1, "release", (String) null).put("url", "http://localhost:" + server.getAddress().getPort() + "/files/mod-1.jar");
        assertThrows(IOException.class, () -> install("mod"));
        assertEquals(List.of(), in("data/downloads"));
    }

    @Test
    void namesThatLeadElsewhereAreRefused() {
        for (String name : List.of("../a.jar", "a/b.jar", "a\\b.jar", "C:a.jar", "a.exe", ".jar", "a\n.jar")) assertFalse(Modrinth.safeName(name), name);
        assertTrue(Modrinth.safeName("Jade-1.21.1-NeoForge-15.11.0+a [x].jar"));
    }

    @Test
    void anErrorAnswerIsReported() throws IOException {
        publish("mod", 1, "release", (String) null);
        status = 429;
        assertEquals(429, assertThrows(Modrinth.RefusedException.class, () -> downloads.plan(project("mod"))).status);
    }

    @Test
    void whatNeedsARestartWaitsWholeAndNothingRuns() throws IOException {
        publish("lib", 1, "release", (String) null);
        byte[] nested = Files.readAllBytes(Jars.write(dir.resolve("n.jar"), "mod 1 lib:REQUIRED:*",
                Map.of(TOML, "[[mods]]\nmodId='mod'\n".getBytes(StandardCharsets.UTF_8), "nested/x", new byte[1])));
        publish("mod", 1, "release", nested, needs("lib"));
        Downloads.Installation done = install("mod");
        assertEquals(Downloads.Result.AT_RESTART, done.result());
        assertEquals(List.of(Reason.of("nested_jars")), done.reasons());
        assertEquals(List.of(), platform.names());
        assertEquals(List.of("lib-1.jar", "mod-1.jar"), in("mods"));
        assertEquals(List.of(ModState.NEEDS_RESTART, ModState.NEEDS_RESTART), manager.list().stream().map(ModManager.Entry::state).toList());
        // Another mod that needs one of those can come too, but has to wait with them.
        publish("addon", 1, "release", "addon 1 mod:REQUIRED:*", needs("mod"));
        Downloads.Installation waits = install("addon");
        assertEquals(Downloads.Result.AT_RESTART, waits.result());
        assertEquals(List.of(Reason.of("waits_for", "mod")), waits.reasons());
    }

    @Test
    void aFailureTakesEverythingBack() throws IOException {
        publish("lib", 1, "release", (String) null);
        publish("mod", 1, "release", "mod 1 lib:REQUIRED:*", needs("lib"));
        platform.failures.add(FakePlatform.Fail.VERIFY_RUNNING);
        assertEquals(Downloads.Result.NOTHING, install("mod").result());
        assertEquals(List.of(), platform.names());
        assertEquals(List.of(), in("mods"));
        assertEquals(List.of(), in("data/downloads"));
        assertEquals(List.of(), manager.list());
    }

    @Test
    void aFailureInTheLastOneAlsoRemovesTheFirst() throws IOException {
        publish("lib", 1, "release", (String) null);
        publish("mod", 1, "release", "mod 1 lib:REQUIRED:*", needs("lib"));
        Downloads.Fetched fetched = downloads.fetch(downloads.plan(project("mod")), part -> {});
        platform.failStartOf = "mod";
        assertEquals(Downloads.Result.NOTHING, downloads.install(fetched, true).result());
        assertEquals(List.of(), platform.names());
        assertEquals(List.of(), in("mods"));
    }

    @Test
    void needingARestartOnlyShownWhileStartingKeepsTheJar() throws IOException {
        publish("mod", 1, "release", (String) null);
        platform.atStart = new NeedsRestartException(Reason.of("content"));
        assertEquals(Downloads.Result.AT_RESTART, install("mod").result());
        assertEquals(List.of("mod-1.jar"), in("mods"));
        assertEquals(ModState.NEEDS_RESTART, manager.list().getFirst().state());
    }

    @Test
    void updatesReplaceTheOldJar() throws Exception {
        publish("mod", 1, "release", (String) null);
        have("mod", 1);
        assertEquals(List.of(), downloads.updates());
        publish("mod", 2, "release", (String) null);
        publish("mod", 3, "beta", (String) null);
        assertEquals(List.of("mod-v2"), downloads.updates().stream().map(u -> u.version().id()).toList());
        assertEquals(Downloads.Result.LIVE, install("mod").result());
        assertEquals(List.of("mod 2"), platform.names());
        assertEquals(List.of("mod-2.jar"), in("mods"));
        assertEquals(List.of("mod-1.jar"), in("data/replaced"));
        assertEquals(List.of(), downloads.updates());
    }

    @Test
    void aFailedUpdateBringsTheOldVersionBack() throws Exception {
        publish("mod", 1, "release", (String) null);
        have("mod", 1);
        publish("mod", 2, "release", (String) null);
        platform.failures.add(FakePlatform.Fail.START);
        assertEquals(Downloads.Result.NOTHING, install("mod").result());
        assertEquals(List.of("mod 1"), platform.names());
        assertEquals(List.of("mod-1.jar"), in("mods"));
    }

    @Test
    void theSameModFromAnotherFileIsRefused() throws Exception {
        publish("mod", 1, "release", (String) null);
        // The same mod, from a file Modrinth does not know.
        Jars.write(mods.resolve("other.jar"), "mod 0", Map.of(TOML, "[[mods]]\nmodId = \"mod\"\n[[dependencies.mod]]\nmodId=\"x\"\n".getBytes(StandardCharsets.UTF_8)));
        Downloads.Fetched fetched = downloads.fetch(downloads.plan(project("mod")), part -> {});
        assertEquals(List.of(Reason.of("duplicate", "mod", "other.jar")), fetched.review().problems());
        assertThrows(IllegalArgumentException.class, () -> downloads.install(fetched, true));
    }

    @Test
    void aDependencyThePageForgotIsNoticed() throws IOException {
        publish("mod", 1, "release", "mod 1 lib:REQUIRED:*");
        assertEquals(List.of(Reason.of("missing_dependency", "lib")), downloads.fetch(downloads.plan(project("mod")), part -> {}).review().problems());
    }

    @Test
    void aLockedJarIsReplacedWhenTheGameCloses() throws Exception {
        publish("mod", 1, "release", (String) null);
        have("mod", 1);
        publish("mod", 2, "release", (String) null);
        locked = true;
        assertEquals(Downloads.Result.ON_CLOSE, install("mod").result());
        assertEquals(List.of("mod 1"), platform.names());
        assertEquals(List.of("mod-1.jar"), in("mods"));
        assertEquals(List.of(), downloads.updates(), "not offered twice");
        // The program that waits, with a "game" that ends right away.
        Process game = new ProcessBuilder("sleep", "1").start();
        Process helper = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", dir.resolve("data/helper").toString(),
                Swap.class.getName(), Long.toString(game.pid()), dir.resolve("data/on-close.txt").toString()).inheritIO().start();
        Thread.sleep(300);
        assertEquals(List.of("mod-1.jar"), in("mods"));
        assertEquals(0, helper.waitFor());
        assertEquals(List.of("mod-2.jar"), in("mods"));
        assertFalse(Files.exists(dir.resolve("data/on-close.txt")));
    }

    @Test
    void movesAreAllOrNone() throws IOException {
        Path a = Files.writeString(dir.resolve("a"), "a");
        Path b = dir.resolve("b");
        assertThrows(IOException.class, () -> Swap.apply(List.of(new Path[] {a, b}, new Path[] {dir.resolve("gone"), dir.resolve("c")})));
        assertTrue(Files.exists(a) && !Files.exists(b));
        Files.writeString(b, "b");
        assertThrows(IOException.class, () -> Swap.apply(List.<Path[]>of(new Path[] {a, b})));
        assertEquals("b", Files.readString(b));
    }
}
