package dev.novaantonsito.hotswap.game;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Reason;
import dev.novaantonsito.hotswap.core.download.Downloads;
import dev.novaantonsito.hotswap.core.download.Modrinth;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/** What the screen for finding mods talks to. The network and the disk stay away from the game threads. */
public final class DownloadsClient {
    /** CurseForge's number for the loader in the address of a search. */
    public static final int CURSEFORGE_FORGE = 1, CURSEFORGE_NEOFORGE = 6;
    private static final Logger LOGGER = LogUtils.getLogger();

    /** A line of the screen. {@code update} is null for a search result. */
    public record Row(Modrinth.Project project, Downloads.Update update) {}

    private final HotSwapClient hotswap;
    private final Downloads downloads;
    private final Modrinth modrinth;
    private final int curseForgeLoader;
    private final ExecutorService network = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "HotSwap downloads");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Set<String> installed = Set.of();
    private volatile boolean busy;
    private volatile Component message = Component.empty();
    /** What the screen shows. Each new question makes the answers to older ones useless. */
    private volatile List<Row> rows = List.of();
    private volatile boolean searching;
    private volatile boolean more;
    private int question;

    public DownloadsClient(HotSwapClient hotswap, Downloads downloads, int curseForgeLoader) {
        this.hotswap = hotswap;
        this.downloads = downloads;
        this.modrinth = downloads.modrinth();
        this.curseForgeLoader = curseForgeLoader;
    }

    /** True from the moment a mod is asked for until it is installed or not. */
    public boolean isBusy() { return busy; }

    public boolean isSearching() { return searching; }

    public Component message() { return message; }

    public void clearMessage() { message = Component.empty(); }

    public List<Row> rows() { return rows; }

    public boolean isInstalled(Modrinth.Project project) { return installed.contains(project.id()); }

    public String curseForgePage(String text) {
        return "https://www.curseforge.com/minecraft/search?class=mc-mods&search=" + URLEncoder.encode(text, StandardCharsets.UTF_8)
                + "&version=" + SharedConstants.getCurrentVersion().getName() + "&gameVersionTypeId=" + curseForgeLoader;
    }

    // --- lists. All called from the game thread. ---

    private interface Answer { List<Row> get() throws Exception; }

    private void ask(boolean keep, Answer answer) {
        int mine = ++question;
        List<Row> before = keep ? rows : List.of();
        rows = before;
        searching = true;
        network.execute(() -> {
            List<Row> found = List.of();
            Component problem = null;
            try {
                found = answer.get();
            } catch (Throwable t) {
                problem = describe(t);
            }
            List<Row> now = new ArrayList<>(before);
            for (Row row : found) if (now.stream().noneMatch(r -> r.project.id().equals(row.project.id()))) now.add(row);
            Component text = problem;
            Minecraft.getInstance().execute(() -> {
                if (mine != question) return;
                rows = List.copyOf(now);
                searching = false;
                if (text != null) message = text;
            });
        });
    }

    public void search(String text) {
        more = false;
        ask(false, () -> {
            List<Row> found = page(text, 0);
            try {
                installed = Set.copyOf(downloads.installed().keySet());
            } catch (IOException e) {
                LOGGER.warn("Cannot tell which mods are installed", e);
            }
            return found;
        });
    }

    /** The next page of the same search, if there is one. */
    public void searchMore(String text) {
        if (searching || !more) return;
        int offset = rows.size();
        ask(true, () -> page(text, offset));
    }

    private List<Row> page(String text, int offset) throws IOException {
        List<Modrinth.Project> found = modrinth.search(text, offset);
        more = found.size() == Modrinth.PAGE;
        return found.stream().map(p -> new Row(p, null)).toList();
    }

    public void searchUpdates() {
        more = false;
        ask(false, () -> downloads.updates().stream().map(u -> new Row(u.project(), u)).toList());
    }

    // --- installing ---

    /** Finds out what the mod needs. {@code then} runs on the game thread, only if it can be installed. */
    public void plan(Modrinth.Project project, Consumer<Downloads.Plan> then) {
        busy = true;
        message = Component.translatable("hotswap.download.planning", project.title());
        network.execute(() -> {
            try {
                Downloads.Plan plan = downloads.plan(project);
                if (plan.problems().isEmpty()) {
                    message = Component.empty();
                    Minecraft.getInstance().execute(() -> then.accept(plan));
                } else {
                    message = nothing(project.title(), plan.problems());
                }
            } catch (Throwable t) {
                message = describe(t);
            } finally {
                busy = false;
            }
        });
    }

    /** {@code backUp} copies the open world first, even if the mod ends up waiting for a restart: the button says so. */
    public CompletableFuture<Downloads.Result> install(Downloads.Plan plan, boolean backUp) {
        busy = true;
        String name = plan.items().getLast().project().title();
        message = Component.translatable("hotswap.download.downloading", name, 0);
        return CompletableFuture.supplyAsync(() -> {
            try {
                Downloads.Fetched fetched = downloads.fetch(plan, part -> message = Component.translatable("hotswap.download.downloading", name, (int) (part * 100)));
                if (!fetched.review().problems().isEmpty()) {
                    downloads.discard(fetched);
                    message = nothing(name, fetched.review().problems());
                    return Downloads.Result.NOTHING;
                }
                for (Downloads.Item item : plan.items()) hotswap.log().add("download", item.project().title(), Component.literal(item.version().fileName()));
                message = Component.translatable("hotswap.download.installing", name);
                boolean live = fetched.live() && hotswap.unavailable() == null;
                Downloads.Installation done;
                try {
                    done = hotswap.exclusively(backUp, () -> downloads.install(fetched, live));
                } catch (Exception e) {
                    downloads.discard(fetched); // nothing to delete unless the copy of the world failed
                    throw e;
                }
                String step = switch (done.result()) { case LIVE -> "done"; case AT_RESTART, ON_CLOSE -> "placed"; case NOTHING -> "refused"; case BROKEN -> "broken"; };
                LOGGER.info("Install {}: {} {}", name, done.result(), done.reasons());
                message = switch (done.result()) {
                    case LIVE -> Component.translatable("hotswap.download.live", name).withStyle(ChatFormatting.GREEN);
                    case AT_RESTART -> Component.translatable("hotswap.download.at_restart", name, HotSwapClient.text(done.reasons())).withStyle(ChatFormatting.GOLD);
                    case ON_CLOSE -> Component.translatable("hotswap.download.on_close", name, HotSwapClient.text(done.reasons())).withStyle(ChatFormatting.GOLD);
                    case NOTHING -> nothing(name, done.reasons());
                    case BROKEN -> Component.translatable("hotswap.broken", name).withStyle(ChatFormatting.RED);
                };
                hotswap.log().add(step, name, message);
                if (done.result() != Downloads.Result.NOTHING) {
                    Set<String> now = new HashSet<>(installed);
                    for (Downloads.Item item : plan.items()) now.add(item.project().id());
                    installed = Set.copyOf(now);
                    Minecraft.getInstance().execute(() -> rows = rows.stream().filter(r -> r.update == null || !r.project.id().equals(plan.items().getLast().project().id())).toList());
                }
                return done.result();
            } catch (Throwable t) {
                message = describe(t);
                return Downloads.Result.NOTHING;
            } finally {
                busy = false;
            }
        }, network);
    }

    private static Component nothing(String name, List<Reason> reasons) {
        return Component.translatable("hotswap.download.nothing", name, HotSwapClient.text(reasons)).withStyle(ChatFormatting.GOLD);
    }

    private static Component describe(Throwable t) {
        LOGGER.warn("Modrinth request failed", t);
        Component text = switch (t) {
            case Modrinth.RefusedException e when e.status == 429 -> Component.translatable("hotswap.download.error.limit");
            case Modrinth.RefusedException e -> Component.translatable("hotswap.download.error.answer", e.status);
            case Modrinth.DamagedException e -> Component.translatable("hotswap.download.error.damaged");
            case java.net.ConnectException e -> Component.translatable("hotswap.download.error.connection");
            case java.net.http.HttpTimeoutException e -> Component.translatable("hotswap.download.error.connection");
            default -> Component.translatable("hotswap.download.error.other", t.toString());
        };
        return text.copy().withStyle(ChatFormatting.RED);
    }
}
