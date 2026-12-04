package prism.core;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;

import prism.api.Logger;

/**
 * Log file at logs/prism.log (previous run kept as prism.old.log). While another game running
 * Prism holds prism.log, this one logs to prism-<pid>.log instead of taking it over.
 */
final class CoreLog {
    /** Past this a broken plugin could fill the disk; the rest of the session isn't logged. */
    private static final long MAX_BYTES = 64L << 20;
    private static Writer out;
    private static long written;
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss");

    private static java.nio.channels.FileChannel lockFile;
    private static java.nio.channels.FileLock lock;

    static synchronized void open(Path logsDir) {
        try {
            Files.createDirectories(logsDir);
            String name = "prism";
            try {
                lockFile = java.nio.channels.FileChannel.open(logsDir.resolve("prism.lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                lock = lockFile.tryLock();
            } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
                lock = null;
            }
            if (lock == null) {
                String vm = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
                name = "prism-" + (vm.indexOf('@') > 0 ? vm.substring(0, vm.indexOf('@')) : Long.toHexString(System.nanoTime()));
                closeLock();
            }
            Path file = logsDir.resolve(name + ".log");
            if (lock != null) {
                if (Files.exists(file)) Files.move(file, logsDir.resolve("prism.old.log"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                deleteOldGameLogs(logsDir);
            } else {
                Files.deleteIfExists(file);   // a pid used before
            }
            written = 0;
            out = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            out = null;
        }
    }

    static synchronized void close() {
        closeLock();
        if (out == null) return;
        try {
            out.close();
        } catch (IOException ignored) {
        }
        out = null;
    }

    private static void closeLock() {
        try {
            if (lock != null) lock.release();
            if (lockFile != null) lockFile.close();
        } catch (IOException ignored) {
        }
        lock = null;
        lockFile = null;
    }

    /** prism-<pid>.log files of second games, kept for a week. */
    private static void deleteOldGameLogs(Path logsDir) {
        long old = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(logsDir, "prism-*.log")) {
            for (Path p : ds) {
                if (Files.getLastModifiedTime(p).toMillis() < old) Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    static synchronized void write(String level, String source, String msg, Throwable t) {
        StringBuilder line = new StringBuilder()
                .append(TIME.format(new Date())).append(' ').append(level)
                .append(" [").append(source).append("] ").append(msg);
        if (t != null) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            line.append('\n').append(sw.toString().trim());
        }
        String s = line.toString();
        if (out != null) {
            try {
                written += s.length() + 1;
                if (written > MAX_BYTES) {
                    out.write("log is full (" + (MAX_BYTES >> 20) + " MB): nothing more is written this session\n");
                    out.close();   // keeps prism.lock: another game started now must still use its own log
                    out = null;
                    return;
                }
                out.write(s);
                out.write('\n');
                out.flush();
            } catch (IOException ignored) {
            }
        }
    }

    static Logger forSource(String source) {
        return new Logger() {
            public void info(String msg) { write("INFO", source, msg, null); }
            public void warn(String msg) { write("WARN", source, msg, null); }
            public void error(String msg, Throwable t) { write("ERROR", source, msg, t); }
        };
    }
}
