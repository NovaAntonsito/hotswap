package dev.novaantonsito.hotswap.game;

import java.util.Set;

/** Methods of the game and of Java that change something for good, the same with any loader. */
public final class PermanentCalls {
    public static final Set<String> OF_THE_GAME = Set.of(
            "net/minecraft/core/Registry.register",
            "net/minecraft/core/Registry.registerForHolder",
            "net/minecraft/client/renderer/item/ItemProperties.register",
            "net/minecraft/client/renderer/item/ItemProperties.registerGeneric",
            "net/minecraft/client/renderer/entity/EntityRenderers.register",
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderers.register",
            "net/minecraft/client/renderer/ItemBlockRenderTypes.setRenderLayer",
            "net/minecraft/client/gui/screens/MenuScreens.register",
            "net/minecraft/world/level/block/DispenserBlock.registerBehavior",
            "net/minecraft/world/level/block/DispenserBlock.registerProjectileBehavior",
            "net/minecraft/network/syncher/EntityDataSerializers.registerSerializer",
            "net/minecraft/world/level/GameRules.register",
            "net/minecraft/stats/Stats.makeCustomStat",
            // Work that would go on by itself after the mod is gone.
            "java/util/Timer.<init>",
            "java/lang/Runtime.addShutdownHook",
            "java/util/concurrent/Executors.newCachedThreadPool",
            "java/util/concurrent/Executors.newFixedThreadPool",
            "java/util/concurrent/Executors.newScheduledThreadPool",
            "java/util/concurrent/Executors.newSingleThreadExecutor",
            "java/util/concurrent/Executors.newSingleThreadScheduledExecutor",
            "java/util/concurrent/Executors.newThreadPerTaskExecutor",
            "java/util/concurrent/Executors.newVirtualThreadPerTaskExecutor",
            "java/util/concurrent/Executors.newWorkStealingPool");

    private PermanentCalls() {}
}
