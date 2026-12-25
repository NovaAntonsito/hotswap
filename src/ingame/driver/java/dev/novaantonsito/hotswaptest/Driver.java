package dev.novaantonsito.hotswaptest;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.ModState;
import dev.novaantonsito.hotswap.core.Outcome;
import dev.novaantonsito.hotswap.core.Reason;
import dev.novaantonsito.hotswap.game.ModsScreen;
import dev.novaantonsito.hotswap.game.HotSwap;
import dev.novaantonsito.hotswap.game.HotSwapClient;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;

/** Plays one scenario inside the game, writes {@code results.txt} and closes the game. */
final class Driver {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Path JARS = Path.of(System.getProperty("hotswaptest.jars", "."));
    private static final Path MODS = Path.of("mods").toAbsolutePath();

    static final String SCENARIO = System.getProperty("hotswaptest.scenario");

    /** A jar without code and the reason it must be refused with. */
    record Jar(String name, String extra, Map<String, String> files, String reason) {}

    private interface Check { Object run() throws Throwable; }

    private final Minecraft mc = Minecraft.getInstance();
    private final List<String> results = new ArrayList<>();
    private final AtomicInteger ticks = new AtomicInteger();
    private boolean started;

    void onTick() {
        ticks.incrementAndGet();
        if (started || mc.getOverlay() != null || !(mc.screen instanceof TitleScreen)) return;
        started = true;
        Thread thread = new Thread(() -> play(SCENARIO), "hotswaptest");
        thread.setDaemon(true);
        thread.start();
    }

    private void play(String scenario) {
        try {
            switch (scenario) {
                case "title" -> title();
                case "world" -> world();
                case "refusals" -> refusals();
                case "soak-sample" -> soak("sample");
                case "soak-novaqol" -> soak("novaqol");
                case "mixins" -> mixins();
                case "mixins-startup" -> startupMixins();
                case "mixins-shots" -> mixinShots();
                case "mixins-real" -> realMixins();
                case "remote" -> remote();
                case "download" -> download();
                case "shots" -> shots();
                case "pack" -> pack();
                case "pack-soak" -> packSoak();
                default -> throw new IllegalArgumentException(scenario);
            }
        } catch (Throwable t) {
            LOGGER.error("Scenario stopped", t);
            results.add("FAIL scenario stopped: " + t);
        }
        try {
            results.add("END");
            Files.write(Path.of("results.txt"), results);
        } catch (Exception e) {
            LOGGER.error("No results", e);
        }
        mc.execute(mc::stop);
    }

    // --- helpers ---

    /** Passes when {@code check} returns {@code expected}. */
    private void expect(String name, Object expected, Check check) {
        Object seen;
        try {
            seen = check.run();
        } catch (Throwable t) {
            LOGGER.error("{}", name, t);
            seen = t;
        }
        String line = (expected.equals(seen) ? "ok   " : "FAIL ") + name + " | " + seen + (expected.equals(seen) ? "" : " | expected " + expected);
        results.add(line);
        LOGGER.info("HOTSWAPTEST {}", line);
    }

    private <T> T onClient(Callable<T> call) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        mc.tell(() -> {
            try {
                result.complete(call.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result.get();
    }

    private <T> T onServer(Callable<T> call) throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return call.call();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, server()).get();
    }

    private MinecraftServer server() { return mc.getSingleplayerServer(); }

    private static HotSwapClient hotswap() { return HotSwap.client(); }

    private static ModManager<?, ?> manager() { return HotSwap.manager(); }

    private static ModManager.Entry entry(String id) { return manager().list().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow(); }

    private interface Condition { boolean holds() throws Exception; }

    private static void until(String what, int seconds, Condition condition) throws Exception {
        for (int i = 0; i < seconds * 20; i++) {
            if (condition.holds()) return;
            Thread.sleep(50);
        }
        throw new IllegalStateException("Never happened: " + what);
    }

    /** Waits for the loading screen to fade out and says how it went. */
    private String after(Outcome outcome) throws Exception {
        until("overlay gone", 60, () -> mc.getOverlay() == null);
        String reasons = String.join(",", outcome.reasons().stream().map(r -> r.key().substring("hotswap.reason.".length())).distinct().sorted().toList());
        return outcome.kind() + (reasons.isEmpty() ? "" : " " + reasons);
    }

    private static Path put(String sample, String name) throws Exception { return Files.copy(JARS.resolve(sample + ".jar"), MODS.resolve(name), StandardCopyOption.REPLACE_EXISTING); }

    private static Path zip(String name, String id, String extra, Map<String, String> files) throws Exception {
        Path jar = MODS.resolve(name);
        Map<String, String> all = new TreeMap<>(files); // sorted, so a manifest goes first as Java wants
        all.put("pack.mcmeta", "{\"pack\":{\"description\":\"\",\"pack_format\":34}}"); // Forge gives no texts to a mod without it
        all.put(Loader.METADATA, Loader.HEADER + "[[mods]]\nmodId=\"" + id + "\"\nversion=\"1\"\ndisplayName=\"" + id + "\"\n" + extra);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var file : all.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return jar;
    }

    @SuppressWarnings("unchecked")
    static <T> T read(Class<?> owner, Object target, String name) throws Throwable {
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        Field lookup = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        var trusted = (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(lookup), unsafe.staticFieldOffset(lookup));
        var getter = trusted.unreflectGetter(owner.getDeclaredField(name));
        return (T) (target == null ? getter.invoke() : getter.invoke(target));
    }

    private static int listeners() throws Throwable {
        int count = 0;
        for (List<?> list : Loader.gameListeners().values()) count += list.size();
        return count;
    }

    private static final List<String> KINDS = List.of("lambda", "instance", "static");

    /**
     * What the sample mod is really doing: how many times each listener ran per tick, by version.
     * {@code lambda2x1} is version 2 running once per tick; two copies would say x2.
     */
    private String behaviour() throws Exception {
        boolean inWorld = mc.level != null;
        int[] tickCount = new int[1];
        onClient(() -> { Marks.clear(); tickCount[0] = ticks.get(); return null; });
        Thread.sleep(1500);
        Map<String, Integer> marks = new TreeMap<>(onClient(() -> { tickCount[0] = ticks.get() - tickCount[0]; return Marks.get(); }));
        List<String> seen = new ArrayList<>();
        for (var mark : marks.entrySet()) {
            String kind = mark.getKey().replaceAll("\\d", "");
            // Listeners of one tick may have run on either side of the clean start, so allow one.
            if (KINDS.contains(kind)) seen.add(mark.getKey() + "x" + Math.round((float) mark.getValue() / tickCount[0]));
            else if (!kind.equals("layer") || inWorld) seen.add(mark.getKey());
        }
        String text = I18n.get("sample.text");
        if (!text.equals("sample.text")) seen.add("text:" + text);
        long keys = Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals("key.sample.go")).count();
        if (keys > 0) seen.add("keys:" + keys);
        if (inWorld && server() != null) {
            String command = onServer(() -> {
                var dispatcher = server().getCommands().getDispatcher();
                return dispatcher.getRoot().getChild("sample") == null ? "" : "command:" + dispatcher.execute("sample", server().createCommandSourceStack());
            });
            if (!command.isEmpty()) seen.add(command);
            server().getRecipeManager().byKey(ResourceLocation.parse("sample:item"))
                    .ifPresent(r -> seen.add("recipe:" + r.value().getResultItem(server().registryAccess()).getCount()));
        }
        return String.join(" ", seen);
    }

    private static String title(int version, String text) {
        return "instance" + version + "x1 lambda" + version + "x1 static" + version + "x1 text:" + text + " keys:1";
    }

    private static String world(int version, String text) {
        return "instance" + version + "x1 lambda" + version + "x1 layer" + version + " static" + version + "x1 text:" + text + " keys:1 command:" + (version * 1000 + 9) + " recipe:" + version;
    }

    private void enterWorld() throws Exception {
        onClient(() -> {
            mc.createWorldOpenFlows().createFreshLevel("lab", new LevelSettings("lab", GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT),
                    new WorldOptions(1L, false, false), r -> r.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), mc.screen);
            return null;
        });
        until("in the world", 90, () -> mc.player != null && mc.screen == null && server() != null && server().isReady() && hotswap().unavailable() == null);
        Thread.sleep(1500);
    }

    private void leaveWorld() throws Exception {
        onClient(() -> { mc.level.disconnect(); mc.disconnect(); mc.setScreen(new TitleScreen()); return null; });
        Thread.sleep(500);
    }

    private static long openCopies() throws Exception {
        if (!Files.isDirectory(Path.of("/proc/self/fd"))) return 0;
        long open = 0;
        try (Stream<Path> files = Files.list(Path.of("/proc/self/fd"))) {
            for (Path file : files.toList()) {
                try {
                    if (Files.readSymbolicLink(file).toString().contains(".hotswap")) open++;
                } catch (java.io.IOException e) {
                    // Closed meanwhile.
                }
            }
        }
        return open;
    }

    private static List<String> copiesOnDisk() throws Exception {
        try (Stream<Path> files = Files.walk(Path.of(".hotswap"))) {
            return files.filter(Files::isRegularFile).map(f -> f.getFileName().toString().replaceFirst("^\\d+-", "")).sorted().toList();
        }
    }

    // --- scenarios ---

    /** Without a world, starting from a mod that was there since startup. */
    private void title() throws Throwable {
        expect("sample from startup works", title(1, "one"), this::behaviour);
        int before = listeners();
        onClient(() -> {
            KeyMapping key = Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals("key.sample.go")).findFirst().orElseThrow();
            key.setKey(com.mojang.blaze3d.platform.InputConstants.getKey("key.keyboard.j"));
            KeyMapping.resetMapping();
            mc.options.save();
            return null;
        });
        expect("turn off a startup mod", "DONE", () -> after(manager().turnOff("sample")));
        expect("nothing of it is left", "", this::behaviour);
        expect("listed as off", ModState.OFF, () -> entry("sample").state());
        expect("not in the loader's list", false, () -> Loader.isLoaded("sample"));
        expect("turn on", "DONE", () -> after(manager().turnOn("sample")));
        expect("works again, once", title(1, "one"), this::behaviour);
        expect("same number of listeners", before, Driver::listeners);
        expect("the player's key is kept", "key.keyboard.j", () -> Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals("key.sample.go")).findFirst().orElseThrow().saveString());

        put("sample2", "sample.jar");
        expect("the changed jar is noticed", true, () -> { until("pending", 15, () -> !hotswap().pending().isEmpty()); return true; });
        expect("but not loaded without asking", title(1, "one"), this::behaviour);
        expect("reload takes the new version", "DONE", () -> after(hotswap().reload(entry("sample"), false).get()));
        expect("version 2 works, version 1 is gone", title(2, "two"), this::behaviour);
        expect("nothing left to ask", List.of(), () -> hotswap().pending());

        Files.writeString(Path.of("config/sample-common.toml"), "number = 42\n");
        expect("reload", "DONE", () -> after(manager().reload("sample")));
        expect("its config file is read", true, () -> behaviour().contains("config2"));
        Files.writeString(Path.of("config/sample-common.toml"), "number = 7\n");
        expect("and watched", true, () -> { until("config changed", 15, () -> !behaviour().contains("config2")); return true; });

        // Asks for 1.21, which the loaders also take in 1.21.1.
        Path extra = zip("extra.jar", "extra", Loader.dependency("extra", "minecraft", "required", "[1.21,1.21.1)"), Map.of("assets/extra/lang/en_us.json", "{\"extra.text\":\"hello\"}"));
        expect("a jar that was not there is noticed", List.of(extra), () -> { until("pending", 15, () -> !hotswap().pending().isEmpty()); return hotswap().pending(); });
        expect("load it", "DONE", () -> after(hotswap().load(extra, false).get()));
        expect("it is active and its texts work", "ACTIVE hello", () -> entry("extra").state() + " " + I18n.get("extra.text"));
        expect("the jar in mods can be replaced and deleted", true, () -> { Files.delete(extra); return !Files.exists(extra); });
        expect("turn it off with its jar gone", "DONE", () -> after(manager().turnOff("extra")));
        expect("turning it on says the jar is gone", "REFUSED jar_gone", () -> after(manager().turnOn("extra")));

        expect("off before closing", "DONE", () -> after(manager().turnOff("sample")));
        expect("only running mods keep a copy", List.of(), Driver::copiesOnDisk);
        expect("no copy is still open", 0L, Driver::openCopies);
        mc.options.save(); // drops the key of the mod that is off; run.sh checks it is back in the file at the end
    }

    /** With a world open: changes, backup and every way of failing. */
    private void world() throws Throwable {
        enterWorld();
        expect("sample from startup works", world(1, "one"), this::behaviour);
        put("sample2", "sample.jar");
        expect("reload with a backup", "DONE", () -> after(hotswap().reload(entry("sample"), true).get()));
        expect("version 2 works, version 1 is gone", world(2, "two"), this::behaviour);
        expect("one backup, with the world inside", true, () -> {
            try (Stream<Path> files = Files.list(Path.of("backups"))) {
                List<Path> zips = files.toList();
                try (var zip = new java.util.zip.ZipFile(zips.getFirst().toFile())) { return zips.size() == 1 && zip.getEntry("lab/level.dat") != null && zip.getEntry("lab/region/r.0.0.mca") != null; }
            }
        });
        int before = listeners();
        record Bad(String jar, String result) {}
        for (Bad bad : List.of(new Bad("sampleBadConstructor", "ROLLED_BACK failed"), new Bad("sampleBadSetup", "ROLLED_BACK failed"), new Bad("sampleHiddenEvent", "ROLLED_BACK startup_event"))) {
            put(bad.jar, "sample.jar");
            expect(bad.jar + " is undone", bad.result, () -> after(manager().reload("sample")));
            expect("version 2 is back whole after " + bad.jar, world(2, "two"), this::behaviour);
            expect("same number of listeners", before, Driver::listeners);
            expect("pressing its key still works", true, () -> {
                onClient(() -> { KeyMapping.set(com.mojang.blaze3d.platform.InputConstants.getKey("key.keyboard.g"), true); return null; });
                boolean works = behaviour().contains("key2");
                onClient(() -> { KeyMapping.set(com.mojang.blaze3d.platform.InputConstants.getKey("key.keyboard.g"), false); return null; });
                return works;
            });
        }
        put("sample1", "sample.jar");
        expect("going to an older version", "DONE", () -> after(manager().reload("sample")));
        expect("version 1 works", world(1, "one"), this::behaviour);
        expect("turn off", "DONE", () -> after(manager().turnOff("sample")));
        expect("nothing of it is left", "", this::behaviour);
        expect("turn on", "DONE", () -> after(manager().turnOn("sample")));
        expect("works", world(1, "one"), this::behaviour);
        expect("the server config is back too", true, () -> Files.exists(Loader.SERVER_CONFIGS.resolve("sample-server.toml")));
        expect("only the running version keeps a copy", List.of("sample.jar"), Driver::copiesOnDisk);

        int time = onServer(() -> server().getTickCount());
        Thread.sleep(1000);
        expect("the world goes on", true, () -> onServer(() -> server().getTickCount()) > time + 10);
        expect("open to LAN", true, () -> onClient(() -> server().publishServer(GameType.CREATIVE, false, 25599)));
        expect("no changes on LAN", "REFUSED lan", () -> after(manager().turnOff("sample")));
        leaveWorld();
        expect("allowed again on the title screen", "DONE", () -> after(manager().turnOff("sample")));
    }

    /** Everything that must be refused, checking that nothing moved. */
    private void refusals() throws Throwable {
        enterWorld();
        int before = listeners();
        List<String> mods = Loader.modIds();
        expect("mods with content cannot be turned off", "REFUSED content", () -> after(manager().turnOff("content")));
        expect("nor reloaded", "REFUSED content", () -> after(manager().reload("content")));
        expect("network messages", "REFUSED network", () -> after(manager().turnOff("network")));
        if (Loader.isLoaded("capability")) expect("things added to every player", "REFUSED content", () -> after(manager().turnOff("capability")));
        expect("work in the background", "REFUSED thread", () -> after(manager().turnOff("thread")));
        expect("a mod that others use", "REFUSED used_by", () -> after(manager().turnOff("base")));
        for (String id : List.of("minecraft", Loader.ID, "hotswap")) expect(id + " is protected", true, () -> after(manager().turnOff(id)).startsWith("REFUSED") && manager().blockers(id).contains(Reason.of("protected")));

        Map<String, String> none = Map.of();
        List<Jar> jars = new ArrayList<>(Loader.jars());
        jars.addAll(List.of(
                new Jar("widened", "", Map.of("META-INF/accesstransformer.cfg", "public net.minecraft.client.Minecraft fps\n"), "access_transformer"),
                new Jar("nested", "", Map.of("META-INF/jarjar/metadata.json", "{\"jars\":[]}"), "nested_jars"),
                new Jar("biomes", "", Map.of("data/biomes/worldgen/biome/x.json", "{}"), "world_data"),
                new Jar("dimensions", "", Map.of("data/biomes/dimension/x.json", "{}"), "world_data"),
                new Jar("modifiers", "", Map.of("data/biomes/" + Loader.ID + "/biome_modifier/x.json", "{}"), "world_data"),
                new Jar("two", "[[mods]]\nmodId=\"three\"\nversion=\"1\"\n", none, "several_mods"),
                new Jar("lonely", Loader.dependency("lonely", "missing", "required", "[1,)"), none, "missing_dependency"),
                new Jar("picky", Loader.dependency("picky", "base", "required", "[5,)"), none, "dependency_version")));
        for (Jar jar : jars) {
            expect("new jar: " + jar.name, "REFUSED " + jar.reason, () -> after(manager().load(zip(jar.name + ".jar", jar.name, jar.extra, jar.files))));
        }
        expect("it waits for a restart in the list", ModState.NEEDS_RESTART, () -> entry("mixed").state());
        expect("a file that is not a mod", "REFUSED not_a_mod", () -> {
            Path jar = MODS.resolve("plain.jar");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) { zip.putNextEntry(new ZipEntry("x")); }
            return after(manager().load(jar));
        });
        expect("a half downloaded jar", "REFUSED failed", () -> after(manager().load(Files.write(MODS.resolve("half.jar"), Arrays.copyOf(Files.readAllBytes(JARS.resolve("sample1.jar")), 900)))));

        if (Loader.isLoaded("novaqol")) wholeNovaQoL();
        expect("same mods", mods, Loader::modIds);
        expect("same number of listeners", before, Driver::listeners);
        expect("no copy left on disk", List.of(), Driver::copiesOnDisk);
        expect("no copy is still open", 0L, Driver::openCopies);
    }

    /** Only made for NeoForge. */
    private void wholeNovaQoL() {
        String novaqol = Loader.versionOf("novaqol");
        expect("whole NovaQoL is refused 20 times", "REFUSED content,network,startup_event", () -> {
            String result = null;
            for (int i = 0; i < 20; i++) {
                String now = after(i % 2 == 0 ? manager().reload("novaqol") : manager().turnOff("novaqol"));
                if (result != null && !result.equals(now)) return "changed: " + now;
                result = now;
            }
            return result;
        });
        expect("NovaQoL is untouched", novaqol, () -> Loader.versionOf("novaqol"));
    }

    /** Twenty reloads of one mod, looking for listeners added twice and for versions that stay in memory. */
    private void soak(String id) throws Throwable {
        enterWorld();
        reloadTwenty(id);
    }

    /** The same inside the pack, first seeing what a plain /reload does to JEI so nobody else is blamed for it. */
    private void packSoak() throws Throwable {
        enterWorld();
        Thread.sleep(5000);
        int items = jeiItems();
        onServer(() -> server().reloadResources(server().getPackRepository().getSelectedIds())).get();
        Thread.sleep(5000);
        int plain = jeiItems();
        results.add("info JEI items: " + items + " on entering, " + plain + " after a plain /reload");
        reloadTwenty("sample");
        Thread.sleep(5000);
        expect("JEI: same items after 20 reloads", plain, this::jeiItems);
        expect("JEI: recipe of the running version", 1, this::jeiRecipe);
    }

    private void reloadTwenty(String id) throws Throwable {
        Path[] versions = id.equals("sample") ? new Path[] {JARS.resolve("sample1.jar"), JARS.resolve("sample2.jar")}
                : new Path[] {JARS.resolve("novaqol1.jar"), JARS.resolve("novaqol2.jar")};
        int before = listeners();
        int keys = mc.options.keyMappings.length;
        List<WeakReference<ClassLoader>> loaders = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        long start = System.currentTimeMillis();
        for (int i = 0; i < 20; i++) {
            Files.copy(versions[(i + 1) % 2], MODS.resolve(id + ".jar"), StandardCopyOption.REPLACE_EXISTING);
            String result = after(manager().reload(id));
            if (!result.equals("DONE")) wrong.add(i + ": " + result);
            if (listeners() != before) wrong.add(i + ": listeners " + listeners() + " instead of " + before);
            if (mc.options.keyMappings.length != keys) wrong.add(i + ": keys " + mc.options.keyMappings.length);
            if (id.equals("sample")) {
                String seen = behaviour();
                if (!seen.equals(i % 2 == 0 ? world(2, "two") : world(1, "one"))) wrong.add(i + ": " + seen);
            }
            loaders.add(new WeakReference<>(Loader.classLoaderOf(id)));
        }
        results.add("info " + id + ": 20 reloads in " + (System.currentTimeMillis() - start) / 1000 + " s");
        expect(id + ": 20 reloads", List.of(), () -> wrong);
        if (id.equals("sample")) expect("sample: works once per tick", world(1, "one"), this::behaviour);
        expect(id + ": only the running version stays in memory", 1L, () -> {
            for (int i = 0; i < 30 && loaders.stream().filter(l -> l.get() != null).count() > 1; i++) {
                System.gc();
                Thread.sleep(200);
            }
            long alive = loaders.stream().filter(l -> l.get() != null).count();
            String dump = System.getProperty("hotswaptest.dump");
            if (alive > 1 && dump != null) {
                java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class).dumpHeap(Path.of(dump, id + ".hprof").toString(), true);
            }
            return alive;
        });
        expect("one copy on disk", List.of(id + ".jar"), Driver::copiesOnDisk);
    }

    // --- the experimental mode ---

    /** What a game without the mod answers, or the numbers its mixins change. A cow has the same parent as the pig and must not notice. */
    private String game() throws Exception {
        return onClient(() -> "speed " + new net.minecraft.world.entity.player.Abilities().getWalkingSpeed() + (mc.player == null ? "" : " x " + (mc.player.getBlockX() - mc.player.blockPosition().getX())
                + " pig " + new net.minecraft.world.entity.animal.Pig(net.minecraft.world.entity.EntityType.PIG, mc.level).displayFireAnimation()
                + " cow " + new net.minecraft.world.entity.animal.Cow(net.minecraft.world.entity.EntityType.COW, mc.level).displayFireAnimation()));
    }

    /** The same from inside the mod: its fields, interfaces, accessors, service, reload listener and a message to the server and back. */
    private String mixed() throws Throwable {
        ClassLoader loader = Loader.classLoaderOf("mixed");
        onClient(() -> loader.loadClass("mixed.Mixed").getMethod("send").invoke(null));
        Thread.sleep(1000);
        return onClient(() -> (String) loader.loadClass("mixed.Report").getMethod("read").invoke(null));
    }

    private static String mixedGame(int version) { return "speed " + version + "0.1 x " + version + "000 pig true cow false"; }

    private static String mixedReport(int version) {
        return "mark-service" + version + " ticks anonymous backpack" + version + ":true 4.5:0.42 hello>server" + version + ">client" + version + " true";
    }

    private static long backups() throws Exception {
        if (!Files.isDirectory(Path.of("backups"))) return 0;
        try (Stream<Path> zips = Files.list(Path.of("backups"))) { return zips.count(); }
    }

    /** A mod with mixins, a service, messages and a reload listener enters, changes, fails, leaves and comes back. */
    private void mixins() throws Throwable {
        String clean = "speed 0.1 x 0 pig false cow false";
        expect("the mode is on", true, dev.novaantonsito.hotswap.core.Experiment::isOn);
        int before = listeners();
        Path jar = put("mixed1", "mixed.jar");
        expect("enters from the menu", "DONE", () -> after(hotswap().load(jar, false).get()));
        expect("its mixins work in the menu", "speed 10.1", this::game);
        enterWorld();
        expect("and in a world", mixedGame(1), this::game);
        expect("seen from the mod", mixedReport(1), this::mixed);

        Path shares = put("shares", "shares.jar");
        expect("another mod for the same class has to wait", "ROLLED_BACK shares_class", () -> after(manager().load(shares)));
        enterWorld();
        expect("and the first one is untouched", mixedGame(1), this::game);

        put("mixed2", "mixed.jar");
        expect("version 2, asked for with a world open", "DONE", () -> after(hotswap().reload(entry("mixed"), true).get()));
        expect("the world was closed and copied first", "true 1", () -> (mc.level == null && server() == null) + " " + backups());
        enterWorld();
        expect("version 2 in a world", mixedGame(2), this::game);
        expect("seen from the mod", mixedReport(2), this::mixed);

        put("mixed3", "mixed.jar");
        expect("version 3 fails halfway and is undone", "ROLLED_BACK failed", () -> after(manager().reload("mixed")));
        enterWorld();
        expect("version 2 is back", mixedGame(2), this::game);
        expect("whole", mixedReport(2), this::mixed);

        expect("turn off", "DONE", () -> after(manager().turnOff("mixed")));
        expect("the menu is as it was", "speed 0.1", this::game);
        expect("same number of listeners", before, Driver::listeners);
        enterWorld();
        expect("the world is as it was", clean, this::game);
        put("mixed1", "mixed.jar");
        expect("turn on with a world open", "DONE", () -> after(manager().turnOn("mixed")));

        List<WeakReference<ClassLoader>> loaders = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        long start = System.currentTimeMillis();
        for (int i = 0; i < 20; i++) {
            int version = i % 2 == 0 ? 2 : 1;
            put("mixed" + version, "mixed.jar");
            String result = after(manager().reload("mixed"));
            if (!result.equals("DONE")) wrong.add(i + ": " + result);
            if (!game().equals("speed " + version + "0.1")) wrong.add(i + ": " + game());
            loaders.add(new WeakReference<>(Loader.classLoaderOf("mixed")));
        }
        results.add("info mixed: 20 reloads in " + (System.currentTimeMillis() - start) / 1000 + " s");
        expect("20 reloads", List.of(), () -> wrong);
        enterWorld();
        expect("still whole", mixedGame(1) + " " + mixedReport(1), () -> game() + " " + mixed());
        expect("a mod without mixins changes as always, in the world", "DONE true", () -> after(manager().reload("sample")) + " " + (mc.level != null));
        expect("its mixins are still there", mixedGame(1), this::game);
        leaveWorld();
        expect("only the running version stays in memory", 1L, () -> {
            for (int i = 0; i < 30 && loaders.stream().filter(l -> l.get() != null).count() > 1; i++) {
                System.gc();
                Thread.sleep(200);
            }
            String dump = System.getProperty("hotswaptest.dump");
            long alive = loaders.stream().filter(l -> l.get() != null).count();
            if (alive > 1 && dump != null) {
                java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class).dumpHeap(Path.of(dump, "mixed.hprof").toString(), true);
            }
            return alive;
        });
        expect("off", "DONE", () -> after(manager().turnOff("mixed")));
        expect("now the other one can", "DONE 1.0", () -> after(manager().load(shares)) + " " + new net.minecraft.world.entity.player.Abilities().getFlyingSpeed());
        expect("and leaves", "DONE 0.05", () -> after(manager().turnOff("shares")) + " " + new net.minecraft.world.entity.player.Abilities().getFlyingSpeed());
        expect("sample off", "DONE", () -> after(manager().turnOff("sample")));
        expect("no copy left on disk", List.of("hotswap-agent.jar"), Driver::copiesOnDisk);

        expect("content is still refused", "REFUSED content", () -> after(manager().load(put("content", "content.jar"))));
        expect("enums too", "REFUSED enum_extension", () -> after(manager().load(zip("enums.jar", "enums", "enumExtensions=\"x.json\"\n", Map.of()))));
    }

    /** The game started with the mod, so its mixins went in the usual way and stay. */
    private void startupMixins() throws Throwable {
        expect("nothing can be told apart anymore", "REFUSED mixins_at_startup,network,services,startup_event", () -> after(manager().turnOff("mixed")));
        put("mixed2", "mixed.jar");
        expect("nor updated", "REFUSED mixins_at_startup,network,services,startup_event", () -> after(manager().reload("mixed")));
        enterWorld();
        expect("it works as always", mixedGame(1), this::game);
        put("mixed3", "mixed.jar");
        expect("asked for with a world open", "REFUSED mixins_at_startup,network,services,startup_event", () -> after(manager().reload("mixed")));
        expect("which stays open", true, () -> mc.level != null);
        expect("another mod for the same class", "DONE 1.0", () -> after(manager().load(put("shares", "shares.jar"))) + " " + new net.minecraft.world.entity.player.Abilities().getFlyingSpeed());
        enterWorld();
        expect("does not break the first one", mixedGame(1), this::game);
        expect("off", "DONE 0.05", () -> after(manager().turnOff("shares")) + " " + new net.minecraft.world.entity.player.Abilities().getFlyingSpeed());
        enterWorld();
        expect("the first one is still whole", mixedGame(1), this::game);
    }

    /** The screens of the experimental mode. */
    private void mixinShots() throws Throwable {
        open(new ModsScreen(hotswap(), null));
        shot("m1-list");
        click("Experimental");
        shot("m2-experiment-on");
        click("Desactivar");
        shot("m3-experiment-off-next");
        click("Activar");
        click("Volver a la lista");
        enterWorld();
        put("mixed1", "mixed.jar");
        until("pending", 15, () -> !hotswap().pending().isEmpty());
        open(new ModsScreen(hotswap(), null));
        click("Sin cargar 1");
        until("the jar is read", 20, () -> buttons("Hacer copia y cargar") == 1);
        shot("m4-new");
        click("Hacer copia y cargar");
        settle();
        shot("m5-loaded");
        expect("loaded, with the world closed and copied", "1 true 1", () -> entry("mixed").version() + " " + (mc.level == null) + " " + backups());
        click("Mods");
        type("mixed");
        until("checked", 20, () -> buttons("Apagar") == 1);
        click("Apagar");
        shot("m6-menu-backup");
        click("Cancelar");
        enterWorld();
        open(new ModsScreen(hotswap(), null));
        type("mixed");
        until("checked again", 20, () -> buttons("Apagar") == 1);
        click("Apagar");
        shot("m7-world-backup");
        click("Seguir sin copia");
        settle();
        shot("m8-off");
        expect("the buttons turned it off", ModState.OFF, () -> entry("mixed").state());
        click("Registro");
        shot("m9-log");
        onClient(() -> { mc.getWindow().setWindowed(854, 480); return null; });
        Thread.sleep(1500);
        click("Mods");
        click("Experimental");
        shot("m10-small");
    }

    /**
     * Real mods, one group of jars after another: enter from the menu, open a world, play a moment, leave.
     * What was done is written at once, so that a game that dies tells which mod it was and the next one goes on from there.
     */
    private void realMixins() throws Throwable {
        Path done = Path.of(System.getProperty("hotswaptest.done"));
        for (String group : System.getProperty("hotswaptest.names", "").split(",")) {
            if (Files.exists(done) && Files.readAllLines(done).stream().anyMatch(line -> line.startsWith(group + " | "))) continue;
            String text = group + " | ";
            Files.writeString(done, text + "DIED\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            int before = listeners();
            List<String> ids = Loader.modIds();
            List<Path> jars = new ArrayList<>();
            for (String name : group.split("\\+")) jars.add(JARS.resolve(name + ".jar"));
            String result;
            try {
                Outcome outcome = manager().loadAll(jars);
                result = after(outcome) + " " + outcome.reasons().stream().map(r -> String.join(" ", r.args())).toList();
                if (outcome.done()) {
                    enterWorld();
                    inventory("real");
                    Thread.sleep(3000);
                    List<String> added = new ArrayList<>(Loader.modIds());
                    added.removeAll(ids);
                    for (int i = 0; i < 5 && !added.isEmpty(); i++) {
                        for (String id : List.copyOf(added)) {
                            Outcome off = manager().turnOff(id);
                            if (off.kind() == Outcome.Kind.REFUSED && i < 4) continue;
                            if (!off.done()) result += " | off " + id + ": " + after(off) + " " + off.reasons();
                            after(off);
                            added.remove(id);
                            added.retainAll(Loader.modIds());
                        }
                    }
                    if (mc.level != null) leaveWorld();
                    if (listeners() != before) result += " | listeners " + (listeners() - before);
                }
            } catch (Throwable t) {
                LOGGER.error("{}", group, t);
                result = "ERROR " + t;
            }
            List<String> lines = new ArrayList<>(Files.readAllLines(done));
            lines.set(lines.size() - 1, text + result.replace('\n', ' '));
            Files.write(done, lines);
            if (manager().isBroken() || result.contains(" off ") || result.startsWith("ERROR")) return;
        }
        Files.writeString(Path.of(done + ".end"), "");
    }

    /** Connected to a dedicated server, which has HotSwap installed too. */
    private void remote() throws Throwable {
        ServerData data = new ServerData("local", "127.0.0.1:25598", ServerData.Type.OTHER);
        onClient(() -> { ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(data.ip), data, false, null); return null; });
        until("connected", 60, () -> mc.player != null && mc.getOverlay() == null);
        expect("not on servers", "REFUSED multiplayer", () -> after(manager().turnOff("sample")));
        expect("sample untouched", ModState.ACTIVE, () -> entry("sample").state());
        open(new ModsScreen(hotswap(), null));
        shot("remote");
    }

    // --- pictures ---

    private void shot(String name) throws Exception {
        Thread.sleep(500);
        CompletableFuture<Void> saved = new CompletableFuture<>();
        onClient(() -> { Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(), m -> saved.complete(null)); return null; });
        saved.get();
    }

    private void open(net.minecraft.client.gui.screens.Screen screen) throws Exception {
        onClient(() -> { mc.setScreen(screen); return null; });
        Thread.sleep(200);
    }

    private static <T> void collect(net.minecraft.client.gui.components.events.GuiEventListener widget, Class<T> type, List<T> found) {
        if (type.isInstance(widget)) found.add(type.cast(widget));
        if (widget instanceof net.minecraft.client.gui.components.events.ContainerEventHandler parent) parent.children().forEach(child -> collect(child, type, found));
    }

    private <T> List<T> widgets(Class<T> type) {
        List<T> found = new ArrayList<>();
        collect(mc.screen, type, found);
        return found;
    }

    /** With the mouse, in the units the game gives a screen, since HotSwap's screens use units of their own. */
    private void clickAt(double x, double y) {
        var screen = mc.screen;
        double unit = (double) mc.getWindow().getGuiScaledWidth() / screen.width;
        if (!screen.mouseClicked(x * unit, y * unit, 0)) throw new IllegalStateException("Nothing to click at " + x + "," + y);
        screen.mouseReleased(x * unit, y * unit, 0);
    }

    private void click(String button) throws Exception {
        onClient(() -> {
            for (var b : widgets(net.minecraft.client.gui.components.Button.class)) {
                if (!b.visible || !b.getMessage().getString().startsWith(button)) continue;
                if (!b.active) throw new IllegalStateException(button + " cannot be pressed");
                clickAt(b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0);
                return null;
            }
            throw new IllegalStateException("No button " + button + " in " + mc.screen);
        });
        Thread.sleep(300);
    }

    private void type(String text) throws Exception {
        onClient(() -> {
            var box = widgets(net.minecraft.client.gui.components.EditBox.class).getFirst();
            clickAt(box.getX() + 3, box.getY() + 3);
            box.setValue("");
            for (char c : text.toCharArray()) mc.screen.charTyped(c, 0);
            return null;
        });
        Thread.sleep(400);
    }

    private long buttons(String text) throws Exception {
        return onClient(() -> widgets(net.minecraft.client.gui.components.Button.class).stream().filter(b -> b.visible && b.getMessage().getString().equals(text)).count());
    }

    private void settle() throws Exception {
        until("done", 90, () -> !hotswap().isBusy() && mc.getOverlay() == null);
        Thread.sleep(500);
    }

    /** Uses the screens as a player would, with the mouse and the keyboard, and takes pictures. */
    private String menuButton() throws Exception {
        var all = onClient(() -> widgets(net.minecraft.client.gui.components.AbstractWidget.class).stream().filter(w -> w.visible).toList());
        var own = all.stream().filter(w -> w instanceof net.minecraft.client.gui.components.SpriteIconButton && w.getMessage().getString().equals("HotSwap MOD")).findFirst().orElseThrow();
        var mods = all.stream().filter(w -> w.getMessage().getString().equals("Mods")).findFirst().orElseThrow();
        for (var w : all) if (w != own && w.getRectangle().overlaps(own.getRectangle())) return "over " + w.getMessage().getString();
        String place = own.getY() == mods.getY() && own.getX() >= mods.getRight() ? "right of Mods" : "at " + own.getRectangle();
        onClient(() -> { ((net.minecraft.client.gui.components.Button) own).onPress(); return null; });
        return place + (mc.screen instanceof ModsScreen ? ", opens the list" : ", opens " + mc.screen);
    }

    private void shots() throws Throwable {
        open(new TitleScreen());
        shot("1-title");
        expect("the button is next to Mods in the title", "right of Mods, opens the list", this::menuButton);
        open(new ModsScreen(hotswap(), null));
        for (var mod : hotswap().mods()) until(mod.id() + " checked", 60, () -> hotswap().blockers(mod.id()) != null);
        shot("2-list");
        click("Cambiables ahora");
        shot("3-free");
        expect("the filter leaves the free ones", List.of(1L, 0L), () -> List.of(buttons("Recargar"), buttons("Ver motivo")));
        click("Todos");
        String blocked = Loader.isLoaded("novaqol") ? "novaqol" : "content";
        type(blocked);
        expect("the search box finds it", List.of(0L, 1L), () -> List.of(buttons("Recargar"), buttons("Ver motivo")));
        click("Ver motivo");
        shot("4-blocked");
        expect("no buttons to change it", false, () -> onClient(() -> widgets(net.minecraft.client.gui.components.Button.class).stream()
                .anyMatch(b -> b.active && b.visible && List.of("Apagar", "Recargar").contains(b.getMessage().getString()))));
        click("Volver a la lista");
        type("");
        enterWorld();
        put("sample2", "sample-nuevo.jar");
        until("pending", 15, () -> !hotswap().pending().isEmpty());
        shot("5-toast");
        open(new PauseScreen(true));
        shot("6-pause");
        expect("the button is next to Mods in the pause menu", "right of Mods, opens the list", this::menuButton);
        open(new ModsScreen(hotswap(), null));
        click("Sin cargar 1");
        until("the jar is read", 20, () -> buttons("Hacer copia y cargar") == 1);
        shot("7-pending");
        click("Hacer copia y cargar");
        settle();
        shot("8-loaded");
        expect("the buttons loaded the new version", "2", () -> entry("sample").version());
        click("Mods");
        type("sample");
        until("checked again", 20, () -> buttons("Apagar") == 1);
        click("Apagar");
        shot("9-backup");
        click("Seguir sin copia");
        settle();
        shot("10-off");
        expect("the buttons turned it off", ModState.OFF, () -> entry("sample").state());
        put("content", "content-2.jar");
        until("pending", 15, () -> !hotswap().pending().isEmpty());
        type("");
        click("Sin cargar 1");
        until("the jar is read", 20, () -> buttons("Dejar para el reinicio") == 1);
        shot("11-blocked-jar");
        click("Dejar para el reinicio");
        settle();
        click("Registro");
        shot("12-log");
        expect("the log tells it", List.of("done", "done", "refused"), () -> hotswap().log().lines().stream().map(line -> line.step())
                .filter(step -> List.of("done", "refused", "failed", "broken").contains(step)).toList());
        click("Mods");
        shot("13-waiting");
        for (int[] size : new int[][] {{854, 480}, {1920, 1080}}) {
            onClient(() -> { mc.getWindow().setWindowed(size[0], size[1]); return null; });
            Thread.sleep(1500);
            shot("14-list-" + size[0]);
        }
    }

    // --- a pack of real mods ---

    /** How many listeners each mod has on the game bus, found by the module of whoever registered them. */
    private static Map<String, Integer> listenersByModule() throws Throwable {
        Map<String, Integer> counts = new TreeMap<>();
        for (var entry : Loader.gameListeners().entrySet()) {
            Object key = entry.getKey();
            Class<?> owner = key instanceof Class<?> c ? c : key instanceof java.lang.reflect.Method m ? m.getDeclaringClass() : key.getClass();
            counts.merge(String.valueOf(owner.getModule().getName()), entry.getValue().size(), Integer::sum);
        }
        return counts;
    }

    /**
     * Asks about every mod of the pack, then turns off, turns on and reloads each one that is said to
     * be free, and requests the change of each one that is not, looking for anything that moved.
     */
    private void pack() throws Throwable {
        open(new TitleScreen());
        shot("pack-1-title");
        enterWorld();
        inventory("pack-2-inventory");
        List<String> ids = Loader.modIds();
        Map<String, Integer> before = listenersByModule();
        List<String> free = new ArrayList<>();
        long slowest = 0;
        for (String id : ids) {
            long start = System.nanoTime();
            List<Reason> reasons = manager().blockers(id);
            slowest = Math.max(slowest, (System.nanoTime() - start) / 1_000_000);
            if (reasons.isEmpty()) free.add(id);
            results.add("mod  " + id + " | " + (reasons.isEmpty() ? "free" : reasons.stream()
                    .map(r -> r.key().substring("hotswap.reason.".length()) + (r.args().isEmpty() ? "" : r.args())).toList()));
        }
        results.add("info " + ids.size() + " mods, " + free.size() + " free, slowest check " + slowest + " ms");
        free.removeAll(List.of("hotswaptest"));

        List<String> moved = new ArrayList<>();
        for (String id : ids) {
            if (free.contains(id) || id.equals("hotswaptest")) continue;
            for (Outcome outcome : List.of(manager().turnOff(id), manager().reload(id))) if (outcome.kind() != Outcome.Kind.REFUSED) moved.add(id + " " + outcome.kind());
        }
        expect("blocked mods are refused", List.of(), () -> moved);
        expect("and nothing moved", before, Driver::listenersByModule);
        for (String id : free) {
            expect(id + ": off", "DONE", () -> after(manager().turnOff(id)));
            expect(id + ": gone", false, () -> Loader.isLoaded(id));
            expect(id + ": on", "DONE", () -> after(manager().turnOn(id)));
            expect(id + ": same listeners after off and on", before, Driver::listenersByModule);
            expect(id + ": reload", "DONE", () -> after(manager().reload(id)));
            expect(id + ": same listeners after reload", before, Driver::listenersByModule);
        }
        expect("same mods", ids, Loader::modIds);
        if (Loader.isLoaded("jei")) jei();
        inventory("pack-3-inventory-after");
        open(new ModsScreen(hotswap(), null));
        until("every mod checked", 120, () -> { for (String id : ids) if (hotswap().blockers(id) == null) return false; return true; });
        shot("pack-4-list");
        click("Cambiables ahora");
        shot("pack-4-list-free");
        click("Todos");
        for (String name : System.getProperty("hotswaptest.names", "").split(",")) {
            if (name.isEmpty()) continue;
            type(name);
            click("Ver motivo");
            shot("pack-5-" + name.replaceAll("\\W", ""));
            click("Volver a la lista");
        }
        onClient(() -> { mc.setScreen(null); return null; }); // the list pauses the game
        int time = onServer(() -> server().getTickCount());
        Thread.sleep(3000);
        expect("the world goes on", true, () -> onServer(() -> server().getTickCount()) > time + 30);
        leaveWorld();
    }

    private static final String[] INGREDIENTS = {"getIngredientManager", "getAllItemStacks"};

    private static Object jeiRuntime() throws Exception { return Class.forName("mezz.jei.common.Internal").getMethod("getJeiRuntime").invoke(null); }

    private static Object call(Object target, String name) throws Exception {
        for (var method : target.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 0) { method.setAccessible(true); return method.invoke(target); }
        }
        throw new NoSuchMethodException(name);
    }

    private int jeiItems() throws Exception {
        return onClient(() -> {
            Object at = jeiRuntime();
            for (String name : INGREDIENTS) at = call(at, name);
            return ((java.util.Collection<?>) at).size();
        });
    }

    /** What JEI says the recipe of the sample mod gives: its version, or -1 when JEI has no such recipe. */
    private int jeiRecipe() throws Exception {
        return onClient(() -> {
            Object recipes = call(jeiRuntime(), "getRecipeManager");
            Object crafting = Class.forName("mezz.jei.api.constants.RecipeTypes").getField("CRAFTING").get(null);
            for (var method : recipes.getClass().getMethods()) {
                if (!method.getName().equals("createRecipeLookup")) continue;
                method.setAccessible(true);
                Object lookup = method.invoke(recipes, crafting);
                for (Object holder : ((Stream<?>) call(lookup, "get")).toList()) {
                    var recipe = (net.minecraft.world.item.crafting.RecipeHolder<?>) holder;
                    if (recipe.id().toString().equals("sample:item")) return recipe.value().getResultItem(mc.level.registryAccess()).getCount();
                }
            }
            return -1;
        });
    }

    /** JEI makes its lists again after every reload; they must follow the mods and lose nothing. */
    private void jei() throws Throwable {
        Thread.sleep(3000);
        results.add("info JEI has " + jeiItems() + " items before a plain /reload");
        // A plain /reload, without HotSwap, is what the numbers are compared with.
        onServer(() -> server().reloadResources(server().getPackRepository().getSelectedIds())).get();
        Thread.sleep(6000);
        int items = jeiItems();
        results.add("info JEI has " + items + " items after a plain /reload");
        expect("JEI: recipe of version 1", 1, this::jeiRecipe);
        put("sample2", "sample.jar");
        expect("JEI: update the sample", "DONE", () -> after(manager().reload("sample")));
        Thread.sleep(6000);
        expect("JEI: recipe of version 2", 2, this::jeiRecipe);
        expect("JEI: same items", items, this::jeiItems);
        expect("JEI: turn off the sample", "DONE", () -> after(manager().turnOff("sample")));
        Thread.sleep(6000);
        expect("JEI: recipe gone", -1, this::jeiRecipe);
        expect("JEI: same items without the sample", items, this::jeiItems);
        expect("JEI: turn it on", "DONE", () -> after(manager().turnOn("sample")));
        Thread.sleep(6000);
        expect("JEI: recipe back", 2, this::jeiRecipe);

        var writer = new org.objectweb.asm.ClassWriter(0);
        writer.visit(65, 1, "plug/Plug", null, "java/lang/Object", null);
        writer.visitAnnotation("Lmezz/jei/api/JeiPlugin;", true).visitEnd();
        writer.visitEnd();
        Path jar = zip("plug.jar", "plug", "", Map.of());
        try (var files = java.nio.file.FileSystems.newFileSystem(jar)) {
            Files.createDirectory(files.getPath("plug"));
            Files.write(files.getPath("plug/Plug.class"), writer.toByteArray());
        }
        expect("JEI: a mod with a JEI plugin", "REFUSED plugin", () -> after(manager().load(jar)));
    }

    private void inventory(String name) throws Exception {
        onClient(() -> { mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player)); return null; });
        Thread.sleep(2500);
        CompletableFuture<Void> saved = new CompletableFuture<>();
        onClient(() -> { Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(), m -> saved.complete(null)); return null; });
        saved.get();
        onClient(() -> { mc.setScreen(null); return null; });
    }

    /** With the real Modrinth. {@code build-guide} may load live and {@code jade} does. */
    private void download() throws Throwable {
        var downloads = hotswap().downloads();
        open(new ModsScreen(hotswap(), null));
        click("Buscar");
        until("popular mods", 60, () -> !downloads.isSearching());
        shot("d1-popular");
        expect("a page of mods", 50, () -> downloads.rows().size());
        expect("scrolling to the end brings more", 100, () -> {
            onClient(() -> { mc.screen.mouseScrolled(mc.getWindow().getGuiScaledWidth() / 2.0, mc.getWindow().getGuiScaledHeight() / 2.0, 0, -1000); return null; });
            until("more", 60, () -> !downloads.isSearching() && downloads.rows().size() > 50);
            return downloads.rows().size();
        });
        for (String slug : System.getProperty("hotswaptest.names", "jade,jade-addons-forge").split(",")) {
            type(slug.replace('-', ' '));
            until("results", 60, () -> !downloads.isSearching() && !downloads.rows().isEmpty() && downloads.rows().getFirst().project().slug().equals(slug));
            var project = downloads.rows().getFirst().project();
            shot("d2-" + slug);
            click("Instalar");
            until("plan", 60, () -> !downloads.isBusy() && !(mc.screen instanceof dev.novaantonsito.hotswap.game.DownloadsScreen));
            shot("d3-" + slug);
            click("Descargar");
            until("installed", 120, () -> !downloads.isBusy() && mc.getOverlay() == null);
            shot("d4-" + slug);
            results.add("info " + slug + " | " + downloads.message().getString());
            expect(slug + " is marked as installed", true, () -> downloads.isInstalled(project));
        }
        expect("nobody asks about jars that were agreed to", List.of(), () -> { Thread.sleep(5000); return hotswap().pending(); });
        results.add("info mods | " + hotswap().mods().stream().map(m -> m.id() + " " + m.state()).toList());
        // An old version, to update it with a world open.
        enterWorld();
        open(new ModsScreen(hotswap(), null));
        click("Buscar");
        expect("updates are found", true, () -> {
            click("Novedades");
            until("updates", 60, () -> !downloads.isSearching() && !downloads.rows().isEmpty());
            return downloads.rows().getFirst().update() != null;
        });
        var old = downloads.rows().getFirst().update();
        shot("d5-updates");
        click("Actualizar");
        until("plan", 60, () -> !downloads.isBusy() && !(mc.screen instanceof dev.novaantonsito.hotswap.game.DownloadsScreen));
        shot("d6-confirm");
        click("Copiar el mundo y descargar");
        until("updated", 120, () -> !downloads.isBusy() && mc.getOverlay() == null);
        results.add("info update | " + downloads.message().getString() + " | " + hotswap().mods().stream().filter(m -> m.name().equals(old.project().title())).toList());
        expect("the world was copied first", 1L, () -> { try (Stream<Path> zips = Files.list(Path.of("backups"))) { return zips.count(); } });
        expect("the old jar is gone and the new one is there", "false true", () -> Files.exists(old.installed().jar()) + " " + Files.exists(MODS.resolve(old.version().fileName())));
        shot("d7-updated");
        click("Registro");
        shot("d8-log");
    }
}
