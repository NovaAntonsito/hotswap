package dev.novaantonsito.hotswap.forge;

import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayeredDraw;
import net.minecraftforge.eventbus.api.IEventBus;

/**
 * Layers of the HUD. Forge keeps them by name in stacks inside stacks, and once, at startup,
 * turns the names into the plain list that is drawn, forgetting the order of the outermost stack.
 */
final class HudLayers {
    /** Everything a stack holds, to go back to it. */
    private record Saved(ForgeLayeredDraw stack, Map<ResourceLocation, LayeredDraw.Layer> named, Map<ResourceLocation, Map.Entry<LayeredDraw, BooleanSupplier>> inner,
                         List<ResourceLocation> order, List<LayeredDraw.Layer> drawn) {}

    private HudLayers() {}

    private static List<LayeredDraw.Layer> drawn(LayeredDraw stack) throws Throwable { return Internals.get(LayeredDraw.class, stack, "layers"); }

    private static Map<ResourceLocation, LayeredDraw.Layer> named(ForgeLayeredDraw stack) throws Throwable { return Internals.get(ForgeLayeredDraw.class, stack, "namedLayers"); }

    private static Map<ResourceLocation, Map.Entry<LayeredDraw, BooleanSupplier>> inner(ForgeLayeredDraw stack) throws Throwable {
        return Internals.get(ForgeLayeredDraw.class, stack, "subLayerStacks");
    }

    private static List<ResourceLocation> order(ForgeLayeredDraw stack) throws Throwable { return Internals.get(ForgeLayeredDraw.class, stack, "order"); }

    private static ForgeLayeredDraw root() throws Throwable { return Internals.get(Gui.class, Minecraft.getInstance().gui, "layers"); }

    private static List<ForgeLayeredDraw> stacks() throws Throwable {
        List<ForgeLayeredDraw> stacks = new ArrayList<>(List.of(root()));
        for (int i = 0; i < stacks.size(); i++) {
            for (var entry : inner(stacks.get(i)).values()) if (entry.getKey() instanceof ForgeLayeredDraw stack) stacks.add(stack);
        }
        return stacks;
    }

    private static List<Saved> save() throws Throwable {
        List<Saved> saved = new ArrayList<>();
        for (ForgeLayeredDraw stack : stacks()) {
            saved.add(new Saved(stack, new HashMap<>(named(stack)), new HashMap<>(inner(stack)), List.copyOf(order(stack)), new ArrayList<>(drawn(stack))));
        }
        return saved;
    }

    private static void restore(List<Saved> saved) throws Throwable {
        for (Saved s : saved) {
            replace(named(s.stack), s.named);
            replace(inner(s.stack), s.inner);
            order(s.stack).clear();
            order(s.stack).addAll(s.order);
            drawn(s.stack).clear();
            drawn(s.stack).addAll(s.drawn);
        }
    }

    private static <V> void replace(Map<ResourceLocation, V> map, Map<ResourceLocation, V> values) {
        map.clear();
        map.putAll(values);
    }

    /** Whether an object is code of the mod, or a lambda of Forge around it, as the ones that add a condition. */
    private static boolean uses(Object object, Module module) throws Throwable {
        if (object == null) return false;
        if (object.getClass().getModule() == module) return true;
        for (Object captured : captured(object)) if (uses(captured, module)) return true;
        return false;
    }

    private static List<Object> captured(Object lambda) throws Throwable {
        List<Object> values = new ArrayList<>();
        if (!lambda.getClass().isHidden()) return values;
        for (Field field : lambda.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) values.add(Internals.get(lambda.getClass(), lambda, field.getName()));
        }
        return values;
    }

    private static boolean uses(Map.Entry<LayeredDraw, BooleanSupplier> inner, Module module) throws Throwable {
        if (uses(inner.getValue(), module) || inner.getKey().getClass().getModule() == module) return true;
        List<LayeredDraw.Layer> layers = drawn(inner.getKey());
        for (LayeredDraw.Layer layer : layers) if (!uses(layer, module)) return false;
        return !layers.isEmpty();
    }

    private static List<ResourceLocation> ownNames(ForgeLayeredDraw stack, Module module) throws Throwable {
        List<ResourceLocation> own = new ArrayList<>();
        for (var layer : named(stack).entrySet()) if (uses(layer.getValue(), module)) own.add(layer.getKey());
        for (var entry : inner(stack).entrySet()) if (uses(entry.getValue(), module)) own.add(entry.getKey());
        return own;
    }

    /** The order Forge forgot, read back from what is drawn. */
    private static List<ResourceLocation> orderOf(ForgeLayeredDraw stack) throws Throwable {
        if (!order(stack).isEmpty()) return List.copyOf(order(stack));
        List<ResourceLocation> names = new ArrayList<>();
        for (LayeredDraw.Layer layer : drawn(stack)) names.add(nameOf(stack, layer));
        return names;
    }

    private static ResourceLocation nameOf(ForgeLayeredDraw stack, LayeredDraw.Layer layer) throws Throwable {
        for (var entry : named(stack).entrySet()) if (entry.getValue() == layer) return entry.getKey();
        List<Object> captured = captured(layer);
        for (var entry : inner(stack).entrySet()) if (captured.stream().anyMatch(value -> value == entry.getValue())) return entry.getKey();
        throw new UnsupportedOperationException("a HUD layer without a name");
    }

    static boolean has(Module module) throws Throwable {
        for (ForgeLayeredDraw stack : stacks()) if (!ownNames(stack, module).isEmpty()) return true;
        return false;
    }

    static boolean changesOthers(LoadedMod mod) throws Throwable {
        for (ForgeLayeredDraw stack : stacks()) {
            for (ResourceLocation name : ownNames(stack, mod.module())) if (!name.getNamespace().equals(mod.id())) return true;
        }
        if (!adds(Registrations.busOf(mod.container()))) return false;
        // Nothing says who moved a layer of the game, so it could be this mod.
        for (ForgeLayeredDraw stack : stacks()) {
            for (List<ResourceLocation> usual : List.of(ForgeLayeredDraw.PRE_LIST, ForgeLayeredDraw.POST_LIST, ForgeLayeredDraw.COMBINE_LIST)) {
                List<ResourceLocation> now = orderOf(stack).stream().filter(usual::contains).toList();
                if (!now.equals(usual.stream().filter(now::contains).toList())) return true;
            }
        }
        return false;
    }

    private static boolean adds(IEventBus bus) throws Throwable {
        return bus != null && EventListeners.listenedOn(bus, null).contains(AddGuiOverlayLayersEvent.class);
    }

    static void remove(Module module, Transaction tx) throws Throwable {
        if (!has(module)) return;
        List<Saved> before = save();
        tx.step(() -> {
            for (ForgeLayeredDraw stack : stacks()) {
                for (ResourceLocation name : ownNames(stack, module)) {
                    drawn(stack).remove(drawnAs(stack, name));
                    named(stack).remove(name);
                    inner(stack).remove(name);
                    order(stack).remove(name);
                }
            }
        }, () -> restore(before));
    }

    private static LayeredDraw.Layer drawnAs(ForgeLayeredDraw stack, ResourceLocation name) throws Throwable {
        for (LayeredDraw.Layer layer : drawn(stack)) if (nameOf(stack, layer).equals(name)) return layer;
        return null;
    }

    /** Lets the mod add its layers as at startup and makes the plain lists again. */
    static void add(IEventBus bus, Transaction tx) throws Throwable {
        if (!adds(bus)) return;
        List<Saved> before = save();
        tx.step(() -> {
            ForgeLayeredDraw root = root();
            List<ResourceLocation> rootOrder = orderOf(root);
            order(root).clear();
            order(root).addAll(rootOrder);
            for (Saved s : before) drawn(s.stack).clear();
            bus.post(new AddGuiOverlayLayersEvent(root));
            for (Saved s : before) {
                List<ResourceLocation> usual = s.stack == root ? rootOrder : s.order;
                if (!named(s.stack).entrySet().containsAll(s.named.entrySet()) || !inner(s.stack).entrySet().containsAll(s.inner.entrySet())
                        || !order(s.stack).stream().filter(usual::contains).toList().equals(usual)) throw new UnsupportedOperationException("changes the HUD layers of others");
            }
            Internals.call(ForgeLayeredDraw.class, root, "resolveNested");
            order(root).clear();
        }, () -> restore(before));
    }
}
