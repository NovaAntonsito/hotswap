package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The ids of the mods in a jar. {@code own} are its mods and {@code all} adds those of the jars inside it. */
public record JarIds(Set<String> own, Set<String> all) {
    private static final Pattern TABLE = Pattern.compile("^\\s*\\[{1,2}\\s*([^\\]]+?)\\s*\\]{1,2}");
    private static final Pattern ID = Pattern.compile("^\\s*modId\\s*=\\s*[\"']([^\"']+)[\"']");

    public static JarIds read(Path jar, String metadataPath) throws IOException {
        Set<String> own = new LinkedHashSet<>();
        Set<String> all = new LinkedHashSet<>();
        try (InputStream in = Files.newInputStream(jar)) {
            read(in, metadataPath, own, all, 0);
        } catch (IllegalArgumentException e) {
            throw new IOException("Unreadable jar " + jar, e);
        }
        all.addAll(own);
        return new JarIds(own, all);
    }

    private static void read(InputStream in, String metadataPath, Set<String> own, Set<String> all, int depth) throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
            if (entry.getName().equals(metadataPath)) {
                String table = "";
                for (String line : new String(zip.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    Matcher header = TABLE.matcher(line);
                    Matcher id = ID.matcher(line);
                    if (header.find()) table = header.group(1);
                    else if (table.equals("mods") && id.find()) (depth == 0 ? own : all).add(id.group(1));
                }
            } else if (depth < 4 && entry.getName().startsWith("META-INF/jarjar/") && entry.getName().endsWith(".jar")) {
                read(zip, metadataPath, own, all, depth + 1);
            }
        }
    }
}
