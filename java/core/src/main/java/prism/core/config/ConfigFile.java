package prism.core.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

import prism.api.json.Json;

/**
 * A JSON object file that other programs (the desktop app) may also write. Writes are atomic
 * (temp file + rename), and {@link #readIfChanged()} notices edits made by someone else.
 */
public final class ConfigFile {
    private final Path path;
    /** What the file held when we last read or wrote it ("" = missing). */
    private String known;

    public ConfigFile(Path path) { this.path = path; }

    public Path path() { return path; }

    /** The file's object; empty if missing. A broken file is kept as .bad and treated as empty. */
    public synchronized Map<String, Object> read() throws IOException {
        String text = load();
        known = text;
        return parse(text);
    }

    /** The file's object if it changed since we last read or wrote it, else null. */
    public synchronized Map<String, Object> readIfChanged() throws IOException {
        String text = load();
        if (text.equals(known)) return null;
        known = text;
        return parse(text);
    }

    /**
     * Writes {@code data} unless someone else changed the file since we last read or wrote it.
     * Returns false then (nothing written): read it again, merge, and write once more.
     */
    public synchronized boolean writeIfUnchanged(Map<String, Object> data) throws IOException {
        if (known != null && !load().equals(known)) return false;
        write(data);
        return true;
    }

    public synchronized void write(Map<String, Object> data) throws IOException {
        String text = Json.write(data);
        if (text.equals(known)) return;
        Files.createDirectories(path.getParent());
        // a name of its own: two games (or a game and the app) may save the same file at once
        Path tmp = path.resolveSibling(path.getFileName() + "." + Long.toHexString(System.nanoTime() ^ Thread.currentThread().getId() << 48) + ".tmp");
        Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
        known = text;
    }

    private String load() throws IOException {
        if (!Files.exists(path)) return "";
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parse(String text) throws IOException {
        if (text.trim().isEmpty()) return new LinkedHashMap<>();
        try {
            Object o = Json.parse(text);
            if (o instanceof Map) return (Map<String, Object>) o;
            throw new IllegalArgumentException("not a JSON object");
        } catch (IllegalArgumentException | ClassCastException e) {
            Files.copy(path, path.resolveSibling(path.getFileName() + ".bad"), StandardCopyOption.REPLACE_EXISTING);
            throw new IOException(path.getFileName() + " is broken (" + e.getMessage() + "); saved a copy as .bad", e);
        }
    }
}
