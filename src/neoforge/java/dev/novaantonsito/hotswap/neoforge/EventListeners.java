package dev.novaantonsito.hotswap.neoforge;

import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.ListenerList;
import net.neoforged.bus.api.EventListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;

/** Finds, removes and puts back what a mod listens to. */
final class EventListeners {
    private record Removed(IEventBus bus, Object key, List<EventListener> listeners) {}

    private EventListeners() {}

    /** The game bus and the bus of every mod, since a mod may listen on another one's. */
    private static List<IEventBus> buses(Module except) {
        List<IEventBus> buses = new ArrayList<>(List.of(NeoForge.EVENT_BUS));
        for (ModContainer mod : ModList.get().getSortedMods()) {
            if (mod.getEventBus() != null && Registrations.moduleOf(mod) != except) buses.add(mod.getEventBus());
        }
        return buses;
    }

    private static Map<Object, List<EventListener>> registered(IEventBus bus) throws Throwable {
        return Internals.get(EventBus.class, bus, "listeners");
    }

    private static Collection<ListenerList> lists(IEventBus bus) throws Throwable {
        Object lists = Internals.get(EventBus.class, bus, "listenerLists");
        return Internals.<Map<Class<?>, ListenerList>>call(lists.getClass(), lists, "getReadMap").values();
    }

    /** What was registered: a class, a static method, an object or a lambda, which belongs to the class that wrote it. */
    private static Module ownerOf(Object key) {
        return (key instanceof Class<?> c ? c : key instanceof Method m ? m.getDeclaringClass() : key.getClass()).getModule();
    }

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
        List<Runnable> restores = new ArrayList<>();
        tx.step(() -> {
            for (IEventBus bus : buses(module)) {
                Map<Object, List<EventListener>> registered = registered(bus);
                List<Object> keys = registered.keySet().stream().filter(key -> ownerOf(key) == module).toList();
                if (keys.isEmpty()) continue;
                for (ListenerList list : lists(bus)) {
                    List<ArrayList<EventListener>> priorities = Internals.get(ListenerList.class, list, "priorities");
                    for (ArrayList<EventListener> priority : priorities) {
                        List<EventListener> before = List.copyOf(priority);
                        restores.add(() -> {
                            List<EventListener> now = List.copyOf(priority);
                            priority.clear();
                            // Whatever others added or took out meanwhile stays that way.
                            for (EventListener l : before) if (now.contains(l) || wasRemoved(removed, l)) priority.add(l);
                            for (EventListener l : now) if (!before.contains(l)) priority.add(l);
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
            restores.forEach(Runnable::run);
            for (IEventBus bus : buses(module)) {
                for (ListenerList list : lists(bus)) Internals.call(ListenerList.class, list, "forceRebuild");
            }
            rebuild();
        });
    }

    private static boolean wasRemoved(List<Removed> removed, EventListener listener) {
        return removed.stream().anyMatch(r -> r.listeners.contains(listener));
    }

    /** Each list keeps its previous array, with the old mod in it, until somebody asks for the new one. */
    private static void rebuild() throws Throwable {
        for (IEventBus bus : buses(null)) for (ListenerList list : lists(bus)) list.getListeners();
    }

    /** The bus remembers a generated class for every listener method and a list for every event class. */
    static void forget(Module module) throws Throwable {
        Object factories = Internals.get(Class.forName("net.neoforged.bus.EventListenerFactory"), null, "eventListenerFactories");
        prune(factories, key -> ((Method) key).getDeclaringClass().getModule() == module, value -> {});
        for (IEventBus bus : buses(module)) {
            prune(Internals.get(EventBus.class, bus, "listenerLists"), key -> ((Class<?>) key).getModule() == module, value -> {
                Object parent = Internals.get(ListenerList.class, value, "parent");
                if (parent != null) Internals.<List<?>>get(ListenerList.class, parent, "children").remove(value);
            });
        }
    }

    private interface Check { void run(Object value) throws Throwable; }

    private static void prune(Object lockHelper, java.util.function.Predicate<Object> gone, Check onGone) throws Throwable {
        synchronized (Internals.get(lockHelper.getClass(), lockHelper, "lock")) {
            Map<Object, Object> map = Internals.get(lockHelper.getClass(), lockHelper, "backingMap");
            for (Object key : List.copyOf(map.keySet())) if (gone.test(key)) onGone.run(map.remove(key));
            Internals.set(lockHelper.getClass(), lockHelper, "readOnlyView", null);
        }
    }

    /** Event classes that somebody listens to on this bus. */
    static List<Class<?>> listenedOn(IEventBus bus) throws Throwable {
        Object lists = Internals.get(EventBus.class, bus, "listenerLists");
        List<Class<?>> events = new ArrayList<>();
        for (var entry : Internals.<Map<Class<?>, ListenerList>>call(lists.getClass(), lists, "getReadMap").entrySet()) {
            List<List<?>> priorities = Internals.get(ListenerList.class, entry.getValue(), "priorities");
            if (priorities.stream().anyMatch(p -> !p.isEmpty())) events.add(entry.getKey());
        }
        return events;
    }
}
