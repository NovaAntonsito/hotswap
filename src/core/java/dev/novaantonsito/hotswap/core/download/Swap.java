package dev.novaantonsito.hotswap.core.download;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Moves files as a group: all of them or none. Also a small program of its own, which waits for the
 * game to close and then makes the moves that a locked jar did not allow. For that it must stay a
 * single class that needs nothing but Java.
 */
public final class Swap {
    private Swap() {}

    /** Each move is {from, to}. Nothing is ever overwritten. */
    public static void apply(List<Path[]> moves) throws IOException {
        int made = 0;
        try {
            for (Path[] move : moves) {
                move(move[0], move[1]);
                made++;
            }
        } catch (IOException e) {
            try {
                undo(moves.subList(0, made));
            } catch (IOException again) {
                e.addSuppressed(again);
            }
            throw e;
        }
    }

    public static void undo(List<Path[]> moves) throws IOException {
        IOException failed = null;
        for (int i = moves.size() - 1; i >= 0; i--) {
            try {
                move(moves.get(i)[1], moves.get(i)[0]);
            } catch (IOException e) {
                if (failed == null) failed = e; else failed.addSuppressed(e);
            }
        }
        if (failed != null) throw failed;
    }

    private static void move(Path from, Path to) throws IOException {
        if (!Files.exists(from)) throw new NoSuchFileException(from.toString());
        if (Files.exists(to)) throw new FileAlreadyExistsException(to.toString());
        Files.createDirectories(to.getParent());
        try {
            Files.move(from, to);
        } catch (IOException e) {
            // Between two disks a move is a copy and a delete, and only the delete may have failed.
            if (Files.exists(from)) Files.deleteIfExists(to);
            throw e;
        }
    }

    /** Groups are separated by an empty line and a move takes two lines. */
    static List<List<Path[]>> read(Path plan) throws IOException {
        List<List<Path[]>> groups = new ArrayList<>();
        List<Path[]> group = new ArrayList<>();
        List<String> lines = new ArrayList<>(Files.readAllLines(plan));
        lines.add("");
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).isEmpty()) {
                if (!group.isEmpty()) groups.add(group);
                group = new ArrayList<>();
            } else if (i + 1 < lines.size() && !lines.get(i + 1).isEmpty()) {
                group.add(new Path[] {Path.of(lines.get(i)), Path.of(lines.get(++i))});
            }
        }
        return groups;
    }

    static void write(Path plan, List<List<Path[]>> groups) throws IOException {
        if (groups.isEmpty()) {
            Files.deleteIfExists(plan);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (List<Path[]> group : groups) {
            for (Path[] move : group) {
                lines.add(move[0].toString());
                lines.add(move[1].toString());
            }
            lines.add("");
        }
        Files.write(plan, lines);
    }

    /** Arguments: the process to wait for and the file with the moves. */
    public static void main(String[] args) throws Exception {
        ProcessHandle.of(Long.parseLong(args[0])).ifPresent(game -> game.onExit().join());
        Path plan = Path.of(args[1]);
        if (!Files.exists(plan)) return;
        List<List<Path[]>> left = read(plan);
        // An antivirus or the closing game may hold a jar a little longer.
        for (int attempt = 0; attempt < 40 && !left.isEmpty(); attempt++) {
            if (attempt > 0) Thread.sleep(250);
            List<List<Path[]>> failed = new ArrayList<>();
            for (List<Path[]> group : left) {
                try {
                    apply(group);
                } catch (NoSuchFileException | FileAlreadyExistsException e) {
                    System.out.println("Given up, the files changed meanwhile: " + e);
                } catch (IOException e) {
                    System.out.println("Not yet: " + e);
                    failed.add(group);
                }
            }
            left = failed;
        }
        write(plan, left);
    }
}
