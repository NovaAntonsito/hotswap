package dev.novaantonsito.hotswap.forge;

import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.ClassLoaderFactory;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.ModLauncherFactory;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.IEventListener;
import net.minecraftforge.fml.ModContainer;

/**
 * Finds, removes and puts back what a mod listens to. In Forge each event class has one {@link ListenerList}
 * with a part for every bus, found by the number of the bus.
 */
final class EventListeners {
    private record Removed(IEventBus bus, Object key, List<IEventListener> listeners) {}

    private static final Class<?> PART = part();

    private EventListeners() {}

    private static Class<?> part() {
        for (Class<?> inner : ListenerList.class.getDeclaredClasses()) if (inner.getSimpleName().equals("ListenerListInst")) return inner;
        throw new IllegalStateException("Another version of the event bus");
    }

    /** The game bus and the bus of every mod, since a mod may listen on another one's. */
    static List<IEventBus> buses(Module except) {
        List<IEventBus> buses = new ArrayList<>(List.of(MinecraftForge.EVENT_BUS));
        for (ModContainer mod : Registrations.containers()) {
            IEventBus bus = Registrations.busOf(mod);
            if (bus != null && Registrations.moduleOf(mod) != except) buses.add(bus);
        }
        return buses;
    }

    private static Map<Object, List<IEventListener>> registered(IEventBus bus) throws Throwable {
        return Internals.get(EventBus.class, bus, "listeners");
    }

    private static int id(IEventBus bus) throws Throwable { return Internals.<Integer>get(EventBus.class, bus, "busID"); }

    private static List<ListenerList> lists() throws Throwable {
        synchronized (ListenerList.class) { return List.copyOf(Internals.<List<ListenerList>>get(ListenerList.class, null, "allLists")); }
    }

    private static Object partOf(ListenerList list, int bus) throws Throwable {
        return Array.get(Internals.get(ListenerList.class, list, "lists"), bus);
    }

    /** One list for each priority, or null where nobody listened yet. */
    private static List<IEventListener>[] priorities(ListenerList list, int bus) throws Throwable {
        return Internals.get(PART, partOf(list, bus), "priorities");
    }

    /** What was registered: a class, an object or a lambda, which belongs to the class that wrote it. */
    private static Module ownerOf(Object key) { return (key instanceof Class<?> c ? c : key.getClass()).getModule(); }

    static int count(Module module) throws Throwable {
        int count = 0;
        for (IEventBus bus : buses(module)) {
            for (var entry : registered(bus).entrySet()) if (ownerOf(entry.getKey()) == module) count += entry.getValue().size();
        }
        return count;
    }

    static void remove(Module module, Transaction tx) throws Throwable {
        List<Removed> removed = new ArrayList<>();
        // Listeners of the same priority run in the order they were added, so going back restores the exact lists.
        List<Transaction.Action> restores = new ArrayList<>();
        tx.step(() -> {
            for (IEventBus bus : buses(module)) {
                Map<Object, List<IEventListener>> registered = registered(bus);
                List<Object> keys = registered.keySet().stream().filter(key -> ownerOf(key) == module).toList();
                if (keys.isEmpty()) continue;
                int id = id(bus);
                for (ListenerList list : lists()) {
                    for (List<IEventListener> priority : priorities(list, id)) {
                        if (priority == null || priority.isEmpty()) continue;
                        List<IEventListener> before = List.copyOf(priority);
                        restores.add(() -> {
                            List<IEventListener> now = List.copyOf(priority);
                            priority.clear();
                            // Whatever others added or took out meanwhile stays that way.
                            for (IEventListener l : before) if (now.contains(l) || wasRemoved(removed, l)) priority.add(l);
                            for (IEventListener l : now) if (!before.contains(l)) priority.add(l);
                            Internals.call(PART, partOf(list, id), "forceRebuild");
                        });
                    }
                }
                for (Object key : keys) {
                    removed.add(new Removed(bus, key, List.copyOf(registered.get(key))));
                    bus.unregister(key);
                }
            }
            rebuild();
        }, () -> {
            for (Removed r : removed) registered(r.bus).put(r.key, Collections.synchronizedList(new ArrayList<>(r.listeners)));
            for (Transaction.Action restore : restores) restore.run();
            rebuild();
        });
    }

    private static boolean wasRemoved(List<Removed> removed, IEventListener listener) {
        return removed.stream().anyMatch(r -> r.listeners.contains(listener));
    }

    /** Each list keeps its previous array, with the old mod in it, until somebody asks for the new one. */
    private static void rebuild() throws Throwable {
        List<ListenerList> lists = lists();
        for (IEventBus bus : buses(null)) {
            int id = id(bus);
            for (ListenerList list : lists) list.getListeners(id);
        }
    }

    /** Forge remembers a generated class for every listener method and a list for every event class. */
    static void forget(Module module) throws Throwable {
        for (String cache : List.of("cancelable", "hasResult")) prune(EventListenerHelper.class, cache, entry -> ((Class<?>) entry.getKey()).getModule() == module);
        Set<ListenerList> gone = new HashSet<>();
        prune(EventListenerHelper.class, "listeners", entry -> {
            boolean own = ((Class<?>) entry.getKey()).getModule() == module;
            if (own) gone.add((ListenerList) entry.getValue());
            return own;
        });
        prune(ClassLoaderFactory.class, "cache", entry -> ((Method) entry.getKey()).getDeclaringClass().getModule() == module);
        prune(ModLauncherFactory.class, "PENDING", entry -> ((Method) entry.getValue()).getDeclaringClass().getModule() == module);
        if (gone.isEmpty()) return;
        synchronized (ListenerList.class) { Internals.<List<ListenerList>>get(ListenerList.class, null, "allLists").removeAll(gone); }
        for (ListenerList list : gone) {
            Object parts = Internals.get(ListenerList.class, list, "lists");
            for (int i = 0; i < Array.getLength(parts); i++) {
                Object parent = Internals.get(PART, Array.get(parts, i), "parent");
                List<?> children = parent == null ? null : Internals.get(PART, parent, "children");
                if (children != null) children.remove(Array.get(parts, i));
            }
        }
    }

    /** Every list has a part for the bus of a mod that is gone, with whatever the mod listened to in it. */
    static void forgetBus(IEventBus bus) throws Throwable { ListenerList.clearBusID(id(bus)); }

    private static Map<Object, Object> cache(Class<?> owner, String name) throws Throwable {
        Object cache = Internals.get(owner, null, name);
        return Internals.get(cache.getClass(), cache, "map");
    }

    private static void prune(Class<?> owner, String name, Predicate<Map.Entry<Object, Object>> gone) throws Throwable {
        cache(owner, name).entrySet().removeIf(gone);
    }

    /** Event classes that {@code module}, or anybody if null, listens to on this bus. */
    static List<Class<?>> listenedOn(IEventBus bus, Module module) throws Throwable {
        Set<IEventListener> own = new HashSet<>();
        for (var entry : registered(bus).entrySet()) if (module == null || ownerOf(entry.getKey()) == module) own.addAll(entry.getValue());
        int id = id(bus);
        List<Class<?>> events = new ArrayList<>();
        for (var entry : cache(EventListenerHelper.class, "listeners").entrySet()) {
            for (List<IEventListener> priority : priorities((ListenerList) entry.getValue(), id)) {
                if (priority == null || Collections.disjoint(priority, own)) continue;
                events.add((Class<?>) entry.getKey());
                break;
            }
        }
        return events;
    }
}
