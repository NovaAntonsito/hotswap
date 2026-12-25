package dev.novaantonsito.hotswap.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Reaches fields and methods of the loader and the game that have no public way in. A missing one fails loudly. */
public final class Internals {
    private static final sun.misc.Unsafe UNSAFE;
    private static final MethodHandles.Lookup LOOKUP;

    static {
        try {
            Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            UNSAFE = (sun.misc.Unsafe) unsafeField.get(null);
            Field lookup = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            LOOKUP = (MethodHandles.Lookup) UNSAFE.getObject(UNSAFE.staticFieldBase(lookup), UNSAFE.staticFieldOffset(lookup));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Internals() {}

    /** Full access to every class. */
    public static MethodHandles.Lookup anywhere() { return LOOKUP; }

    /** Full access to {@code owner}, as its own code has. */
    public static MethodHandles.Lookup lookupIn(Class<?> owner) { return LOOKUP.in(owner); }

    @SuppressWarnings("unchecked")
    public static <T> T get(Class<?> owner, Object target, String name) throws Throwable {
        Field field = owner.getDeclaredField(name);
        MethodHandle getter = LOOKUP.unreflectGetter(field);
        return (T) (Modifier.isStatic(field.getModifiers()) ? getter.invoke() : getter.invoke(target));
    }

    public static void set(Class<?> owner, Object target, String name, Object value) throws Throwable {
        Field field = owner.getDeclaredField(name);
        if (Modifier.isFinal(field.getModifiers()) && !Modifier.isStatic(field.getModifiers())) {
            UNSAFE.putObject(target, UNSAFE.objectFieldOffset(field), value);
            return;
        }
        MethodHandle setter = LOOKUP.unreflectSetter(field);
        if (Modifier.isStatic(field.getModifiers())) setter.invoke(value);
        else setter.invoke(target, value);
    }

    @SuppressWarnings("unchecked")
    public static <T> T call(Class<?> owner, Object target, String name, Object... args) throws Throwable {
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length || method.isBridge()) continue;
            MethodHandle handle = LOOKUP.unreflect(method).asFixedArity();
            if (!Modifier.isStatic(method.getModifiers())) handle = handle.bindTo(target);
            return (T) handle.invokeWithArguments(args);
        }
        throw new NoSuchMethodException(owner.getName() + "." + name);
    }
}
