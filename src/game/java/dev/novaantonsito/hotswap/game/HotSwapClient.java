package dev.novaantonsito.hotswap.game;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.InstalledMod;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.ModsFolder;
import dev.novaantonsito.hotswap.core.Outcome;
import dev.novaantonsito.hotswap.core.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

/** What the screens talk to: runs changes away from the game threads and watches the mods folder. */
public final class HotSwapClient {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId(10000);

    public interface Backup { Path make() throws Exception; }

    private final ModManager<?, ?> manager;
    private final Supplier<Reason> unavailable;
    private final Backup backup;
    private final Path folder;
    /** Where the game keeps its letters, or null when they cannot be reached. */
    private final Function<ResourceLocation, FontSet> fonts;
    private final SessionLog log = new SessionLog();
    private final ExecutorService changes = Executors.newSingleThreadExecutor(task -> daemon(task, "HotSwap changes"));
    private final ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(task -> daemon(task, "HotSwap folder watcher"));
    private final Set<Path> pending = new LinkedHashSet<>();
    private final Map<String, List<Reason>> blockers = new ConcurrentHashMap<>();
    private final Map<Path, Preview> previews = new ConcurrentHashMap<>();
    private final Set<Object> checking = ConcurrentHashMap.newKeySet();
    private DownloadsClient downloads;
    private volatile ModsFolder mods;
    private volatile boolean busy;
    private volatile Component message = Component.empty();

    public HotSwapClient(ModManager<?, ?> manager, Supplier<Reason> unavailable, Backup backup, Path folder, Function<ResourceLocation, FontSet> fonts) {
        this.manager = manager;
        this.unavailable = unavailable;
        this.backup = backup;
        this.folder = folder;
        this.fonts = fonts;
        manager.onStep(log::add);
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    public void watchFolder() {
        watcher.execute(() -> {
            try {
                mods = new ModsFolder(folder);
                watcher.scheduleWithFixedDelay(() -> look(), 2, 2, TimeUnit.SECONDS);
            } catch (Exception e) {
                LOGGER.error("Cannot watch {}", folder, e);
            }
        });
    }

    private void look() {
        try {
            for (Path jar : mods.poll()) {
                previews.remove(jar);
                synchronized (pending) { pending.add(jar); }
                log.add("found", jar.getFileName().toString());
                Component name = Component.literal(jar.getFileName().toString());
                Minecraft mc = Minecraft.getInstance();
                // The screens already show it in a tab, and the notice would cover the tabs.
                if (!(mc.screen instanceof HotSwapScreen)) mc.execute(() -> SystemToast.add(mc.getToasts(), TOAST, Component.translatable("hotswap.toast.title"),
                        Component.translatable("hotswap.toast.text", name)));
            }
        } catch (Exception e) {
            LOGGER.warn("Cannot look at {}", folder, e);
        }
    }

    /** A jar the player already agreed to, so nobody asks about it. */
    public void arrived(Path jar) throws IOException {
        if (mods != null) mods.accept(jar);
        ignore(jar);
    }

    interface Work<T> { T run() throws Exception; }

    /** Runs {@code work} while no other change can start, with a copy of the world first if {@code backUp}. */
    <T> T exclusively(boolean backUp, Work<T> work) throws Exception {
        try {
            return changes.submit(() -> {
                busy = true;
                try {
                    if (backUp) log.add("backup", backup.make().getFileName().toString());
                    return work.run();
                } finally {
                    blockers.clear();
                    previews.clear();
                    busy = false;
                }
            }).get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    /** Null when mods cannot be downloaded in this game. */
    public DownloadsClient downloads() { return downloads; }

    public void downloads(DownloadsClient downloads) { this.downloads = downloads; }

    public Path folder() { return folder; }

    Function<ResourceLocation, FontSet> fonts() { return fonts; }

    public SessionLog log() { return log; }

    Path sourceOf(String id) { return manager.sourceOf(id); }

    /** Whether changing this mod closes the world first. */
    boolean closesWorld(String id) { return manager.closesWorld(id); }

    List<String> usersOf(String id) { return manager.usersOf(id); }

    /** Null when mods can be changed now. */
    public Reason unavailable() { return manager.isBroken() ? Reason.of("broken") : unavailable.get(); }

    public boolean isBusy() { return busy; }

    /** How the last request ended, or what is happening now. */
    public Component message() { return message; }

    public List<ModManager.Entry> mods() { return manager.list(); }

    /** Jars that appeared or changed and nobody decided about yet. */
    public List<Path> pending() {
        synchronized (pending) {
            pending.removeIf(jar -> !Files.exists(jar));
            return List.copyOf(pending);
        }
    }

    public void ignore(Path jar) {
        synchronized (pending) { pending.remove(jar); }
    }

    /** What a waiting jar brings. {@code mod} is null when it is not a mod. {@code reasons} is empty when it can be loaded now. */
    public record Preview(InstalledMod mod, List<Reason> reasons, boolean closesWorld) {}

    /** Null until the jar is read, in the background. */
    public Preview preview(Path jar) {
        Preview known = previews.get(jar);
        if (known == null && !busy && checking.add(jar)) {
            changes.execute(() -> {
                try {
                    if (busy) return;
                    ModManager.Review review = manager.review(List.of(jar), List.of());
                    List<Reason> reasons = Stream.concat(review.restart().stream(), review.problems().stream()).distinct().toList();
                    previews.put(jar, new Preview(review.mods().isEmpty() ? null : review.mods().getFirst(), reasons, review.closesWorld()));
                } catch (Throwable t) {
                    LOGGER.error("Could not read {}", jar, t);
                    previews.put(jar, new Preview(null, List.of(Reason.of("unreadable", jar.getFileName().toString())), false));
                } finally {
                    checking.remove(jar);
                }
            });
        }
        return known;
    }

    /** Why this mod cannot be changed live, or null until it is checked, in the background. */
    public List<Reason> blockers(String id) {
        List<Reason> known = blockers.get(id);
        if (known == null && !busy && checking.add(id)) {
            changes.execute(() -> {
                try {
                    if (!busy) blockers.put(id, manager.blockers(id));
                } catch (Throwable t) {
                    LOGGER.error("Could not check {}", id, t);
                    blockers.put(id, List.of(Reason.of("failed", t.toString())));
                } finally {
                    checking.remove(id);
                }
            });
        }
        return known;
    }

    public CompletableFuture<Outcome> turnOff(ModManager.Entry mod, boolean backUp) {
        return request("off", mod.name(), backUp, () -> manager.turnOff(mod.id()));
    }

    public CompletableFuture<Outcome> turnOn(ModManager.Entry mod, boolean backUp) {
        return request("on", mod.name(), backUp, () -> loaded(manager.sourceOf(mod.id()), manager.turnOn(mod.id())));
    }

    public CompletableFuture<Outcome> reload(ModManager.Entry mod, boolean backUp) {
        return request("reload", mod.name(), backUp, () -> loaded(manager.sourceOf(mod.id()), manager.reload(mod.id())));
    }

    public CompletableFuture<Outcome> load(Path jar, boolean backUp) {
        return request("load", jar.getFileName().toString(), backUp, () -> {
            Outcome outcome = manager.load(jar);
            ignore(jar); // decided: it runs, or the list or the message says why not
            return outcome;
        });
    }

    /** The newest version of this jar is the one running, so there is nothing left to ask. */
    private Outcome loaded(Path jar, Outcome outcome) {
        if (outcome.done() && jar != null) ignore(jar);
        return outcome;
    }

    private CompletableFuture<Outcome> request(String action, String name, boolean backUp, Supplier<Outcome> change) {
        busy = true;
        message = Component.translatable("hotswap.working." + action, name);
        return CompletableFuture.supplyAsync(() -> {
            Outcome outcome;
            try {
                if (backUp) {
                    Path zip = backup.make();
                    LOGGER.info("World saved to {}", zip);
                    log.add("backup", zip.getFileName().toString());
                }
                outcome = change.get();
            } catch (Throwable t) {
                LOGGER.error("The backup failed, so nothing was changed", t);
                outcome = new Outcome(Outcome.Kind.REFUSED, List.of(Reason.of("backup")));
            }
            LOGGER.info("{} {}: {} {}", action, name, outcome.kind(), outcome.reasons());
            message = describe(action, name, outcome);
            log.add(switch (outcome.kind()) { case DONE -> "done"; case REFUSED -> "refused"; case ROLLED_BACK -> "failed"; case BROKEN -> "broken"; }, name, message);
            blockers.clear();
            previews.clear();
            busy = false;
            return outcome;
        }, changes);
    }

    private static Component describe(String action, String name, Outcome outcome) {
        return switch (outcome.kind()) {
            case DONE -> Component.translatable("hotswap.done." + action, name).withStyle(ChatFormatting.GREEN);
            case REFUSED -> Component.translatable("hotswap.refused", name, text(outcome.reasons())).withStyle(ChatFormatting.GOLD);
            case ROLLED_BACK -> Component.translatable("hotswap.rolled_back", name, text(outcome.reasons())).withStyle(ChatFormatting.GOLD);
            case BROKEN -> Component.translatable("hotswap.broken", name).withStyle(ChatFormatting.RED);
        };
    }

    /** One sentence for each kind of reason, naming at most three examples. */
    public static Component text(List<Reason> reasons) {
        Map<String, List<Reason>> kinds = new LinkedHashMap<>();
        for (Reason reason : reasons) kinds.computeIfAbsent(reason.key(), k -> new ArrayList<>()).add(reason);
        var text = Component.empty();
        kinds.values().forEach(same -> {
            if (!text.getSiblings().isEmpty()) text.append(" ");
            if (same.size() == 1 || same.getFirst().args().size() != 1) {
                for (int i = 0; i < same.size(); i++) text.append(i == 0 ? "" : " ").append(text(same.get(i)));
                return;
            }
            var names = Component.literal(String.join(", ", same.stream().limit(3).map(r -> r.args().getFirst()).toList()));
            if (same.size() > 3) names.append(" ").append(Component.translatable("hotswap.and_more", same.size() - 3));
            text.append(Component.translatable(same.getFirst().key(), names));
        });
        return text;
    }

    /** The end of the reason's key, such as {@code mixins}. */
    static String kind(Reason reason) { return reason.key().substring(reason.key().lastIndexOf('.') + 1); }

    /** A kind of reason in one or two words. */
    static String label(String kind) { return I18n.exists("hotswap.check." + kind) ? I18n.get("hotswap.check." + kind) : I18n.get("hotswap.check.other"); }

    static String kinds(List<Reason> reasons) {
        return reasons.stream().map(reason -> label(kind(reason))).distinct().collect(Collectors.joining(", "));
    }

    public static Component text(Reason reason) { return Component.translatable(reason.key(), reason.args().toArray()); }
}
