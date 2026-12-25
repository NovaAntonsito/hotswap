package dev.novaantonsito.hotswap.neoforge;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Reaches fields and methods of NeoForge that have no public way in. A missing one fails loudly. */
final class Internals {
    private static final MethodHandles.Lookup LOOKUP;

    static {
        try {
            Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
            Field lookup = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            LOOKUP = (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(lookup), unsafe.staticFieldOffset(lookup));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Internals() {}

    @SuppressWarnings("unchecked")
    static <T> T get(Class<?> owner, Object target, String name) throws Throwable {
        Field field = owner.getDeclaredField(name);
        MethodHandle getter = LOOKUP.unreflectGetter(field);
        return (T) (Modifier.isStatic(field.getModifiers()) ? getter.invoke() : getter.invoke(target));
    }

    static void set(Class<?> owner, Object target, String name, Object value) throws Throwable {
        Field field = owner.getDeclaredField(name);
        MethodHandle setter = LOOKUP.unreflectSetter(field);
        if (Modifier.isStatic(field.getModifiers())) setter.invoke(value);
        else setter.invoke(target, value);
    }

    @SuppressWarnings("unchecked")
    static <T> T call(Class<?> owner, Object target, String name, Object... args) throws Throwable {
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length || method.isBridge()) continue;
            MethodHandle handle = LOOKUP.unreflect(method).asFixedArity();
            if (!Modifier.isStatic(method.getModifiers())) handle = handle.bindTo(target);
            return (T) handle.invokeWithArguments(args);
        }
        throw new NoSuchMethodException(owner.getName() + "." + name);
    }
}
