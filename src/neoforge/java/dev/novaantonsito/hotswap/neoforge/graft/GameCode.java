package dev.novaantonsito.hotswap.neoforge.graft;

import cpw.mods.modlauncher.TransformingClassLoader;
import dev.novaantonsito.hotswap.core.Internals;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

/** The classes of the game that is running: reading them as they are now and changing them. */
final class GameCode {
    private static final String AGENT = "hotswap-agent.jar";
    private static final int ATTACH_SECONDS = 30;
    static final TransformingClassLoader LOADER = (TransformingClassLoader) GameCode.class.getClassLoader();

    private static Instrumentation instrumentation;

    private GameCode() {}

    static Instrumentation instrumentation() {
        if (instrumentation == null) throw new IllegalStateException("No agent");
        return instrumentation;
    }

    /** Gets from Java the permission to change loaded classes. */
    static void attach(Path folder) throws Exception {
        byte[] agent;
        try (InputStream in = GameCode.class.getResourceAsStream("/" + AGENT)) {
            if (in == null) throw new IOException(AGENT + " is missing");
            agent = in.readAllBytes();
        }
        // Java keeps the jar open, so another running game may be using the same one.
        Path jar = Files.createDirectories(folder.toAbsolutePath()).resolve(AGENT);
        if (!Files.isRegularFile(jar) || !Arrays.equals(Files.readAllBytes(jar), agent)) Files.write(jar, agent);
        String java = File.separatorChar == '\\' ? "java.exe" : "java";
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(), "-cp", jar.toString(),
                "dev.novaantonsito.hotswap.agent.Attach", Long.toString(ProcessHandle.current().pid()), jar.toString());
        builder.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"));
        Process process = builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(ATTACH_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("Java did not answer in " + ATTACH_SECONDS + " seconds");
        }
        if (process.exitValue() != 0) throw new IOException("This Java does not take agents: " + process.exitValue());
        instrumentation = (Instrumentation) ClassLoader.getSystemClassLoader().loadClass("dev.novaantonsito.hotswap.agent.Agent").getField("instrumentation").get(null);
        if (instrumentation == null || !instrumentation.isRedefineClassesSupported() || !instrumentation.isRetransformClassesSupported()) {
            throw new IOException("This Java does not change loaded classes");
        }
    }

    /** The bytes Java has for a class right now, whoever changed them. */
    static byte[] current(Class<?> type) throws Exception {
        byte[][] seen = new byte[1][];
        ClassFileTransformer reader = new ClassFileTransformer() {
            @Override
            public byte[] transform(Module module, ClassLoader loader, String name, Class<?> loaded, ProtectionDomain domain, byte[] bytes) {
                if (loaded == type) seen[0] = bytes.clone();
                return null;
            }
        };
        instrumentation().addTransformer(reader, true);
        try {
            instrumentation().retransformClasses(type);
        } finally {
            instrumentation().removeTransformer(reader);
        }
        return seen[0];
    }

    /** Java takes all of them or none. */
    static void redefine(Map<String, byte[]> classes) throws Exception {
        if (classes.isEmpty()) return;
        List<ClassDefinition> definitions = new ArrayList<>();
        for (var entry : classes.entrySet()) definitions.add(new ClassDefinition(Class.forName(entry.getKey().replace('/', '.'), false, LOADER), entry.getValue()));
        instrumentation().redefineClasses(definitions.toArray(ClassDefinition[]::new));
    }

    /** What the game would do to these bytes when loading the class: access transformers, mixins and the rest. */
    static byte[] transform(String name, byte[] raw) throws Throwable {
        return Internals.call(TransformingClassLoader.class, LOADER, "maybeTransformClassBytes", raw, name, null);
    }

    static ClassNode node(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        return node;
    }

    static IMixinTransformer mixins() { return (IMixinTransformer) MixinEnvironment.getCurrentEnvironment().getActiveTransformer(); }
}
