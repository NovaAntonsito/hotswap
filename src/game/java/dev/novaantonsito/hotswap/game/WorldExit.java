package dev.novaantonsito.hotswap.game;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

/** Saves and closes the open world, as the button of the pause menu does. */
public final class WorldExit {
    private static final int TIMEOUT_MINUTES = 5;

    private WorldExit() {}

    /** Returns with the world saved and the title menu, or HotSwap over it, on the screen. */
    public static void run() throws Throwable {
        Minecraft mc = Minecraft.getInstance();
        CompletableFuture<Void> done = new CompletableFuture<>();
        mc.tell(() -> {
            try {
                if (mc.level != null) {
                    boolean ours = mc.screen instanceof HotSwapScreen;
                    mc.level.disconnect();
                    mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                    Screen title = new TitleScreen();
                    mc.setScreen(title);
                    if (ours) HotSwap.open(title);
                }
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        try {
            done.get(TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (ExecutionException e) {
            throw e.getCause();
        }
        if (mc.level != null || mc.getSingleplayerServer() != null) throw new IllegalStateException("The world did not close");
    }
}
