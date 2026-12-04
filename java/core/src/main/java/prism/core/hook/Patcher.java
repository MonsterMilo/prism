package prism.core.hook;

import java.util.List;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Adds hook calls to a class's bytecode. Reports per hook whether it was placed. */
final class Patcher {
    /** Result per hook, same order as the input list: null = placed, else why not. */
    static final class Result {
        byte[] bytes;
        String[] problems;
    }

    /** Test only: classes whose first try leaves out stack map frames (so it fails verification). */
    private static final String DROP_FRAMES = System.getProperty("prism.test.dropFrames", "");
    /** Test only: a hook id placed so that the class can never pass verification. */
    private static final String BAD_HOOK = System.getProperty("prism.test.badHook", "");

    static Result patch(byte[] original, List<Hook> hooks, String mappings, boolean table) {
        return patch(original, hooks, mappings, table, null);
    }

    /**
     * @param table whether the hook handlers are in {@link BootTable} (else in system properties)
     * @param frames null to keep the class's stack map frames (adjusted by hand), else the game's
     *               class loader: ASM works every frame out again (the second try, see {@link Hooks})
     */
    static Result patch(byte[] original, List<Hook> hooks, String mappings, boolean table, ClassLoader frames) {
        ClassNode cn = new ClassNode();
        new ClassReader(original).accept(cn, ClassReader.EXPAND_FRAMES);
        Result r = new Result();
        r.problems = new String[hooks.size()];
        boolean changed = false;
        for (int i = 0; i < hooks.size(); i++) {
            Hook h = hooks.get(i);
            MethodNode m = find(cn, h.name(mappings), h.desc(mappings));
            if (m == null) {
                r.problems[i] = "method " + h.name(mappings) + h.desc(mappings) + " not found";
                continue;
            }
            if (h.cancelable && (h.at != Hook.At.HEAD || Type.getReturnType(m.desc) != Type.VOID_TYPE)) {
                r.problems[i] = "cancelable hooks must be at the head of a void method";
                continue;
            }
            String bad = checkWriteBack(m, h);
            if (bad != null) {
                r.problems[i] = bad;
                continue;
            }
            int placed = place(m, h, mappings, table);
            if (placed == 0 && h.at == Hook.At.BEFORE_CALL) {
                // another mod may have moved the method's body (Lunar wraps some with Mixin): try a copy of it
                for (MethodNode other : cn.methods) {
                    if (other == m || !other.desc.equals(m.desc) || !moved(other, m.name)) continue;
                    placed = place(other, h, mappings, table);
                    if (placed > 0) break;
                }
            }
            if (placed == 0) r.problems[i] = "no injection point in " + m.name + calls(m);
            else changed = true;
        }
        if (changed) {
            if (frames == null && cn.name.equals(DROP_FRAMES)) {
                for (MethodNode m : cn.methods) for (AbstractInsnNode n : m.instructions.toArray()) if (n instanceof FrameNode) m.instructions.remove(n);
            }
            ClassWriter cw = frames == null ? new ClassWriter(ClassWriter.COMPUTE_MAXS) : new FrameWriter(frames);
            cn.accept(cw);
            r.bytes = cw.toByteArray();
        }
        return r;
    }

    /** Works out stack map frames, asking the game's class loader for the classes they name. */
    private static final class FrameWriter extends ClassWriter {
        private final ClassLoader loader;

        FrameWriter(ClassLoader loader) {
            super(ClassWriter.COMPUTE_FRAMES);
            this.loader = loader;
        }

        @Override
        protected ClassLoader getClassLoader() { return loader; }

        @Override
        protected String getCommonSuperClass(String a, String b) {
            try {
                Class<?> c = Class.forName(a.replace('/', '.'), false, loader), d = Class.forName(b.replace('/', '.'), false, loader);
                if (c.isAssignableFrom(d)) return a;
                if (d.isAssignableFrom(c)) return b;
                if (c.isInterface() || d.isInterface()) return "java/lang/Object";
                do {
                    c = c.getSuperclass();
                } while (c != null && !c.isAssignableFrom(d));
                return c == null ? "java/lang/Object" : c.getName().replace('.', '/');
            } catch (Throwable t) {
                return "java/lang/Object";
            }
        }
    }

    /** A method that may hold another's moved body: named after it, or made up by a tool (synthetic, or a $ in its name). */
    private static boolean moved(MethodNode m, String name) {
        return m.name.contains(name) || (m.access & Opcodes.ACC_SYNTHETIC) != 0 || m.name.indexOf('$') >= 0;
    }

    /** " (calls a.b, c.d, ...)": what the method calls, for the log when a hook can't find its spot. */
    private static String calls(MethodNode m) {
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (AbstractInsnNode n : m.instructions.toArray()) {
            if (!(n instanceof MethodInsnNode)) continue;
            MethodInsnNode mi = (MethodInsnNode) n;
            seen.add(mi.owner.substring(mi.owner.lastIndexOf('/') + 1) + "." + mi.name);
            if (seen.size() >= 25) break;
        }
        return seen.isEmpty() ? "" : " (calls " + String.join(", ", seen) + ")";
    }

    private static String checkWriteBack(MethodNode m, Hook h) {
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        for (int i : h.writeBack) {
            int slot = h.argLocals[i];
            if (!isStatic && slot == 0) return "can't write back 'this'";
            int sort = typeOfSlot(Type.getArgumentTypes(m.desc), isStatic, slot).getSort();
            if (sort != Type.OBJECT && sort != Type.ARRAY && sort != Type.INT && sort != Type.BOOLEAN)
                return "write back only works for object, int and boolean parameters";
        }
        return null;
    }

    private static MethodNode find(ClassNode cn, String name, String desc) {
        for (MethodNode m : cn.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m;
        return null;
    }

    private static int place(MethodNode m, Hook h, String mappings, boolean table) {
        int count = 0;
        switch (h.at) {
            case HEAD: {
                AbstractInsnNode first = m.instructions.getFirst();
                m.instructions.insertBefore(first, call(m, h, first, mappings, table));
                if (h.id.equals(BAD_HOOK)) {   // test only: a void method returning a value never verifies
                    InsnList bad = new InsnList();
                    bad.add(new InsnNode(Opcodes.ACONST_NULL));
                    bad.add(new InsnNode(Opcodes.ARETURN));
                    m.instructions.insertBefore(first, bad);
                }
                count = 1;
                break;
            }
            case TAIL:
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    int op = n.getOpcode();
                    if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                        m.instructions.insertBefore(n, call(m, h, null, mappings, table));
                        count++;
                    }
                }
                break;
            case BEFORE_CALL:
                String callName = h.callName(mappings);
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    if (n instanceof MethodInsnNode) {
                        MethodInsnNode mi = (MethodInsnNode) n;
                        if (mi.owner.equals(h.callOwner(mappings)) && mi.name.equals(callName) && mi.desc.equals(h.callDesc(mappings))) {
                            m.instructions.insertBefore(n, call(m, h, null, mappings, table));
                            count++;
                        }
                    }
                }
                break;
        }
        return count;
    }

    /**
     * ((Predicate) HookTable.HOOKS.get(key)).test(new Object[]{...}) (or System.getProperties()
     * in place of the table), then either pop, or (cancelable, HEAD only) "if true: return".
     */
    private static InsnList call(MethodNode m, Hook h, AbstractInsnNode next, String mappings, boolean table) {
        InsnList l = new InsnList();
        if (table) {
            l.add(new FieldInsnNode(Opcodes.GETSTATIC, BootTable.CLASS, BootTable.FIELD, "Ljava/util/Map;"));
            l.add(new LdcInsnNode(h.key()));
            l.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        } else {
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
            l.add(new LdcInsnNode(h.key()));
            l.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        }
        l.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Predicate"));
        l.add(new IntInsnNode(Opcodes.BIPUSH, h.argLocals.length));
        l.add(new TypeInsnNode(Opcodes.ANEWARRAY, "java/lang/Object"));
        Type[] params = Type.getArgumentTypes(m.desc);
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        int arrayLocal = -1;
        if (h.writeBack.length > 0) {   // keep the array in a new local to read the values back
            arrayLocal = m.maxLocals;
            m.maxLocals += 1;
            l.add(new InsnNode(Opcodes.DUP));
            l.add(new VarInsnNode(Opcodes.ASTORE, arrayLocal));
        }
        for (int i = 0; i < h.argLocals.length; i++) {
            int slot = h.argLocals[i];
            Type t = typeOfSlot(params, isStatic, slot);
            l.add(new InsnNode(Opcodes.DUP));
            l.add(new IntInsnNode(Opcodes.BIPUSH, i));
            l.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
            box(l, t);
            l.add(new InsnNode(Opcodes.AASTORE));
        }
        l.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Predicate", "test", "(Ljava/lang/Object;)Z", true));
        for (int i : h.writeBack) {   // args[i] -> its local (the result stays on the stack meanwhile)
            int slot = h.argLocals[i];
            l.add(new VarInsnNode(Opcodes.ALOAD, arrayLocal));
            l.add(new IntInsnNode(Opcodes.BIPUSH, i));
            l.add(new InsnNode(Opcodes.AALOAD));
            Type t = typeOfSlot(params, isStatic, slot);
            if (t.getSort() == Type.INT) {
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Integer"));
                l.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I", false));
                l.add(new VarInsnNode(Opcodes.ISTORE, slot));
            } else if (t.getSort() == Type.BOOLEAN) {
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/Boolean"));
                l.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false));
                l.add(new VarInsnNode(Opcodes.ISTORE, slot));
            } else {
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, t.getInternalName()));
                l.add(new VarInsnNode(Opcodes.ASTORE, slot));
            }
        }
        if (!h.cancelable) {
            l.add(new InsnNode(Opcodes.POP));
            return l;
        }
        // if (!result) jump over the return
        LabelNode resume = existingLabelWithFrame(next);
        boolean needFrame = resume == null;
        if (needFrame) resume = new LabelNode();
        l.add(new JumpInsnNode(Opcodes.IFEQ, resume));
        l.add(new InsnNode(Opcodes.RETURN));   // cancelable hooks are only placed on void methods
        if (needFrame) {
            l.add(resume);
            l.add(new FrameNode(Opcodes.F_NEW, 0, null, 0, null));
            FrameNode f = (FrameNode) l.getLast();
            f.local = initialLocals(m, isStatic, h.owner(mappings));
            f.stack = new java.util.ArrayList<>();
        }
        return l;
    }

    /** The method starts with a label that already has a frame: jump there instead of adding one. */
    private static LabelNode existingLabelWithFrame(AbstractInsnNode first) {
        AbstractInsnNode n = first;
        LabelNode label = null;
        while (n != null && (n instanceof LabelNode || n.getType() == AbstractInsnNode.LINE)) {
            if (n instanceof LabelNode && label == null) label = (LabelNode) n;
            n = n.getNext();
        }
        return label != null && n instanceof FrameNode ? label : null;
    }

    private static List<Object> initialLocals(MethodNode m, boolean isStatic, String owner) {
        List<Object> locals = new java.util.ArrayList<>();
        if (!isStatic) locals.add(owner);
        for (Type t : Type.getArgumentTypes(m.desc)) {
            switch (t.getSort()) {
                case Type.BOOLEAN: case Type.BYTE: case Type.CHAR: case Type.SHORT: case Type.INT:
                    locals.add(Opcodes.INTEGER); break;
                case Type.FLOAT: locals.add(Opcodes.FLOAT); break;
                case Type.LONG: locals.add(Opcodes.LONG); break;
                case Type.DOUBLE: locals.add(Opcodes.DOUBLE); break;
                default: locals.add(t.getInternalName());
            }
        }
        return locals;
    }

    private static Type typeOfSlot(Type[] params, boolean isStatic, int slot) {
        int s = isStatic ? 0 : 1;
        if (!isStatic && slot == 0) return Type.getObjectType("java/lang/Object");
        for (Type t : params) {
            if (s == slot) return t;
            s += t.getSize();
        }
        throw new IllegalArgumentException("slot " + slot + " is not a parameter");
    }

    private static void box(InsnList l, Type t) {
        String box;
        switch (t.getSort()) {
            case Type.BOOLEAN: box = "java/lang/Boolean"; break;
            case Type.BYTE: box = "java/lang/Byte"; break;
            case Type.CHAR: box = "java/lang/Character"; break;
            case Type.SHORT: box = "java/lang/Short"; break;
            case Type.INT: box = "java/lang/Integer"; break;
            case Type.FLOAT: box = "java/lang/Float"; break;
            case Type.LONG: box = "java/lang/Long"; break;
            case Type.DOUBLE: box = "java/lang/Double"; break;
            default: return;
        }
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, box, "valueOf", "(" + t.getDescriptor() + ")L" + box + ";", false));
    }
}
