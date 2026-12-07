package prism.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

import prism.api.Logger;
import prism.api.event.PacketReceiveEvent;
import prism.api.event.PacketSendEvent;

/**
 * Tab in chat for Prism's commands. "/pr" + Tab: the server's answer gets our command names added.
 * "/prism o" + Tab: the question never goes to the server (it doesn't know /prism); the answer comes
 * from the command ({@link prism.api.command.Command#completer()}, else its usage text).
 *
 * <p>The game asks with C14PacketTabComplete (the text before the cursor) and shows what
 * S3APacketTabComplete holds. Their fields are found by type, so every naming scheme works.
 */
final class TabComplete {
    private final CommandRegistry commands;
    private final Logger log;
    private final java.util.function.Consumer<Object> receive;
    private final java.util.function.Consumer<Runnable> onClient;
    private final String answerClass;
    private final ClassLoader loader;

    /** Our command names for "/xy" while the server's answer is on its way (null: none). */
    private volatile String pendingLabel;
    private volatile long pendingAt;
    private volatile boolean failed;

    TabComplete(CommandRegistry commands, String answerClass, ClassLoader loader,
                java.util.function.Consumer<Object> receive, java.util.function.Consumer<Runnable> onClient, Logger log) {
        this.commands = commands;
        this.answerClass = answerClass;
        this.loader = loader;
        this.receive = receive;
        this.onClient = onClient;
        this.log = log;
    }

    /** Network thread. */
    void sent(PacketSendEvent e) {
        if (failed || !"C14PacketTabComplete".equals(e.name())) return;
        String text;
        try {
            text = (String) field(e.packet().getClass(), String.class).get(e.packet());
        } catch (Exception ex) {
            fail("can't read the Tab question", ex);
            return;
        }
        if (text == null || !text.startsWith(CommandRegistry.PREFIX)) return;
        String body = text.substring(CommandRegistry.PREFIX.length());
        if (body.isEmpty()) return;
        int space = -1;
        for (int i = 0; i < body.length(); i++) if (Character.isWhitespace(body.charAt(i))) { space = i; break; }
        if (space < 0) {
            // a command's name: the server answers with its own, ours join them
            pendingLabel = body;
            pendingAt = System.currentTimeMillis();
            return;
        }
        if (!commands.owns(body.substring(0, space))) return;
        e.cancel();
        onClient.accept(() -> {
            List<String> words = commands.complete(body);
            answer(words == null ? Collections.<String>emptyList() : words);
        });
    }

    /** Network thread. */
    void received(PacketReceiveEvent e) {
        String label = pendingLabel;
        if (label == null || failed || !"S3APacketTabComplete".equals(e.name())) return;
        pendingLabel = null;
        if (System.currentTimeMillis() - pendingAt > 5000) return;   // a late answer to something else
        List<String> ours = commands.labels(label);
        if (ours.isEmpty()) return;
        try {
            Object packet = e.packet();
            String[] theirs = (String[]) field(packet.getClass(), String[].class).get(packet);
            TreeSet<String> all = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            if (theirs != null) Collections.addAll(all, theirs);
            all.addAll(ours);
            e.replace(make(new ArrayList<>(all)));
        } catch (Exception ex) {
            fail("can't add Prism commands to the Tab answer", ex);
        }
    }

    private void answer(List<String> words) {
        try {
            receive.accept(make(words));
        } catch (IllegalStateException notConnected) {
            // left the server
        } catch (Exception ex) {
            fail("can't answer Tab", ex);
        }
    }

    private Object make(List<String> words) throws Exception {
        Class<?> c = Class.forName(answerClass, false, loader);
        Constructor<?> k = c.getDeclaredConstructor(String[].class);
        k.setAccessible(true);
        return k.newInstance((Object) words.toArray(new String[0]));
    }

    private static Field field(Class<?> c, Class<?> type) throws NoSuchFieldException {
        for (Field f : c.getDeclaredFields()) {
            if (f.getType() == type && !Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                return f;
            }
        }
        throw new NoSuchFieldException(type.getSimpleName() + " in " + c.getName());
    }

    private void fail(String what, Exception ex) {
        if (failed) return;
        failed = true;   // once: Tab then works as before
        log.error(what + " (Tab for Prism commands is off until restart)", ex);
    }
}
