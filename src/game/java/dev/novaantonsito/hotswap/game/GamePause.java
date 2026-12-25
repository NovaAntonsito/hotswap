package dev.novaantonsito.hotswap.game;

import dev.novaantonsito.hotswap.core.Transaction;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

/** Runs something on the render thread while the server thread stands still. */
public final class GamePause {
    private GamePause() {}

    public static void run(Transaction.Action action) throws Throwable {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread()) throw new IllegalStateException("Would block the game");
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            onRenderThread(mc, action);
            return;
        }
        CountDownLatch stopped = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        server.execute(() -> {
            stopped.countDown();
            try {
                finished.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            if (!stopped.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("The world did not stop in 30 seconds");
            onRenderThread(mc, action);
        } finally {
            finished.countDown();
        }
    }

    private static void onRenderThread(Minecraft mc, Transaction.Action action) throws Throwable {
        CompletableFuture<Void> result = new CompletableFuture<>();
        // tell, unlike execute, never runs the task inside another one.
        mc.tell(() -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        try {
            result.get();
        } catch (ExecutionException e) {
            throw e.getCause();
        }
    }
}
