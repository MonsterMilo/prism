package prism.core.menu;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import prism.core.game.Remap;

/**
 * Makes Prism's screen class at runtime: a subclass of Minecraft's GuiScreen whose methods call
 * {@link MenuBridge}. Generated (not compiled) because Prism isn't built against Minecraft, and
 * defined in a child of the core's class loader so it can see both the game and the bridge.
 */
final class ScreenFactory {
    private final String SCREEN;   // GuiScreen, as this client names it
    private static final String NAME = "prism/core/menu/PrismScreen";
    private static final String BRIDGE = "prism/core/menu/MenuBridge";

    private final String mappings;
    private final Class<?> minecraftClass;
    private Constructor<?> ctor;
    private Method display;
    private Field current;

    ScreenFactory(String mappings, Class<?> minecraftClass) {
        this.mappings = mappings;
        this.SCREEN = Remap.cls(mappings, "net/minecraft/client/gui/GuiScreen");
        this.minecraftClass = minecraftClass;
    }

    private String n(String mcp, String srg) { return Remap.member(mappings, mcp, srg); }

    /** Builds the class and finds displayGuiScreen; throws if this client doesn't have them. */
    synchronized void init() throws Exception {
        if (ctor != null) return;
        ClassLoader gameLoader = minecraftClass.getClassLoader();
        Class<?> screen = Class.forName(SCREEN.replace('/', '.'), false, gameLoader);
        display = minecraftClass.getMethod(n("displayGuiScreen", "func_147108_a"), screen);
        current = minecraftClass.getDeclaredField(n("currentScreen", "field_71462_r"));
        current.setAccessible(true);
        byte[] bytes = generate();
        Loader loader = new Loader(ScreenFactory.class.getClassLoader());
        Class<?> cls = loader.define(NAME.replace('/', '.'), bytes);
        ctor = cls.getConstructor();
    }

    /** True if any screen (chat, inventory, a menu) is open. */
    boolean anyScreen(Object minecraft) {
        try {
            init();
            return current.get(minecraft) != null;
        } catch (Exception e) {
            return true;   // can't tell: don't open over something
        }
    }

    /** The open screen's class name, "nothing" if none (for the log when the menu doesn't open). */
    String current(Object minecraft) {
        try {
            init();
            Object s = current.get(minecraft);
            return s == null ? "nothing" : s.getClass().getName();
        } catch (Throwable t) {
            return "unknown (" + t + ")";
        }
    }

    boolean isOpen(Object minecraft) {
        try {
            Object s = current.get(minecraft);
            return s != null && s.getClass().getName().equals(NAME.replace('/', '.'));
        } catch (Exception e) {
            return false;
        }
    }

    void open(Object minecraft) throws Exception { display.invoke(minecraft, ctor.newInstance()); }

    void close(Object minecraft) throws Exception {
        if (isOpen(minecraft)) display.invoke(minecraft, new Object[] {null});
    }

    private byte[] generate() {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, NAME, null, SCREEN, null);

        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, SCREEN, "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // drawScreen(mouseX, mouseY, partialTicks) -> MenuBridge.draw(mouseX, mouseY, partialTicks, width, height)
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, n("drawScreen", "func_73863_a"), "(IIF)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitVarInsn(Opcodes.FLOAD, 3);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, SCREEN, n("width", "field_146294_l"), "I");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, SCREEN, n("height", "field_146295_m"), "I");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "draw", "(IIFII)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        forward(cw, n("mouseClicked", "func_73864_a"), "(III)V", "mouseClicked");
        forward(cw, n("mouseReleased", "func_146286_b"), "(III)V", "mouseReleased");
        // mouseClickMove(x, y, button, timeSinceClick): pass the first three
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, n("mouseClickMove", "func_146273_a"), "(IIIJ)V", null, null);
        mv.visitCode();
        for (int i = 1; i <= 3; i++) mv.visitVarInsn(Opcodes.ILOAD, i);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "mouseDragged", "(III)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // keyTyped: the menu's; if Prism has gone meanwhile, the game's own (Esc closes the screen)
        String keyTyped = n("keyTyped", "func_73869_a");
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, keyTyped, "(CI)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "keyTyped", "(CI)Z", false);
        org.objectweb.asm.Label handled = new org.objectweb.asm.Label();
        mv.visitJumpInsn(Opcodes.IFNE, handled);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, SCREEN, keyTyped, "(CI)V", false);
        mv.visitLabel(handled);
        mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // handleMouseInput: the game's own handling (clicks, drags), then the wheel
        String handle = n("handleMouseInput", "func_146274_d");
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, handle, "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, SCREEN, handle, "()V", false);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "mouseInput", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, n("doesGuiPauseGame", "func_73868_f"), "()Z", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, n("onGuiClosed", "func_146281_b"), "()V", null, null);
        mv.visitCode();
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "closed", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    /** A method taking three ints, passed straight to the bridge. */
    private static void forward(ClassWriter cw, String name, String desc, String bridgeMethod) {
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        mv.visitCode();
        for (int i = 1; i <= 3; i++) mv.visitVarInsn(Opcodes.ILOAD, i);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, bridgeMethod, desc, false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static final class Loader extends ClassLoader {
        Loader(ClassLoader parent) { super(parent); }

        Class<?> define(String name, byte[] b) { return defineClass(name, b, 0, b.length); }
    }
}
