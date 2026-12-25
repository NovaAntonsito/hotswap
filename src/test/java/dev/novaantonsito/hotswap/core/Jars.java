package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Small jars and a set of rules made up for the tests. */
public final class Jars {
    public static final JarRules RULES = new JarRules() {
        @Override public String metadataPath() { return "mod.txt"; }
        @Override public List<StartupFile> startupFiles() { return List.of(new StartupFile("nested/", Reason.of("nested_jars"))); }
        @Override public Set<String> worldDataFolders() { return Set.of("worldgen/biome"); }
        @Override public Set<String> permanentCalls() { return Set.of("game/Items.register"); }
        @Override public Reason forbiddenType(String name) { return name.equals("game.Block") ? Reason.of("content") : null; }
        @Override public Reason annotation(String name) { return name.equals("viewer.Plugin") ? Reason.of("plugin", "Viewer") : null; }
    };

    private Jars() {}

    /** The description is {@code id version dependency...}, which FakePlatform reads. */
    public static Path write(Path jar, String description, Map<String, byte[]> files) throws IOException {
        Map<String, byte[]> all = new TreeMap<>(files);
        if (description != null) all.put("mod.txt", description.getBytes(StandardCharsets.UTF_8));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var file : all.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return jar;
    }

    interface Body { void write(MethodVisitor method); }

    static byte[] classWith(String name, String descriptor, Body body) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", descriptor, null, null);
        method.visitCode();
        body.write(method);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    static byte[] annotated(String annotation) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "mod/Main", null, "java/lang/Object", null);
        writer.visitAnnotation(annotation, false).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    static byte[] calling(String owner, String method) {
        return classWith("mod/Main", "()V", m -> m.visitMethodInsn(Opcodes.INVOKESTATIC, owner, method, "()V", false));
    }

    static byte[] methodReferenceTo(String owner, String method) {
        Handle bootstrap = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
                        + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);
        return classWith("mod/Main", "()V", m -> {
            m.visitInvokeDynamicInsn("run", "()Ljava/lang/Runnable;", bootstrap, Type.getMethodType("()V"),
                    new Handle(Opcodes.H_INVOKESTATIC, owner, method, "()V", false), Type.getMethodType("()V"));
            m.visitInsn(Opcodes.POP);
        });
    }
}
