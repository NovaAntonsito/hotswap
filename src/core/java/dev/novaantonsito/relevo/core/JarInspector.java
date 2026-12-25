package dev.novaantonsito.relevo.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Reads a jar without running any of its code and lists what would need a restart. */
public final class JarInspector {
    private final JarRules rules;

    public JarInspector(JarRules rules) { this.rules = rules; }

    /** Empty when nothing in the jar stops it from being loaded or unloaded live. */
    public List<Reason> inspect(Path jar) throws IOException {
        Set<Reason> reasons = new LinkedHashSet<>();
        Set<String> types = new TreeSet<>();
        Set<String> own = new TreeSet<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            if (zip.getEntry(rules.metadataPath()) == null) return List.of(Reason.of("not_a_mod"));
            for (ZipEntry entry : (Iterable<ZipEntry>) zip.stream().map(ZipEntry.class::cast)::iterator) {
                String name = entry.getName();
                if (entry.isDirectory()) continue;
                for (JarRules.StartupFile file : rules.startupFiles()) {
                    if (name.startsWith(file.prefix())) reasons.add(file.reason());
                }
                if (isWorldData(name)) reasons.add(Reason.of("world_data"));
                if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        ClassReader reader = new ClassReader(in.readAllBytes());
                        own.add(reader.getClassName().replace('/', '.'));
                        collect(reader, types, reasons);
                    } catch (RuntimeException e) {
                        throw new IOException("Unreadable class " + name, e);
                    }
                }
            }
        }
        types.removeAll(own);
        for (String type : types) {
            Reason reason = rules.forbiddenType(type);
            if (reason != null) reasons.add(reason);
        }
        return new ArrayList<>(reasons);
    }

    private boolean isWorldData(String name) {
        if (!name.startsWith("data/")) return false;
        int namespaceEnd = name.indexOf('/', 5);
        if (namespaceEnd < 0) return false;
        String rest = name.substring(namespaceEnd + 1);
        return rules.worldDataFolders().stream().anyMatch(folder -> rest.startsWith(folder + "/"));
    }

    private void collect(ClassReader reader, Set<String> types, Set<Reason> reasons) {
        // Every class a class file names is in its constant pool, either as a class or inside a descriptor.
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset == 0) continue;
            int tag = reader.readByte(offset - 1);
            if (tag == 7) {
                addType(types, Type.getObjectType(reader.readUTF8(offset, buffer)));
            } else if (tag == 12) {
                addDescriptor(types, reader.readUTF8(offset + 2, buffer));
            } else if (tag == 16) {
                addDescriptor(types, reader.readUTF8(offset, buffer));
            }
        }
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                addDescriptor(types, descriptor);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                        call(owner, method);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String method, String desc, Handle bootstrap, Object... args) {
                        for (Object arg : args) if (arg instanceof Handle h) call(h.getOwner(), h.getName());
                    }

                    private void call(String owner, String method) {
                        String call = owner + "." + method;
                        if (rules.permanentCalls().contains(call)) {
                            reasons.add(Reason.of("permanent_call", owner.substring(owner.lastIndexOf('/') + 1) + "." + method));
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private static void addDescriptor(Set<String> types, String descriptor) {
        if (descriptor.startsWith("(")) {
            Type method = Type.getMethodType(descriptor);
            for (Type argument : method.getArgumentTypes()) addType(types, argument);
            addType(types, method.getReturnType());
        } else {
            addType(types, Type.getType(descriptor));
        }
    }

    private static void addType(Set<String> types, Type type) {
        if (type.getSort() == Type.ARRAY) type = type.getElementType();
        if (type.getSort() == Type.OBJECT) types.add(type.getClassName());
    }
}
