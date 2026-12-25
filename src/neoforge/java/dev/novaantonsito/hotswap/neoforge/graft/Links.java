package dev.novaantonsito.hotswap.neoforge.graft;

import dev.novaantonsito.hotswap.core.Internals;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/** Where the classes of the game and the code of a mod with mixins meet. Each link is resolved once and stays. Public because the game calls it. */
public final class Links {
    static final Map<String, Graft> GRAFTS = new ConcurrentHashMap<>();
    static final int GET = 0, SET = 1, GET_STATIC = 2, SET_STATIC = 3, VIRTUAL = 4, CALL_STATIC = 5, SUPER = 6, NEW_OBJECT = 7;

    private Links() {}

    private static MethodHandle find(String name, Class<?>... args) {
        try {
            for (Method m : Links.class.getDeclaredMethods()) if (m.getName().equals(name)) return Internals.anywhere().unreflect(m);
        } catch (IllegalAccessException e) { throw new AssertionError(e); }
        throw new AssertionError(name);
    }

    /** Calls a static method of the companion class. */
    public static CallSite bridge(MethodHandles.Lookup l, String name, MethodType t, String graft, String type) throws Throwable {
        for (Method m : GRAFTS.get(graft).type(type).getDeclaredMethods()) if (m.getName().equals(name)) return new ConstantCallSite(Internals.anywhere().unreflect(m).asType(t));
        throw new NoSuchMethodError(type + "." + name);
    }

    /** An added static field, which lives in the companion. */
    public static CallSite staticField(MethodHandles.Lookup l, String name, MethodType t, String graft, String type) throws Throwable {
        Field f = GRAFTS.get(graft).type(type).getDeclaredField(name);
        return new ConstantCallSite((t.returnType() == void.class ? Internals.anywhere().unreflectSetter(f) : Internals.anywhere().unreflectGetter(f)).asType(t));
    }

    /** A member of the game that code from outside cannot touch directly. */
    public static CallSite member(MethodHandles.Lookup l, String name, MethodType t, String owner, String desc, int op, String from) throws Throwable {
        Class<?> c = Class.forName(owner, op != SUPER && op != VIRTUAL, GameCode.LOADER);
        MethodHandle h;
        if (op <= SET_STATIC) {
            Field f = field(c, name, desc);
            if (op == GET || op == GET_STATIC) h = Internals.anywhere().unreflectGetter(f);
            else { f.setAccessible(true); h = Internals.anywhere().unreflectSetter(f); }
        } else {
            MethodType mt = MethodType.fromMethodDescriptorString(desc, GameCode.LOADER);
            h = switch (op) {
                case VIRTUAL -> Internals.anywhere().findVirtual(c, name, mt);
                case CALL_STATIC -> Internals.anywhere().findStatic(c, name, mt);
                case SUPER -> Internals.anywhere().findSpecial(c, name, mt, Class.forName(from, false, GameCode.LOADER));
                default -> Internals.anywhere().findConstructor(c, mt);
            };
        }
        return new ConstantCallSite(h.asType(t));
    }

    static Field field(Class<?> c, String name, String desc) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass())
            for (Field f : k.getDeclaredFields()) if (f.getName().equals(name) && f.getType().descriptorString().equals(desc)) return f;
        for (Class<?> k = c; k != null; k = k.getSuperclass()) for (Class<?> i : k.getInterfaces())
            for (Field f : i.getFields()) if (f.getName().equals(name)) return f;
        throw new NoSuchFieldException(c + "." + name);
    }

    // --- fields added to objects of the game ---

    /** Holds the fields the JVM does not let us add. They go away with the object or with the mod. */
    static final class AddedFields {
        private final class Key extends WeakReference<Object> {
            final int hash;
            Key(Object o) { super(o, queue); hash = System.identityHashCode(o); }
            @Override public int hashCode() { return hash; }
            @Override public boolean equals(Object o) { return this == o || o instanceof Key c && c.get() == get() && get() != null; }
        }
        private static final class Probe {
            Object o;
            @Override public int hashCode() { return System.identityHashCode(o); }
            @Override public boolean equals(Object x) { return x instanceof WeakReference<?> w && w.get() == o; }
        }
        private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
        private final Map<Object, Object[]> values = new ConcurrentHashMap<>();
        private final ThreadLocal<Probe> probe = ThreadLocal.withInitial(Probe::new);
        final Object[] zeros;
        MethodHandle initialize;

        AddedFields(Object[] zeros) { this.zeros = zeros; }

        private Object[] of(Object o, boolean constructing) {
            Probe b = probe.get();
            b.o = o;
            Object[] a = values.get(b);
            b.o = null;
            if (a != null) return a;
            for (Object v; (v = queue.poll()) != null; ) values.remove(v);
            a = zeros.clone();
            Object[] other = values.putIfAbsent(new Key(o), a);
            if (other != null) return other;
            // The object is older than the mod: what its constructor would have done runs now.
            if (!constructing && initialize != null) try { initialize.invoke(o); } catch (Throwable t) { throw new IllegalStateException(t); }
            return a;
        }
    }

    static Object readField(AddedFields e, int i, Object o) { return e.of(o, false)[i]; }
    static void writeField(AddedFields e, int i, boolean constructing, Object o, Object v) { e.of(o, constructing)[i] = v; }
    private static final MethodHandle READ_FIELD = find("readField"), WRITE_FIELD = find("writeField");

    public static CallSite addedField(MethodHandles.Lookup l, String name, MethodType t, String graft, String target, int i, int constructing) {
        AddedFields e = GRAFTS.get(graft).extras.get(target);
        MethodHandle h = t.returnType() == void.class ? MethodHandles.insertArguments(WRITE_FIELD, 0, e, i, constructing == 1) : MethodHandles.insertArguments(READ_FIELD, 0, e, i);
        return new ConstantCallSite(h.asType(t));
    }

    // --- interfaces added to classes of the game ---

    /** A call to an interface that the mod adds to a class of the game. */
    static final class AddedInterface {
        final Graft graft; final Class<?> added; final String name, desc; final MethodType t;
        final Map<Class<?>, MethodHandle> cache = new ConcurrentHashMap<>();
        AddedInterface(Graft v, Class<?> i, String n, String d, MethodType t) { graft = v; added = i; name = n; desc = d; this.t = t; }
        MethodHandle choose(Object o) throws Throwable {
            MethodHandle h = cache.get(o.getClass());
            if (h == null) cache.put(o.getClass(), h = resolve(o.getClass()));
            return h;
        }
        private MethodHandle resolve(Class<?> c) throws Throwable {
            MethodType mt = MethodType.fromMethodDescriptorString(desc, added.getClassLoader());
            if (added.isAssignableFrom(c)) return Internals.anywhere().findVirtual(added, name, mt).asType(t);
            String target = graft.targetWith(c, added);
            if (target == null) throw new ClassCastException(c + " is not " + added);
            String to = graft.plan.methods.get(target).get(name + desc);
            // The interface may be added to a child while the method comes from what was added to a parent.
            for (Class<?> k = c; to == null && k != null; k = k.getSuperclass()) {
                String n = k.getName().replace('.', '/');
                if (graft.plan.methods.containsKey(n) && (to = graft.plan.methods.get(n).get(name + desc)) != null) target = n;
            }
            if (to == null) return Internals.anywhere().findVirtual(Class.forName(target.replace('/', '.'), false, GameCode.LOADER), name, mt).asType(t);
            for (Method m : graft.type(graft.plan.companions.get(target)).getDeclaredMethods()) if (m.getName().equals(to)) return Internals.anywhere().unreflect(m).asType(t);
            throw new AbstractMethodError(name + desc);
        }
    }

    static MethodHandle choose(AddedInterface p, Object o) throws Throwable { return p.choose(o); }
    private static final MethodHandle CHOOSE = find("choose");

    public static CallSite added(MethodHandles.Lookup l, String name, MethodType t, String graft, String added, String desc) throws Throwable {
        Graft v = GRAFTS.get(graft);
        AddedInterface p = new AddedInterface(v, v.type(added), name, desc, t);
        MethodHandle choose = MethodHandles.insertArguments(CHOOSE, 0, p);
        choose = choose.asType(choose.type().changeParameterType(0, t.parameterType(0)));
        return new ConstantCallSite(MethodHandles.foldArguments(MethodHandles.exactInvoker(t), choose));
    }

    static boolean isAdded(Graft v, Class<?> i, Object o) { return o != null && (i.isInstance(o) || v.targetWith(o.getClass(), i) != null); }
    static Object asAdded(Graft v, Class<?> i, Object o) {
        if (o == null || isAdded(v, i, o)) return o;
        throw new ClassCastException(o.getClass() + " is not " + i);
    }
    private static final MethodHandle IS_ADDED = find("isAdded"), AS_ADDED = find("asAdded");

    public static CallSite cast(MethodHandles.Lookup l, String name, MethodType t, String graft, String added) throws Throwable {
        Graft v = GRAFTS.get(graft);
        return new ConstantCallSite(MethodHandles.insertArguments(name.equals("is") ? IS_ADDED : AS_ADDED, 0, v, v.type(added)).asType(t));
    }

    // --- services ---

    public static <T> ServiceLoader<T> services(Class<T> c, String graft) { return ServiceLoader.load(c, GRAFTS.get(graft).loader); }
    public static <T> ServiceLoader<T> services(Class<T> c, ClassLoader x, String graft) { return ServiceLoader.load(c, x); }
}
