package dev.novaantonsito.hotswap.game;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.util.Unit;

/**
 * Reloads resources and data, as F3+T and /reload do. The game's own reload answers a failure by
 * turning off the player's resource packs or by crashing, so this one reports it to the caller instead.
 */
public final class ResourceReload {
    private static final int TIMEOUT_MINUTES = 5;

    private ResourceReload() {}

    public static void run() throws Throwable {
        Minecraft mc = Minecraft.getInstance();
        CompletableFuture<Void> client = new CompletableFuture<>();
        mc.tell(() -> {
            try {
                mc.getResourcePackRepository().reload();
                List<PackResources> packs = mc.getResourcePackRepository().openAllSelected();
                var reload = ((ReloadableResourceManager) mc.getResourceManager())
                        .createReload(Util.backgroundExecutor(), mc, CompletableFuture.completedFuture(Unit.INSTANCE), packs);
                mc.setOverlay(new LoadingOverlay(mc, reload, failure -> {
                    if (failure.isPresent()) {
                        client.completeExceptionally(failure.get());
                    } else {
                        mc.levelRenderer.allChanged();
                        client.complete(null);
                    }
                }, true));
            } catch (Throwable t) {
                client.completeExceptionally(t);
            }
        });
        await(client);

        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) return;
        await(CompletableFuture.supplyAsync(() -> {
            List<String> selected = List.copyOf(server.getPackRepository().getSelectedIds());
            server.getPackRepository().reload();
            return selected;
        }, server).thenCompose(server::reloadResources));
    }

    private static void await(CompletableFuture<Void> future) throws Throwable {
        try {
            future.get(TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (ExecutionException e) {
            throw e.getCause();
        }
    }
}
