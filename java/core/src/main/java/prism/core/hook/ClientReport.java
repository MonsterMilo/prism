package prism.core.hook;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * logs/client.log, for bug reports: how this client changed the game methods Prism hooks. For each
 * hooked class, as the game runs it: the client's own code each hooked method calls, the methods
 * the client added, and whether each hook went in. Written only when the player types
 * /prism clientreport (the classes' bytes are kept from hooking until then). Holds no paths, names or keys.
 */
final class ClientReport {
    /** Classes that aren't the client's own: the JDK, libraries and Minecraft's (on vanilla names, the ones with no package). */
    private static final String[] NOT_CLIENT = {"java/", "javax/", "sun/", "jdk/", "org/lwjgl/", "com/google/", "io/netty/",
            "org/apache/", "com/mojang/", "net/minecraft/", "net/minecraftforge/", "org/objectweb/", "paulscode/", "tv/twitch/"};
    private static final int MAX_LINES = 40;

    private final Map<String, byte[]> classes = new LinkedHashMap<>();
    private final Map<String, List<Hook>> hooks = new LinkedHashMap<>();
    private final Map<String, String> outcome = new LinkedHashMap<>();

    /** The class's bytes as the game runs it (the first ones seen). */
    synchronized void saw(String cls, byte[] bytes) {
        if (bytes != null) classes.putIfAbsent(cls, bytes);   // the patcher only reads them
    }

    synchronized void hook(String cls, Hook h, String result) {
        List<Hook> l = hooks.computeIfAbsent(cls, k -> new ArrayList<>());
        l.removeIf(o -> o.id.equals(h.id));   // a hook put back again counts once
        l.add(h);
        outcome.put(h.id, result);
    }

    synchronized void write(Path logs, String prismVersion, String mappings, ClassLoader game) throws java.io.IOException {
        CRC32 crc = new CRC32();
        for (byte[] b : classes.values()) crc.update(b);
        for (Map.Entry<String, String> o : outcome.entrySet()) crc.update((o.getKey() + o.getValue()).getBytes(StandardCharsets.UTF_8));
        crc.update((prismVersion + mappings).getBytes(StandardCharsets.UTF_8));
        String head = "Prism client report " + String.format("%08x", crc.getValue());
        Path file = logs.resolve("client.log");
        StringBuilder sb = new StringBuilder(head).append('\n');
        sb.append("Prism ").append(prismVersion).append(", ").append(mappings).append(" names, Java ")
                .append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vendor")).append(")\n");
        sb.append("main ").append(mainClass()).append(", game loader ")
                .append(game == null ? "none" : game.getClass().getName()).append('\n');
        int placed = 0, unneeded = 0;
        for (List<Hook> l : hooks.values()) {
            for (Hook h : l) {
                String r = outcome.get(h.id);
                if ("ok".equals(r)) placed++;
                else if (r != null && (r.startsWith("not needed") || (h.optional && r.equals("class not on this client")))) unneeded++;
            }
        }
        sb.append("hooks ").append(placed).append(" of ").append(outcome.size() - unneeded).append(" placed");
        if (unneeded > 0) sb.append(", ").append(unneeded).append(" not needed on this client");
        sb.append('\n');
        for (Map.Entry<String, List<Hook>> e : hooks.entrySet()) {
            sb.append('\n');
            describe(sb, e.getKey(), classes.get(e.getKey()), e.getValue(), mappings);
        }
        Files.createDirectories(logs);
        Path tmp = logs.resolve("client.log.tmp");
        Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private void describe(StringBuilder sb, String cls, byte[] bytes, List<Hook> list, String mappings) {
        String mcp = list.get(0).owner;
        sb.append("class ").append(cls);
        if (!cls.equals(mcp)) sb.append(" (").append(mcp.substring(mcp.lastIndexOf('/') + 1)).append(')');
        if (bytes == null) {
            sb.append(": not seen\n");
            for (Hook h : list) sb.append("  hook ").append(h.id).append(": ").append(outcome.get(h.id)).append('\n');
            return;
        }
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_FRAMES);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        sb.append(": ").append(bytes.length).append(" bytes, crc ").append(String.format("%08x", crc.getValue()))
                .append(", ").append(cn.methods.size()).append(" methods, extends ").append(cn.superName);
        if (!cn.interfaces.isEmpty()) sb.append(", implements ").append(String.join(" ", cn.interfaces));
        sb.append('\n');
        List<String> added = new ArrayList<>();
        for (MethodNode m : cn.methods) if (added(m)) added.add(m.name + m.desc);
        if (!added.isEmpty()) lines(sb, "  added by the client: ", added);
        java.util.Set<MethodNode> done = new java.util.HashSet<>();
        for (Hook h : list) {
            sb.append("  hook ").append(h.id).append(" (").append(h.at.name().toLowerCase(java.util.Locale.ROOT));
            String name, desc;
            try {
                name = h.name(mappings);
                desc = h.desc(mappings);
                if (h.at == Hook.At.BEFORE_CALL) sb.append(' ').append(h.callOwner(mappings)).append('.').append(h.callName(mappings));
            } catch (RuntimeException ex) {
                sb.append("): no name on this client\n");
                continue;
            }
            sb.append("): ").append(outcome.get(h.id)).append('\n');
            MethodNode m = null;
            for (MethodNode x : cn.methods) if (x.name.equals(name) && x.desc.equals(desc)) m = x;
            if (m == null) {
                sb.append("    ").append(name).append(desc).append(" not found\n");
                continue;
            }
            if (!done.add(m)) continue;   // another hook in the same method: listed once
            sb.append("    ").append(name).append(desc).append(": ").append(m.instructions.size()).append(" instructions\n");
            List<String> own = clientCode(m);
            if (own.isEmpty()) sb.append("    calls no client code\n");
            else lines(sb, "    client code: ", own);
        }
    }

    /** The client's own methods and fields this method uses, in order. */
    private static List<String> clientCode(MethodNode m) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (AbstractInsnNode n : m.instructions.toArray()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (client(mi.owner) || mi.name.indexOf('$') >= 0) out.add(mi.owner + "." + mi.name + mi.desc);
            } else if (n instanceof FieldInsnNode) {
                FieldInsnNode fi = (FieldInsnNode) n;
                if (client(fi.owner) || fi.name.indexOf('$') >= 0) out.add(fi.owner + "." + fi.name + " (field)");
            } else if (n instanceof InvokeDynamicInsnNode) {
                InvokeDynamicInsnNode d = (InvokeDynamicInsnNode) n;
                out.add("invokedynamic " + d.name + d.desc);
            }
        }
        return new ArrayList<>(out);
    }

    /** A method a tool made up (Mixin's handler$..., a lambda, a bridge). */
    private static boolean added(MethodNode m) {
        return m.name.indexOf('$') >= 0 || (m.access & Opcodes.ACC_SYNTHETIC) != 0;
    }

    static boolean client(String owner) {
        if (owner.startsWith("[")) return false;
        if (owner.indexOf('/') < 0) return false;   // Minecraft's own on vanilla names
        for (String p : NOT_CLIENT) if (owner.startsWith(p)) return false;
        return true;
    }

    private static void lines(StringBuilder sb, String label, List<String> items) {
        sb.append(label).append(items.size()).append('\n');
        for (int i = 0; i < items.size() && i < MAX_LINES; i++) sb.append("      ").append(items.get(i)).append('\n');
        if (items.size() > MAX_LINES) sb.append("      ... ").append(items.size() - MAX_LINES).append(" more\n");
    }

    /** The launch's main class (or jar's file name), and never its arguments: they can hold a sign-in token. */
    private static String mainClass() {
        String cmd = System.getProperty("sun.java.command", "").trim();
        if (cmd.isEmpty()) return "unknown";
        String first = cmd.split("\\s+")[0];
        first = first.substring(Math.max(first.lastIndexOf('/'), first.lastIndexOf('\\')) + 1);
        return first.matches("[\\w.$-]{1,120}") ? first : "unknown";
    }
}
