package dev.novaantonsito.hotswap.core.download;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/** What HotSwap needs from Modrinth's public API, v2. Blocks, so never call it from a game thread. */
public final class Modrinth {
    public record Project(String id, String slug, String title, String author, String description, long downloads) {}

    public record Need(String projectId, String versionId, boolean incompatible) {}

    public record Version(String id, String projectId, String number, boolean release, Instant published, List<Need> needs,
                          String fileName, URI url, String sha512, long size) {}

    /** Modrinth answered, but not with what was asked. */
    public static final class RefusedException extends IOException {
        public final int status;

        RefusedException(int status) {
            super("Modrinth answered " + status);
            this.status = status;
        }
    }

    public static final URI API = URI.create("https://api.modrinth.com/v2/");
    public static final URI FILES = URI.create("https://cdn.modrinth.com/");
    public static final int PAGE = 50;
    private static final long MAX_ANSWER = 64L << 20;
    private static final long MAX_FILE = 1L << 30;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI api;
    private final URI files;
    private final String userAgent;
    private final String loader;
    private final String gameVersion;

    public Modrinth(URI api, URI files, String userAgent, String loader, String gameVersion) {
        this.api = api;
        this.files = files;
        this.userAgent = userAgent;
        this.loader = loader;
        this.gameVersion = gameVersion;
    }

    /** Mods for this loader and game version. With no text, the most downloaded ones. */
    public List<Project> search(String text, int offset) throws IOException {
        String facets = new Gson().toJson(List.of(List.of("project_type:mod"), List.of("categories:" + loader), List.of("versions:" + gameVersion)));
        JsonObject answer = get("search?query=" + encode(text) + "&index=" + (text.isBlank() ? "downloads" : "relevance")
                + "&limit=" + PAGE + "&offset=" + offset + "&facets=" + encode(facets)).getAsJsonObject();
        return parse(() -> {
            List<Project> found = new ArrayList<>();
            for (JsonElement e : answer.getAsJsonArray("hits")) {
                JsonObject hit = e.getAsJsonObject();
                found.add(new Project(text(hit, "project_id"), text(hit, "slug"), text(hit, "title"), text(hit, "author"), text(hit, "description"), hit.get("downloads").getAsLong()));
            }
            return found;
        });
    }

    public Map<String, Project> projects(Collection<String> ids) throws IOException {
        if (ids.isEmpty()) return Map.of();
        JsonElement answer = get("projects?ids=" + encode(new Gson().toJson(ids)));
        return parse(() -> {
            Map<String, Project> found = new HashMap<>();
            for (JsonElement e : answer.getAsJsonArray()) {
                JsonObject p = e.getAsJsonObject();
                found.put(text(p, "id"), new Project(text(p, "id"), text(p, "slug"), text(p, "title"), "", text(p, "description"), p.get("downloads").getAsLong()));
            }
            return found;
        });
    }

    /** The newest release that fits this game, or the newest beta or alpha when there is no release. Null when nothing fits. */
    public Version newest(String projectId) throws IOException {
        JsonElement answer = get("project/" + encode(projectId) + "/version?loaders=" + encode(new Gson().toJson(List.of(loader)))
                + "&game_versions=" + encode(new Gson().toJson(List.of(gameVersion))));
        return parse(() -> {
            Version best = null;
            for (JsonElement e : answer.getAsJsonArray()) {
                Version v = version(e.getAsJsonObject());
                if (v == null) continue;
                if (best == null || (v.release && !best.release) || (v.release == best.release && v.published.isAfter(best.published))) best = v;
            }
            return best;
        });
    }

    /** Null when that version is not for this game. */
    public Version version(String versionId) throws IOException {
        JsonObject answer = get("version/" + encode(versionId)).getAsJsonObject();
        return parse(() -> {
            boolean fits = has(answer, "loaders", loader) && has(answer, "game_versions", gameVersion);
            return fits ? version(answer) : null;
        });
    }

    /** What Modrinth knows about these files, by SHA-512. Files it does not know are left out. */
    public Map<String, Version> identify(Collection<String> sha512) throws IOException {
        if (sha512.isEmpty()) return Map.of();
        return versions("version_files", sha512, new JsonObject());
    }

    /** Like {@link #newest(String)}, for many files at once and by the SHA-512 of each. */
    public Map<String, Version> newest(Collection<String> sha512) throws IOException {
        if (sha512.isEmpty()) return Map.of();
        JsonObject body = new JsonObject();
        body.add("loaders", new Gson().toJsonTree(List.of(loader)));
        body.add("game_versions", new Gson().toJsonTree(List.of(gameVersion)));
        Map<String, Version> found = new HashMap<>(versions("version_files/update", sha512, body));
        body.add("version_types", new Gson().toJsonTree(List.of("release")));
        found.putAll(versions("version_files/update", sha512, body));
        return found;
    }

    private Map<String, Version> versions(String path, Collection<String> sha512, JsonObject body) throws IOException {
        body.add("hashes", new Gson().toJsonTree(sha512));
        body.addProperty("algorithm", "sha512");
        JsonObject answer = send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build()).getAsJsonObject();
        return parse(() -> {
            Map<String, Version> found = new HashMap<>();
            for (var entry : answer.entrySet()) {
                Version v = version(entry.getValue().getAsJsonObject());
                if (v != null) found.put(entry.getKey(), v);
            }
            return found;
        });
    }

    /** Leaves a complete, checked file at {@code target}, or nothing. {@code progress} gets the bytes so far. */
    public void download(Version version, Path target, LongConsumer progress) throws IOException {
        // The address comes from the answer, so it is held to the one place Modrinth serves files from.
        if (!files.getScheme().equals(version.url.getScheme()) || !files.getRawAuthority().equals(version.url.getRawAuthority())) {
            throw new IOException("Not a Modrinth file: " + version.url);
        }
        if (version.size <= 0 || version.size > MAX_FILE) throw new IOException("Unexpected size: " + version.size);
        boolean complete = false;
        try {
            HttpResponse<InputStream> response = exchange(HttpRequest.newBuilder(version.url).header("User-Agent", userAgent).timeout(Duration.ofSeconds(30)).build());
            MessageDigest digest = sha512();
            long total = 0;
            try (InputStream in = response.body()) {
                if (response.statusCode() != 200) throw new RefusedException(response.statusCode());
                try (OutputStream out = Files.newOutputStream(target)) {
                    byte[] buffer = new byte[1 << 16];
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        total += n;
                        if (total > version.size) break;
                        digest.update(buffer, 0, n);
                        out.write(buffer, 0, n);
                        progress.accept(total);
                    }
                }
            }
            if (total != version.size || !HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(version.sha512)) {
                throw new DamagedException(version.fileName);
            }
            complete = true;
        } finally {
            if (!complete) Files.deleteIfExists(target);
        }
    }

    /** What arrived is not the file Modrinth describes. */
    public static final class DamagedException extends IOException {
        DamagedException(String file) { super(file + " does not match its SHA-512"); }
    }

    static MessageDigest sha512() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static Version version(JsonObject v) {
        JsonObject file = null;
        for (JsonElement e : v.getAsJsonArray("files")) {
            JsonObject f = e.getAsJsonObject();
            if (file == null || f.get("primary").getAsBoolean()) file = f;
            if (f.get("primary").getAsBoolean()) break;
        }
        if (file == null || !safeName(text(file, "filename"))) return null;
        List<Need> needs = new ArrayList<>();
        for (JsonElement e : v.getAsJsonArray("dependencies")) {
            JsonObject d = e.getAsJsonObject();
            String type = text(d, "dependency_type");
            if (type.equals("required") || type.equals("incompatible")) needs.add(new Need(orNull(d, "project_id"), orNull(d, "version_id"), type.equals("incompatible")));
        }
        return new Version(text(v, "id"), text(v, "project_id"), text(v, "version_number"), text(v, "version_type").equals("release"),
                Instant.parse(text(v, "date_published")), List.copyOf(needs), text(file, "filename"), URI.create(text(file, "url")),
                text(file.getAsJsonObject("hashes"), "sha512"), file.get("size").getAsLong());
    }

    /** The name becomes a file in the mods folder, also on Windows, so it must not lead anywhere else. */
    static boolean safeName(String name) {
        return name.length() <= 200 && name.endsWith(".jar") && !name.startsWith(".") && name.chars().noneMatch(c -> c < 32 || "/\\:*?\"<>|".indexOf(c) >= 0);
    }

    private static boolean has(JsonObject o, String list, String value) {
        for (JsonElement e : o.getAsJsonArray(list)) if (e.getAsString().equals(value)) return true;
        return false;
    }

    private static String text(JsonObject o, String key) { return o.get(key).getAsString(); }

    private static String orNull(JsonObject o, String key) { return o.get(key) == null || o.get(key).isJsonNull() ? null : text(o, key); }

    private static String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }

    private interface Reading<T> { T read(); }

    private static <T> T parse(Reading<T> reading) throws IOException {
        try {
            return reading.read();
        } catch (RuntimeException e) {
            throw new IOException("Modrinth's answer is not in the expected form", e);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(api.resolve(path)).header("User-Agent", userAgent).timeout(Duration.ofSeconds(30));
    }

    private JsonElement get(String path) throws IOException { return send(request(path).build()); }

    private JsonElement send(HttpRequest request) throws IOException {
        HttpResponse<InputStream> response = exchange(request);
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) throw new RefusedException(response.statusCode());
            byte[] body = in.readNBytes((int) MAX_ANSWER);
            return JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
        } catch (JsonParseException e) {
            throw new IOException("Modrinth's answer is not JSON", e);
        }
    }

    private HttpResponse<InputStream> exchange(HttpRequest request) throws IOException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }
}
