package prism.core.hook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import prism.api.Logger;
import prism.core.Native;

/**
 * Where patched game code finds its hook handlers: {@code prism.boot.HookTable.HOOKS}, a map in a
 * tiny class on the bootstrap class path, so every class loader sees the same one. It stays for
 * the life of the game (a JVM can't take a jar off that path), which is why it holds nothing but
 * a map. Clients whose class loaders don't look there fall back to system properties.
 */
final class BootTable {
    static final String CLASS = "prism/boot/HookTable";
    static final String FIELD = "HOOKS";

    private BootTable() {}

    /** The table, or null when it can't be set up here (no agent, an unusual path, an old JVM). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> open(Path dir, Logger log) {
        try {
            Class<?> c = find(null);
            if (c == null) {
                byte[] jar = jar();
                Path file = dir.resolve("prism-boot-" + hash(jar) + ".jar");
                if (!Files.isRegularFile(file) || Files.size(file) != jar.length) {
                    Files.createDirectories(dir);
                    Path tmp = Files.createTempFile(dir, "boot", ".tmp");
                    Files.write(tmp, jar);
                    try {
                        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException e) {   // another game has it open: it's the same file
                        Files.deleteIfExists(tmp);
                        if (!Files.isRegularFile(file)) throw e;
                    }
                }
                int r = Native.addToBoot(file.toAbsolutePath().toString());
                if (r != 0) {
                    log.info("hook table: using system properties (boot class path: " + r + ")");
                    return null;
                }
                c = find(null);
                if (c == null) {
                    log.info("hook table: using system properties (boot class not found)");
                    return null;
                }
            }
            return (Map<String, Object>) c.getField(FIELD).get(null);
        } catch (Throwable t) {
            log.warn("hook table: using system properties (" + t + ")");
            return null;
        }
    }

    /** Whether code defined by {@code loader} resolves the table to the boot class. */
    static boolean visibleFrom(ClassLoader loader) {
        Class<?> boot = find(null);
        return boot != null && boot == find(loader);
    }

    private static Class<?> find(ClassLoader loader) {
        try {
            return Class.forName(CLASS.replace('/', '.'), false, loader);
        } catch (Throwable t) {
            return null;
        }
    }

    /** public final class HookTable { public static final Map HOOKS = new ConcurrentHashMap(); } */
    static byte[] jar() throws IOException {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, CLASS, null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, FIELD, "Ljava/util/Map;",
                "Ljava/util/Map<Ljava/lang/String;Ljava/lang/Object;>;", null).visitEnd();
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitTypeInsn(Opcodes.NEW, "java/util/concurrent/ConcurrentHashMap");
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/util/concurrent/ConcurrentHashMap", "<init>", "()V", false);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, CLASS, FIELD, "Ljava/util/Map;");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        cw.visitEnd();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JarOutputStream j = new JarOutputStream(out)) {
            JarEntry e = new JarEntry(CLASS + ".class");
            e.setTime(0);   // the same bytes every time, so the file name (a hash) stays the same
            j.putNextEntry(e);
            j.write(cw.toByteArray());
            j.closeEntry();
        }
        return out.toByteArray();
    }

    private static String hash(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append(String.format("%02x", d[i]));
        return sb.toString();
    }
}
