package dev.novaantonsito.hotswap.neoforge.graft;

import dev.novaantonsito.hotswap.core.Internals;
import java.io.InputStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

/** Questions about classes, without loading the ones of the mod. */
final class ClassTree {
    private ClassTree() {}
    private record Parents(String parent, List<String> interfaces, boolean added) {}
    private static final Map<String, Parents> SEEN = new ConcurrentHashMap<>();

    static Class<?> gameClass(String internal) {
        try { return Class.forName(internal.replace('/', '.'), false, GameCode.LOADER); } catch (ClassNotFoundException | LinkageError e) { return null; }
    }

    private static Parents parents(String c, Map<String, byte[]> isMod) {
        byte[] b = isMod.get(c);
        if (b != null) return read(b);
        return SEEN.computeIfAbsent(c, k -> {
            try (InputStream in = GameCode.LOADER.getResourceAsStream(k + ".class")) { if (in != null) return read(in.readAllBytes()); } catch (Exception e) { /* the JVM knows */ }
            Class<?> x = gameClass(k);
            if (x == null) return new Parents("java/lang/Object", List.of(), false);
            List<String> i = new ArrayList<>();
            for (Class<?> y : x.getInterfaces()) i.add(Type.getInternalName(y));
            return new Parents(x.getSuperclass() == null ? "java/lang/Object" : Type.getInternalName(x.getSuperclass()), i, x.isInterface());
        });
    }
    static String parent(String c, Map<String, byte[]> isMod) { return parents(c, isMod).parent; }
    private static Parents read(byte[] b) { var r = new ClassReader(b); return new Parents(r.getSuperName(), List.of(r.getInterfaces()), (r.getAccess() & Opcodes.ACC_INTERFACE) != 0); }

    static String common(String a, String b, Map<String, byte[]> isMod) {
        if (a.equals(b)) return a;
        if (parents(a, isMod).added || parents(b, isMod).added) return "java/lang/Object";
        List<String> as = new ArrayList<>();
        for (String x = a; x != null; x = x.equals("java/lang/Object") ? null : parents(x, isMod).parent) as.add(x);
        for (String x = b; x != null; x = x.equals("java/lang/Object") ? null : parents(x, isMod).parent) if (as.contains(x)) return x;
        return "java/lang/Object";
    }

    /** Would this method override one of a parent? */
    static boolean overrides(String type, String name, String desc) {
        Class<?> c = gameClass(type);
        return c != null && (has(c.getSuperclass(), name, desc) || java.util.Arrays.stream(c.getInterfaces()).anyMatch(i -> has(i, name, desc)));
    }
    private static boolean has(Class<?> c, String name, String desc) {
        if (c == null) return false;
        for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name) && !Modifier.isPrivate(m.getModifiers()) && !Modifier.isStatic(m.getModifiers()) && Type.getMethodDescriptor(m).equals(desc)) return true;
        if (has(c.getSuperclass(), name, desc)) return true;
        for (Class<?> i : c.getInterfaces()) if (has(i, name, desc)) return true;
        return false;
    }

    /** The inherited class or interface that has this method today. */
    static String declaring(String type, String name, String desc) {
        Class<?> c = gameClass(type);
        if (c == null) return null;
        for (Class<?> k = c.getSuperclass(); k != null; k = k.getSuperclass())
            for (Method m : k.getDeclaredMethods()) if (m.getName().equals(name) && !Modifier.isPrivate(m.getModifiers()) && !Modifier.isStatic(m.getModifiers()) && Type.getMethodDescriptor(m).equals(desc)) return Type.getInternalName(k);
        for (Class<?> k = c; k != null; k = k.getSuperclass()) for (Class<?> i : k.getInterfaces()) {
            Method m = method(i, name, desc);
            if (m != null) return Type.getInternalName(m.getDeclaringClass());
        }
        return null;
    }

    /** Mixin sometimes repeats an interface the class already inherits. */
    static boolean alreadyIs(String type, String added) { Class<?> c = gameClass(type), i = gameClass(added); return c != null && i != null && i.isAssignableFrom(c); }

    static boolean isPrivate(ClassNode c, String key) { return c.methods.stream().anyMatch(m -> (m.name + m.desc).equals(key) && (m.access & Opcodes.ACC_PRIVATE) != 0); }

    private static boolean reachable(Class<?> declaring, int mods, ClassNode to, Map<String, byte[]> isMod) {
        if (!Modifier.isPublic(realAccess(declaring))) return false;
        if (Modifier.isPublic(mods)) return true;
        // Protected: fine from a child class.
        if (Modifier.isProtected(mods)) for (String s = to.superName; s != null && !s.equals("java/lang/Object"); s = parents(s, isMod).parent) if (s.equals(Type.getInternalName(declaring))) return true;
        return false;
    }
    /** For inner classes Class.getModifiers tells what the source says; the JVM looks at something else. */
    private static int realAccess(Class<?> c) {
        try { return Internals.<Integer>call(Class.class, c, "getClassAccessFlagsRaw"); } catch (Throwable t) { return c.getModifiers(); }
    }

    static boolean unreachable(String owner, String name, String desc, ClassNode to, Map<String, byte[]> isMod) {
        Class<?> c = gameClass(owner);
        if (c == null) return false;
        if (name.equals("<init>")) {
            for (Executable k : c.getDeclaredConstructors()) if (Type.getConstructorDescriptor((java.lang.reflect.Constructor<?>) k).equals(desc)) return !reachable(c, k.getModifiers(), to, isMod);
            return false;
        }
        Method m = method(c, name, desc);
        return m != null && m.getDeclaringClass() != Object.class && (!reachable(m.getDeclaringClass(), m.getModifiers(), to, isMod) && !Modifier.isPublic(m.getModifiers()) || !Modifier.isPublic(realAccess(c)));
    }
    private static Method method(Class<?> c, String name, String desc) {
        if (c == null) return null;
        for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc)) return m;
        Method r = method(c.getSuperclass(), name, desc);
        if (r != null) return r;
        for (Class<?> i : c.getInterfaces()) if ((r = method(i, name, desc)) != null) return r;
        return null;
    }
    static boolean unreachable(FieldInsnNode x, ClassNode to, Map<String, byte[]> isMod) {
        Class<?> c = gameClass(x.owner);
        if (c == null) return false;
        try {
            var f = Links.field(c, x.name, x.desc);
            boolean writes = x.getOpcode() == Opcodes.PUTFIELD || x.getOpcode() == Opcodes.PUTSTATIC;
            return !reachable(f.getDeclaringClass(), f.getModifiers(), to, isMod) || !Modifier.isPublic(realAccess(c)) || writes && Modifier.isFinal(f.getModifiers());
        } catch (NoSuchFieldException e) { return false; }
    }

    /** The NEW that goes with this call to a constructor, if a DUP follows it. */
    static AbstractInsnNode creationOf(AbstractInsnNode init, String type) {
        int missing = 1;
        for (AbstractInsnNode i = init.getPrevious(); i != null; i = i.getPrevious()) {
            if (i instanceof MethodInsnNode m && m.name.equals("<init>") && m.owner.equals(type)) missing++;
            if (i instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(type) && --missing == 0) return i.getNext() != null && i.getNext().getOpcode() == Opcodes.DUP ? i : null;
        }
        return null;
    }
}
