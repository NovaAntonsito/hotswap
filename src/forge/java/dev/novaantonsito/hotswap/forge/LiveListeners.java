package dev.novaantonsito.hotswap.forge;

import dev.novaantonsito.hotswap.core.Internals;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.IEventListenerFactory;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.IEventListener;

/**
 * Forge calls each {@code @SubscribeEvent} method through a class it generates next to the game, which cannot see a
 * mod loaded later. For those mods the class is made by Java inside the mod, so it also leaves with it.
 */
final class LiveListeners implements IEventListenerFactory {
    private final IEventListenerFactory original;

    private LiveListeners(IEventListenerFactory original) { this.original = original; }

    static void install(IEventBus bus) throws Throwable {
        IEventListenerFactory factory = Internals.get(EventBus.class, bus, "factory");
        if (!(factory instanceof LiveListeners)) Internals.set(EventBus.class, bus, "factory", new LiveListeners(factory));
    }

    @Override
    public IEventListener create(Method method, Object target) throws InstantiationException, IllegalAccessException, InvocationTargetException, NoSuchMethodException, ClassNotFoundException {
        Class<?> owner = method.getDeclaringClass();
        if (!PreparedMod.isLive(owner.getModule())) return original.create(method, target);
        try {
            MethodHandles.Lookup lookup = Internals.lookupIn(owner);
            MethodHandle handle = lookup.unreflect(method);
            boolean isStatic = Modifier.isStatic(method.getModifiers());
            MethodHandle maker = LambdaMetafactory.metafactory(lookup, "invoke",
                    isStatic ? MethodType.methodType(IEventListener.class) : MethodType.methodType(IEventListener.class, owner),
                    MethodType.methodType(void.class, Event.class), handle, MethodType.methodType(void.class, method.getParameterTypes()[0])).getTarget();
            return (IEventListener) (isStatic ? maker.invoke() : maker.invoke(target));
        } catch (Throwable t) {
            throw new InvocationTargetException(t, "Cannot listen with " + method);
        }
    }
}
