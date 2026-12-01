import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Checks the vanilla names in Names.java against a real Minecraft 1.8.9 client jar: every class,
 * field and method (with its descriptor) must exist, in the class or one it extends or implements.
 *
 * Run from the repository root:
 *
 *     java -cp asm.jar:asm-tree.jar tools/game-names/Verify.java client-1.8.9.jar
 */
public class Verify {
    static ZipFile jar;
    static final Map<String, ClassNode> cache = new HashMap<>();

    static ClassNode node(String name) throws Exception {
        if (cache.containsKey(name)) return cache.get(name);
        ZipEntry e = jar.getEntry(name.replace('.', '/') + ".class");
        ClassNode n = null;
        if (e != null) {
            n = new ClassNode();
            try (InputStream in = jar.getInputStream(e)) { new ClassReader(in).accept(n, ClassReader.SKIP_CODE); }
        }
        cache.put(name, n);
        return n;
    }

    /** The class and everything it extends or implements, inside the jar. */
    static List<ClassNode> lineage(String name) throws Exception {
        List<ClassNode> out = new ArrayList<>();
        List<String> todo = new ArrayList<>();
        todo.add(name);
        while (!todo.isEmpty()) {
            ClassNode n = node(todo.remove(0));
            if (n == null) continue;
            out.add(n);
            if (n.superName != null) todo.add(n.superName);
            todo.addAll(n.interfaces);
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        jar = new ZipFile(args[0]);
        String src = new String(Files.readAllBytes(Paths.get("java/core/src/main/java/prism/core/game/Names.java")), "UTF-8");
        Map<String, String> classes = new HashMap<>();
        int bad = 0, ok = 0;
        Matcher m = Pattern.compile("\\{(\"[^}]*\")\\},").matcher(src);
        while (m.find()) {
            String[] v = m.group(1).replace("\"", "").split(", ");
            String owner = v[0].contains("#") ? v[0].substring(0, v[0].indexOf('#')) : null;
            boolean found = false;
            if (v.length == 3) {                        // class
                classes.put(v[0], v[2]);
                found = node(v[2]) != null;
            } else if (v.length == 4) {                 // field: key, mcp, srg, notch
                for (ClassNode n : lineage(classes.get(owner)))
                    for (FieldNode f : n.fields) found |= f.name.equals(v[3]);
            } else {                                    // method: key, desc, mcp, srg, notch, notch desc
                for (ClassNode n : lineage(classes.get(owner)))
                    for (MethodNode mn : n.methods) found |= mn.name.equals(v[4]) && mn.desc.equals(v[5]);
            }
            if (found) ok++;
            else { bad++; System.out.println("MISSING " + String.join(" ", v)); }
        }
        System.out.println(ok + " found, " + bad + " missing");
        if (bad > 0 || ok == 0) System.exit(1);
    }
}
