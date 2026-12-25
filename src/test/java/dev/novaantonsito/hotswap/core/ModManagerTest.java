package dev.novaantonsito.hotswap.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ModManagerTest {
    @TempDir Path dir;
    private final FakePlatform game = new FakePlatform();
    private ModManager<FakePlatform.Mod, FakePlatform.Mod> manager;
    private Path a;

    @BeforeEach
    void startWithOneMod() throws Exception {
        manager = new ModManager<>(game, new JarInspector(Jars.RULES), new JarCopies(dir.resolve("copies")), (m, t) -> {});
        a = jar("a.jar", "a 1");
        game.running.add(FakePlatform.read(a));
    }

    private Path jar(String name, String description) throws IOException { return Jars.write(dir.resolve(name), description, Map.of()); }

    private void check(Outcome.Kind kind, Outcome outcome, String... running) throws IOException {
        assertEquals(kind, outcome.kind(), outcome.toString());
        assertEquals(List.of(running), game.names());
        // Only what is running may keep a copy open or on disk.
        for (FakePlatform.Mod mod : game.opened) assertEquals(!game.running.contains(mod), mod.closed, mod.toString());
        try (Stream<Path> files = Files.walk(dir.resolve("copies"))) {
            assertEquals(game.opened.stream().filter(game.running::contains).count(), files.filter(Files::isRegularFile).count());
        }
    }

    private void refused(Outcome outcome, String key) {
        assertEquals(Outcome.Kind.REFUSED, outcome.kind());
        assertTrue(outcome.reasons().stream().anyMatch(r -> r.key().equals("hotswap.reason." + key)), outcome.toString());
        assertEquals(0, game.changes);
    }

    private ModState state(String id) {
        return manager.list().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow().state();
    }

    @Test
    void offAndOn() throws IOException {
        check(Outcome.Kind.DONE, manager.turnOff("a"));
        assertEquals(ModState.OFF, state("a"));
        check(Outcome.Kind.DONE, manager.turnOn("a"), "a 1");
        assertEquals(ModState.ACTIVE, state("a"));
        check(Outcome.Kind.DONE, manager.turnOff("a"));
        assertEquals(a, manager.sourceOf("a"), "the player's jar, not our copy");
        check(Outcome.Kind.DONE, manager.turnOn("a"), "a 1");
    }

    @Test
    void reloadTakesTheNewVersionFromTheSameJar() throws IOException {
        jar("a.jar", "a 2");
        check(Outcome.Kind.DONE, manager.reload("a"), "a 2");
        for (int i = 3; i < 23; i++) {
            jar("a.jar", "a " + i);
            check(Outcome.Kind.DONE, manager.reload("a"), "a " + i);
        }
        assertEquals(21, game.released.size());
    }

    @Test
    void loadAddsOrReplaces() throws IOException {
        check(Outcome.Kind.DONE, manager.load(jar("b.jar", "b 1")), "a 1", "b 1");
        check(Outcome.Kind.DONE, manager.load(jar("a-2.jar", "a 2")), "a 2", "b 1");
        assertEquals(dir.resolve("a-2.jar"), manager.sourceOf("a"));
    }

    @Test
    void loadingAModThatIsOffTurnsItOn() throws IOException {
        manager.turnOff("a");
        check(Outcome.Kind.DONE, manager.load(jar("a-2.jar", "a 2")), "a 2");
        assertEquals(1, manager.list().size());
    }

    @ParameterizedTest
    @EnumSource(names = {"UNDO", "CLOSE_WORLD"}, mode = EnumSource.Mode.EXCLUDE)
    void anyFailureGoesBack(FakePlatform.Fail fail) throws IOException {
        jar("a.jar", "a 2");
        game.failures.add(fail);
        check(Outcome.Kind.ROLLED_BACK, manager.reload("a"), "a 1");
        assertEquals(ModState.ACTIVE, state("a"));
        assertFalse(manager.isBroken());
        check(Outcome.Kind.DONE, manager.reload("a"), "a 2");
    }

    @Test
    void failedUndoStopsEverything() {
        game.failures.addAll(List.of(FakePlatform.Fail.VERIFY_RUNNING, FakePlatform.Fail.UNDO));
        assertEquals(Outcome.Kind.BROKEN, manager.reload("a").kind());
        assertTrue(manager.isBroken());
        assertEquals(List.of(Reason.of("broken")), manager.turnOff("a").reasons());
    }

    @Test
    void failedCheckAfterGoingBackIsNotReportedAsFine() {
        game.failures.addAll(List.of(FakePlatform.Fail.VERIFY_RUNNING, FakePlatform.Fail.VERIFY_RUNNING));
        assertEquals(Outcome.Kind.BROKEN, manager.reload("a").kind());
    }

    @Test
    void whatIsFoundWhileStartingIsTheReasonShown() throws IOException {
        game.atStart = new NeedsRestartException(Reason.of("startup_event", "X"));
        Outcome outcome = manager.reload("a");
        check(Outcome.Kind.ROLLED_BACK, outcome, "a 1");
        assertEquals(List.of(Reason.of("startup_event", "X")), outcome.reasons());
    }

    @Test
    void usersBlockTheChange() throws Exception {
        game.running.add(FakePlatform.read(jar("b.jar", "b 1 a:OPTIONAL:*")));
        refused(manager.turnOff("a"), "used_by");
        refused(manager.reload("a"), "used_by");
        refused(manager.load(jar("a-2.jar", "a 2")), "used_by");
        assertEquals(ModState.NEEDS_RESTART, state("a"), "the new jar waits in the folder");
        assertEquals(List.of(Reason.of("used_by", "b")), manager.blockers("a"));
    }

    @Test
    void dependenciesAreChecked() throws Exception {
        refused(manager.load(jar("b.jar", "b 1 c:REQUIRED:*")), "missing_dependency");
        refused(manager.load(jar("b.jar", "b 1 a:REQUIRED:2")), "dependency_version");
        refused(manager.load(jar("b.jar", "b 1 a:INCOMPATIBLE:1")), "incompatible");
        game.running.add(FakePlatform.read(jar("d.jar", "d 1 b:INCOMPATIBLE:1 e:OPTIONAL:2")));
        refused(manager.load(jar("b.jar", "b 1")), "incompatible");
        refused(manager.load(jar("e.jar", "e 1")), "wrong_for");
        check(Outcome.Kind.DONE, manager.load(jar("b.jar", "b 2 a:REQUIRED:1")), "a 1", "b 2", "d 1");
    }

    @Test
    void whatNeedsARestartIsNeverTouched() throws IOException {
        Path content = Jars.write(dir.resolve("c.jar"), "c 1", Map.of("mod/Main.class", Jars.calling("game/Block", "call")));
        refused(manager.load(content), "content");
        assertEquals(ModState.NEEDS_RESTART, state("c"));
        Jars.write(a, "a 1", Map.of("mod/Main.class", Jars.calling("game/Block", "call")));
        refused(manager.turnOff("a"), "content");
        refused(manager.reload("a"), "content");
        jar("a.jar", "a 1");
        game.blocker = Reason.of("protected");
        refused(manager.turnOff("a"), "protected");
        refused(manager.load(jar("a-2.jar", "a 2")), "protected");
    }

    @Test
    void waitingModCanStillBeLoadedOnceFixed() throws IOException {
        Path b = jar("b.jar", "b 1 c:REQUIRED:*");
        Jars.write(b, "b 1", Map.of("nested/x.jar", new byte[0]));
        refused(manager.load(b), "nested_jars");
        jar("b.jar", "b 1");
        check(Outcome.Kind.DONE, manager.load(b), "a 1", "b 1");
        assertEquals(ModState.ACTIVE, state("b"));
    }

    @Test
    void badRequests() throws IOException {
        refused(manager.turnOff("x"), "not_running");
        refused(manager.reload("x"), "not_running");
        refused(manager.turnOn("a"), "not_off");
        refused(manager.load(dir.resolve("none.jar")), "jar_gone");
        refused(manager.load(Jars.write(dir.resolve("n.jar"), null, Map.of("x", new byte[1]))), "not_a_mod");
        refused(manager.load(Files.writeString(dir.resolve("bad.jar"), "no")), "failed");
        jar("a.jar", "z 1");
        refused(manager.reload("a"), "other_mod");
        game.unavailable = Reason.of("multiplayer");
        refused(manager.turnOff("a"), "multiplayer");
        refused(manager.load(a), "multiplayer");
    }

    private Path special(String description) throws IOException {
        game.lifted = Reason.of("content");
        return Jars.write(dir.resolve("s.jar"), description, Map.of("mod/Main.class", Jars.calling("game/Block", "call")));
    }

    @Test
    void theExperimentalModeClosesTheWorldOnlyForWhoNeedsIt() throws IOException {
        game.worldOpen = true;
        Path s = special("s 1");
        assertTrue(manager.review(List.of(s), List.of()).closesWorld());
        assertFalse(manager.review(List.of(jar("b.jar", "b 1")), List.of()).closesWorld());
        assertTrue(game.worldOpen, "looking changes nothing");
        check(Outcome.Kind.DONE, manager.load(s), "a 1", "s 1");
        assertFalse(game.worldOpen);

        game.worldOpen = true;
        assertFalse(manager.closesWorld("a"));
        check(Outcome.Kind.DONE, manager.reload("a"), "a 1", "s 1");
        assertTrue(game.worldOpen);
        assertTrue(manager.closesWorld("s"));
        check(Outcome.Kind.DONE, manager.turnOff("s"), "a 1");
        assertFalse(game.worldOpen);
        assertTrue(manager.closesWorld("s"), "also to turn it on again");
        game.worldOpen = true;
        check(Outcome.Kind.DONE, manager.turnOn("s"), "a 1", "s 1");
        assertFalse(game.worldOpen);
    }

    @Test
    void aRefusedChangeLeavesTheWorldOpen() throws IOException {
        game.worldOpen = true;
        refused(manager.load(special("s 1 c:REQUIRED:*")), "missing_dependency");
        assertTrue(game.worldOpen);
    }

    @Test
    void aWorldThatDoesNotCloseStopsTheChange() throws IOException {
        game.worldOpen = true;
        game.failures.add(FakePlatform.Fail.CLOSE_WORLD);
        refused(manager.load(special("s 1")), "failed");
        check(Outcome.Kind.DONE, manager.load(dir.resolve("s.jar")), "a 1", "s 1");
    }

    @Test
    void theExperimentIsOffUntilAskedForAndNeedsARestart() throws IOException {
        Path settings = dir.resolve("config/hotswap.properties");
        assertEquals(Experiment.State.UNSUPPORTED, Experiment.state());
        Experiment.starting(settings);
        assertFalse(Experiment.wanted());
        Experiment.want(true);
        assertTrue(Experiment.wanted());
        assertFalse(Experiment.isOn(), "only the next start");
        Experiment.want(false);
        assertFalse(Experiment.wanted());
        Files.writeString(settings, "experimental-mixins=\\uZZZZ");
        assertFalse(Experiment.wanted(), "a broken file");
    }
}
