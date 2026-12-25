package dev.novaantonsito.hotswap.neoforge.graft;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import cpw.mods.cl.JarModuleFinder;
import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.JarMetadata;
import cpw.mods.jarhandling.LazyJarMetadata;
import cpw.mods.jarhandling.SecureJar;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.NeedsRestartException;
import dev.novaantonsito.hotswap.core.Reason;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;

/**
 * A mod with its mixins, services and the jars it has inside, on top of a game that is already running.
 * <p>
 * Mixin works out how each class of the game should look, and {@link GraftPlan} splits that into something Java
 * accepts in a loaded class. All the classes change in one operation, so either every mixin is in or none is.
 */
public final class Graft {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicInteger NEXT = new AtomicInteger();
    /** The grafts whose mixins are in the game now. Only touched while the game is paused. */
    private static final List<Graft> APPLIED = new ArrayList<>();

    private final String id = "g" + NEXT.getAndIncrement();
    private final List<ModFile> files = new ArrayList<>();
    private final List<SecureJar> jars = new ArrayList<>();
    private final List<Path> paths = new ArrayList<>();
    /** Jars taken out of the mod, which are deleted when it goes. */
    private final List<Path> unpacked = new ArrayList<>();
    private final List<String> configs = new ArrayList<>();
    private final Map<String, String> modOfConfig = new HashMap<>();
    private final Map<String, byte[]> classes = new HashMap<>();
    private final Set<String> mixinPackages = new LinkedHashSet<>();
    /** What Java had for each class of the game before the mod. */
    private final Map<String, byte[]> before = new LinkedHashMap<>();
    private final Set<String> lent = new LinkedHashSet<>();
    private ModuleLayer layer;
    private boolean planned;

    final GraftPlan plan = new GraftPlan(id, classes);
    final Map<String, Links.AddedFields> extras = new HashMap<>();
    Loader loader;

    private Graft() {}

    /** Rewrites the classes of the mod as it reads them, and defines the companions. */
    final class Loader extends ModuleClassLoader {
        Loader(Configuration configuration, List<ModuleLayer> below) {
            super("hotswap-" + id, configuration, below);
            setFallbackClassLoader(GameCode.LOADER);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            byte[] bytes = plan.define.get(name.replace('.', '/'));
            if (bytes == null) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> known = findLoadedClass(name);
                return known != null ? known : defineClass(name, bytes, 0, bytes.length);
            }
        }

        @Override
        protected byte[] maybeTransformClassBytes(byte[] bytes, String name, String context) {
            if (bytes.length == 0) return bytes;
            String internal = name.replace('.', '/');
            try {
                return plan.modClass(internal, classes.getOrDefault(internal, bytes));
            } catch (GraftPlan.UnsupportedMixinException e) {
                throw new LinkageError(e.getMessage(), e);
            }
        }
    }

    // --- reading ---

    /** Reads the jar and the ones inside it that the game does not have. Runs none of their code and changes nothing. */
    public static Graft read(Path jar) throws Exception {
        Graft graft = new Graft();
        try {
            graft.add(jar, true);
            graft.makeLayer();
            return graft;
        } catch (Throwable t) {
            graft.closeFiles();
            throw t;
        }
    }

    private void add(Path jar, boolean root) throws Exception {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            JarContents contents = JarContents.of(jar);
            if (zip.getEntry("META-INF/neoforge.mods.toml") != null) {
                ModFile[] file = new ModFile[1];
                SecureJar secure = SecureJar.from(contents, new Metadata(contents, () -> file[0].getModFileInfo().moduleName()));
                file[0] = new ModFile(secure, ModFileParser::modsTomlParser, ModFileDiscoveryAttributes.DEFAULT);
                boolean readable = file[0].identifyMods() && !file[0].getModInfos().isEmpty();
                if (!readable || (!root && ModList.get().isLoaded(file[0].getModInfos().getFirst().getModId()))) {
                    secure.close();
                    if (!readable) throw new IllegalArgumentException("No mod in " + jar.getFileName());
                    return;
                }
                jars.add(secure);
                files.add(file[0]);
                file[0].identifyLanguage();
                file[0].setScanResult(file[0].compileContent(), null);
                for (ModFileParser.MixinConfig config : file[0].getMixinConfigs()) {
                    if (config.config().isBlank()) continue;
                    configs.add(config.config());
                    modOfConfig.put(config.config(), file[0].getModInfos().getFirst().getModId());
                }
            } else {
                String name = JarMetadata.from(contents).name();
                if (below().stream().anyMatch(l -> l.findModule(name).isPresent()) || jars.stream().anyMatch(j -> j.name().equals(name))) return;
                jars.add(SecureJar.from(contents, new Metadata(contents, () -> name)));
            }
            paths.add(jar);
            addConfigsOfManifest(zip);
            ZipEntry inside = zip.getEntry("META-INF/jarjar/metadata.json");
            if (inside == null) return;
            try (var in = new InputStreamReader(zip.getInputStream(inside), StandardCharsets.UTF_8)) {
                for (JsonElement entry : JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("jars")) {
                    add(unpack(zip, entry.getAsJsonObject().get("path").getAsString()), false);
                }
            }
        }
    }

    private void addConfigsOfManifest(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) return;
        try (InputStream in = zip.getInputStream(entry)) {
            String names = new Manifest(in).getMainAttributes().getValue("MixinConfigs");
            if (names == null) return;
            for (String name : names.split(",")) if (!name.isBlank() && !configs.contains(name.strip())) configs.add(name.strip());
        }
    }

    private Path unpack(ZipFile zip, String path) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) throw new IOException(path + " is missing");
        // The folder of this session, which the next one cleans up if the game does not get to do it.
        Path folder = Files.createDirectories(FMLPaths.GAMEDIR.get().resolve(".hotswap").resolve(Long.toString(ProcessHandle.current().pid())));
        Path jar = folder.resolve(id + "-" + unpacked.size() + "-" + path.substring(path.lastIndexOf('/') + 1));
        unpacked.add(jar);
        try (InputStream in = zip.getInputStream(entry)) {
            Files.copy(in, jar);
        }
        return jar;
    }

    private void makeLayer() throws Exception {
        ModuleLayer game = Graft.class.getModule().getLayer();
        List<ModuleLayer> below = below();
        Configuration configuration = game.configuration().resolve(JarModuleFinder.of(jars.toArray(SecureJar[]::new)), ModuleFinder.of(),
                jars.stream().map(SecureJar::name).toList());
        loader = new Loader(configuration, below);
        ModuleLayer.Controller controller = ModuleLayer.defineModules(configuration, List.of(game), module -> loader);
        layer = controller.layer();
        for (Module own : layer.modules()) {
            for (ModuleLayer other : below) for (Module module : other.modules()) if (!module.getName().equals(own.getName())) controller.addReads(own, module);
            for (Module module : layer.modules()) controller.addReads(own, module);
            try {
                Internals.call(Module.class, own, "implAddReads", loader.getUnnamedModule()); // where the companions are
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
    }

    /** The layers of the game. ModuleClassLoader looks in the ones it is given, but not in their parents. */
    private static List<ModuleLayer> below() {
        Set<ModuleLayer> all = new LinkedHashSet<>();
        ArrayDeque<ModuleLayer> queue = new ArrayDeque<>(List.of(Graft.class.getModule().getLayer()));
        while (!queue.isEmpty()) {
            ModuleLayer next = queue.poll();
            if (all.add(next)) queue.addAll(next.parents());
        }
        return List.copyOf(all);
    }

    /** As in PreparedMod, an open module that declares no dependencies, but with its services. */
    private static final class Metadata extends LazyJarMetadata {
        private final JarContents contents;
        private final Supplier<String> name;

        Metadata(JarContents contents, Supplier<String> name) {
            this.contents = contents;
            this.name = name;
        }

        @Override
        public String name() { return name.get(); }

        @Override
        public String version() { return null; }

        @Override
        protected ModuleDescriptor computeDescriptor() {
            Set<String> packages = contents.getPackagesExcluding("assets", "data");
            ModuleDescriptor.Builder builder = ModuleDescriptor.newOpenModule(name()).packages(packages);
            List<Module> java = ModuleLayer.boot().modules().stream().filter(m -> m.getName().startsWith("java.")).toList();
            for (Module module : java) if (!module.getName().equals("java.base")) builder.requires(module.getName());
            for (SecureJar.Provider provider : contents.getMetaInfServices()) {
                String service = provider.serviceName();
                String home = service.substring(0, Math.max(0, service.lastIndexOf('.')));
                boolean known = packages.contains(home) || java.stream().anyMatch(m -> m.isExported(home));
                if (known && !provider.providers().isEmpty()) builder.provides(service, provider.providers());
            }
            return builder.build();
        }
    }

    /** The mod first, then the ones that came inside it. */
    public List<ModFile> files() { return files; }

    /** Where the jars that came inside this one are. */
    public List<Path> inside() { return paths.subList(1, paths.size()); }

    public ModuleLayer layer() { return layer; }

    public Collection<Module> modules() { return layer.modules(); }

    public ClassLoader loader() { return loader; }

    // --- questions of the links ---

    Class<?> type(String internal) throws ClassNotFoundException { return Class.forName(internal.replace('/', '.'), true, loader); }

    /** The class of the game that got this interface and that {@code type} is, or null. */
    String targetWith(Class<?> type, Class<?> added) {
        Set<String> targets = plan.addedInterfaces.get(added.getName().replace('.', '/'));
        return targets == null ? null : closest(type, targets);
    }

    private static String closest(Class<?> type, Set<String> targets) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) if (targets.contains(c.getName().replace('.', '/'))) return c.getName().replace('.', '/');
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                String found = closest(i, targets);
                if (found != null) return found;
            }
        }
        return null;
    }

    // --- changes, always with the game paused ---

    /** Puts the mixins in. After an error nothing changed in the game. */
    public void apply() throws Throwable {
        if (!planned) {
            Links.GRAFTS.put(id, this);
            readClasses();
            try {
                if (!configs.isEmpty()) plan();
            } catch (GraftPlan.UnsupportedMixinException e) {
                LOGGER.warn("The mixins of {} cannot change a running game: {}", files.getFirst().getFileName(), e.getMessage());
                throw new NeedsRestartException(Reason.of("mixin_unsupported", e.getMessage()));
            }
            prepareCompanions();
            planned = true;
        }
        refuseShared();
        GameCode.redefine(plan.redefine);
        APPLIED.add(this);
    }

    /** Takes the mixins out. Does nothing if they are not in. */
    public void undo() throws Throwable {
        if (!APPLIED.contains(this)) return;
        GameCode.redefine(before);
        APPLIED.remove(this);
    }

    /** Two mods over the same class would each undo the work of the other. */
    private void refuseShared() throws NeedsRestartException {
        for (Graft other : APPLIED) {
            if (!Collections.disjoint(other.before.keySet(), before.keySet())) {
                throw new NeedsRestartException(Reason.of("shares_class", other.files.getFirst().getModInfos().getFirst().getDisplayName()));
            }
        }
    }

    /** Classes of the game that should call this mod and do not, or the other way round. Looks at what Java really has. */
    public List<String> wrong(boolean in) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (var entry : plan.redefine.entrySet()) {
            int expected = in ? links(entry.getValue()) : 0;
            Class<?> type = Class.forName(entry.getKey().replace('/', '.'), false, GameCode.LOADER);
            if (links(GameCode.current(type)) != expected) wrong.add(type.getSimpleName());
        }
        return wrong;
    }

    private int links(byte[] bytes) {
        int links = 0;
        for (MethodNode method : GameCode.node(bytes).methods) {
            for (AbstractInsnNode code : method.instructions) {
                if (code instanceof InvokeDynamicInsnNode link && link.bsm.getOwner().equals(GraftPlan.LINKS) && link.bsmArgs[0].equals(id)) links++;
            }
        }
        return links;
    }

    private void readClasses() throws IOException {
        for (Path path : paths) {
            try (ZipFile zip = new ZipFile(path.toFile())) {
                for (ZipEntry entry : Collections.list(zip.entries())) {
                    String name = entry.getName();
                    if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                    try (InputStream in = zip.getInputStream(entry)) {
                        classes.put(name.substring(0, name.length() - ".class".length()), in.readAllBytes());
                    }
                }
            }
        }
    }

    /** Java checks and links the code of the mod before the game is touched. */
    private void prepareCompanions() throws Throwable {
        for (String name : classes.keySet()) if (mixinPackages.stream().anyMatch(p -> name.startsWith(p + "/"))) plan.opened.add(name);
        plan.opened.addAll(plan.generated);
        for (String name : plan.generated) plan.define.put(name, plan.modClass(name, classes.get(name)));
        plan.zeros.forEach((target, zeros) -> extras.put(target, new Links.AddedFields(zeros)));
        for (var entry : plan.companions.entrySet()) {
            for (Method method : type(entry.getValue()).getDeclaredMethods()) {
                if (method.getName().equals("initialize$graft")) extras.get(entry.getKey()).initialize = Internals.anywhere().unreflect(method);
            }
        }
    }

    /** Asks Mixin for every class it would change, and then makes it forget the mod: no other class may get its mixins on its own. */
    private void plan() throws Throwable {
        Thread thread = Thread.currentThread();
        ClassLoader context = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        Object transformer = GameCode.mixins();
        Object processor = Internals.get(transformer.getClass(), transformer, "processor");
        List<Object> active = Internals.get(processor.getClass(), processor, "configs");
        List<Object> others = List.copyOf(active);
        Set<String> targets = new TreeSet<>();
        try {
            List<Object> mine = select(processor, active, others);
            for (Object config : mine) targets.addAll(((IMixinConfig) config).getTargets());
            Map<String, byte[]> raw = new LinkedHashMap<>();
            Map<String, ClassNode> mixed = new LinkedHashMap<>();
            lendPackages();
            // With the new mixins in sight the game would get them the usual way, which cannot be undone.
            active.removeAll(mine);
            for (String target : targets) if (!classes.containsKey(target.replace('.', '/'))) ClassTree.gameClass(target.replace('.', '/'));
            active.addAll(mine);
            for (String target : targets) {
                String name = target.replace('.', '/');
                if (classes.containsKey(name)) {
                    mixOwn(target, name);
                    continue;
                }
                try (InputStream in = GameCode.LOADER.getResourceAsStream(name + ".class")) {
                    if (in != null) raw.put(name, in.readAllBytes());
                }
                if (raw.containsKey(name) && ClassTree.gameClass(name) == null) throw new GraftPlan.UnsupportedMixinException("cannot load " + target);
            }
            for (var entry : raw.entrySet()) {
                ClassNode node = GameCode.node(GameCode.transform(entry.getKey().replace('/', '.'), entry.getValue()));
                mixed.put(entry.getKey(), node);
                generate(node);
            }
            takeBackPackages();
            forget(processor, active, others, targets);
            // The base is what Java really has, so the shape of the class always matches.
            for (String name : raw.keySet()) before.put(name, GameCode.current(ClassTree.gameClass(name)));
            refuseShared();
            for (String name : raw.keySet()) plan.add(GameCode.node(before.get(name)), mixed.get(name));
            plan.reader = name -> {
                byte[] bytes = GameCode.current(ClassTree.gameClass(name));
                before.put(name, bytes);
                return GameCode.node(bytes);
            };
            plan.build();
            plan.warnings.forEach(warning -> LOGGER.warn("{}", warning));
        } finally {
            takeBackPackages();
            forget(processor, active, others, targets);
            thread.setContextClassLoader(context);
        }
    }

    private List<Object> select(Object processor, List<Object> active, List<Object> others) throws Throwable {
        Class<?> mixinConfig = Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig");
        for (String config : configs) Mixins.addConfiguration(config);
        for (var added : Mixins.getConfigs()) {
            if (!configs.contains(added.getName())) continue;
            IMixinConfig config = added.getConfig();
            Internals.set(mixinConfig, config, "required", false); // that a target is already loaded is no error here
            if (modOfConfig.containsKey(added.getName())) config.decorate(FabricUtil.KEY_MOD_ID, modOfConfig.get(added.getName()));
            mixinPackages.add(config.getMixinPackage().replace('.', '/'));
        }
        Internals.call(processor.getClass(), processor, "select", MixinEnvironment.getCurrentEnvironment());
        return active.stream().filter(config -> !others.contains(config)).toList();
    }

    /** A class of the mod itself has not loaded yet, so Mixin changes it the usual way. */
    private void mixOwn(String target, String name) throws Throwable {
        byte[] bytes;
        try {
            bytes = GameCode.transform(target, classes.get(name));
        } catch (RuntimeException e) {
            // Needs another mod that is not here. As after a restart, that class never gets to load.
            LOGGER.warn("{} is left without its mixins: {}", target, e.toString());
            return;
        }
        classes.put(name, bytes);
        generate(GameCode.node(bytes));
    }

    /** Mixin makes up a class for each anonymous one of a mixin. They become classes of the mod. */
    private void generate(ClassNode node) throws Throwable {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode code : method.instructions) {
                String name = code instanceof TypeInsnNode type ? type.desc : code instanceof MethodInsnNode call ? call.owner : null;
                if (name == null || !name.matches(".*\\$[0-9a-f]{32}") || classes.containsKey(name) || GameCode.LOADER.getLoadedClass(name.replace('/', '.')) != null) continue;
                byte[] bytes = GameCode.mixins().generateClass(MixinEnvironment.getCurrentEnvironment(), name.replace('/', '.'));
                if (bytes == null) continue;
                classes.put(name, bytes);
                plan.generated.add(name);
                generate(GameCode.node(bytes));
            }
        }
    }

    // --- what the loader and Mixin remember ---

    /** ModLauncher reads classes of the mod to work out stack frames. It knows where they are only meanwhile. */
    private void lendPackages() throws Throwable {
        Map<String, ClassLoader> loaders = Internals.get(ModuleClassLoader.class, GameCode.LOADER, "parentLoaders");
        for (String name : classes.keySet()) {
            int end = name.lastIndexOf('/');
            String home = end < 0 ? "" : name.substring(0, end).replace('/', '.');
            if (!home.startsWith("net.minecraft") && loaders.putIfAbsent(home, loader) == null) lent.add(home);
        }
    }

    private void takeBackPackages() throws Throwable {
        Internals.<Map<String, ClassLoader>>get(ModuleClassLoader.class, GameCode.LOADER, "parentLoaders").keySet().removeAll(lent);
        lent.clear();
        Class<?> writer = Class.forName("cpw.mods.modlauncher.TransformerClassWriter");
        for (var field : writer.getDeclaredFields()) {
            if (!Map.class.isAssignableFrom(field.getType()) || !Modifier.isStatic(field.getModifiers())) continue;
            Internals.<Map<String, ?>>get(writer, null, field.getName()).keySet().removeIf(classes::containsKey);
        }
    }

    private void forget(Object processor, List<Object> active, List<Object> others, Set<String> targets) throws Throwable {
        String home = "org.spongepowered.asm.mixin.transformer.";
        active.removeIf(config -> !others.contains(config));
        Internals.<List<Object>>get(processor.getClass(), processor, "pendingConfigs").removeIf(config -> configs.contains(((IMixinConfig) config).getName()));
        Mixins.getConfigs().removeIf(config -> configs.contains(config.getName()));
        Internals.<Set<String>>get(Mixins.class, null, "registeredConfigs").removeAll(configs);
        Internals.<Map<String, ?>>get(Class.forName(home + "Config"), null, "allConfigs").keySet().removeAll(configs);
        Internals.<Set<String>>get(Class.forName(home + "MixinConfig"), null, "globalMixinList").removeIf(name -> classes.containsKey(name.replace('.', '/')));
        // The names of the anonymous classes stay tied to the old mixin: the next version would get the ones of this one.
        Class<?> generator = Class.forName(home + "InnerClassGenerator");
        Object extensions = Internals.get(processor.getClass(), processor, "extensions");
        for (Object each : Internals.<List<?>>get(extensions.getClass(), extensions, "generators")) {
            if (each.getClass() != generator) continue;
            Internals.<Map<String, String>>get(generator, each, "innerClassNames").values().removeIf(plan.generated::contains);
            Internals.<Map<String, ?>>get(generator, each, "innerClasses").keySet().removeIf(plan.generated::contains);
            Object nests = Internals.get(generator, each, "nestHostCoprocessor");
            Internals.<Map<String, Set<String>>>get(nests.getClass(), nests, "nestHosts").values().forEach(members -> members.removeAll(plan.generated));
        }
        Internals.<Map<String, ?>>get(Class.forName(home + "ClassInfo"), null, "cache").keySet()
                .removeIf(name -> name != null && (classes.containsKey(name) || targets.contains(name.replace('/', '.'))));
    }

    // --- end ---

    /** After the mod left for good, or when it is not going to start. */
    public void close() {
        Links.GRAFTS.remove(id);
        closeFiles();
    }

    private void closeFiles() {
        for (SecureJar jar : jars) {
            try {
                jar.close();
            } catch (IOException e) {
                LOGGER.warn("Could not close {}", jar.name(), e);
            }
        }
        for (Path jar : unpacked) {
            try {
                Files.deleteIfExists(jar);
            } catch (IOException e) {
                // The next session tries again.
            }
        }
    }
}
