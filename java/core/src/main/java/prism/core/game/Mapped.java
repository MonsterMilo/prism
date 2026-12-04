package prism.core.game;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.Type;

/**
 * Finds game classes, fields and methods by their {@link Names} key under the client's naming scheme
 * ("mcp" for Lunar, "srg" for Forge, "notch" for vanilla), and reads them. Found members are cached.
 */
final class Mapped {
    private final int column;   // 0 mcp, 1 srg, 2 notch
    private final ClassLoader loader;
    private final Map<String, String[]> classes = new HashMap<>(), fields = new HashMap<>(), methods = new HashMap<>();
    private final Map<String, Object> found = new ConcurrentHashMap<>();

    Mapped(String mappings, ClassLoader loader) {
        this.column = "srg".equals(mappings) ? 1 : "notch".equals(mappings) ? 2 : 0;
        this.loader = loader;
        for (String[] r : Names.CLASSES) classes.put(r[0], r);
        for (String[] r : Names.FIELDS) fields.put(r[0], r);
        for (String[] r : Names.METHODS) methods.put(r[0], r);
    }

    Class<?> cls(String key) {
        Object c = found.get(key);
        if (c != null) return (Class<?>) c;
        String[] r = classes.get(key);
        if (r == null) throw new IllegalArgumentException("unknown class " + key);
        try {
            Class<?> k = Class.forName(column == 2 ? r[2] : r[1], false, loader);
            found.put(key, k);
            return k;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("no class " + key + " (" + (column == 2 ? r[2] : r[1]) + ")", e);
        }
    }

    Field field(String key) {
        Object f = found.get(key);
        if (f != null) return (Field) f;
        String[] r = fields.get(key);
        if (r == null) throw new IllegalArgumentException("unknown field " + key);
        String name = r[1 + column];
        for (Class<?> c = owner(key); c != null; c = c.getSuperclass()) {
            try {
                Field x = c.getDeclaredField(name);
                x.setAccessible(true);
                found.put(key, x);
                return x;
            } catch (NoSuchFieldException ignored) {
                // declared further up
            }
        }
        throw new IllegalStateException("no field " + key + " (" + name + ")");
    }

    Method method(String key) {
        Object m = found.get(key);
        if (m != null) return (Method) m;
        String[] r = methods.get(key);
        if (r == null) throw new IllegalArgumentException("unknown method " + key);
        String name = r[2 + column], desc = column == 2 ? r[5] : r[1];
        Deque<Class<?>> todo = new ArrayDeque<>();
        todo.add(owner(key));
        while (!todo.isEmpty()) {
            Class<?> c = todo.poll();
            for (Method x : c.getDeclaredMethods()) {
                if (x.getName().equals(name) && Type.getMethodDescriptor(x).equals(desc)) {
                    x.setAccessible(true);
                    found.put(key, x);
                    return x;
                }
            }
            if (c.getSuperclass() != null) todo.add(c.getSuperclass());
            for (Class<?> i : c.getInterfaces()) todo.add(i);
        }
        throw new IllegalStateException("no method " + key + " (" + name + desc + ")");
    }

    private Class<?> owner(String key) { return cls(key.substring(0, key.indexOf('#'))); }

    /** A field's value; null if {@code on} is null. */
    Object get(String key, Object on) {
        if (on == null) return null;
        try {
            return field(key).get(on);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sets a field; nothing if {@code on} is null. */
    void set(String key, Object on, Object value) {
        if (on == null) return;
        try {
            field(key).set(on, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A static field's value. */
    Object getStatic(String key) {
        try {
            return field(key).get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Calls a static method. */
    Object callStatic(String key, Object... args) {
        try {
            return method(key).invoke(null, args);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException(key + " failed: " + cause, cause);
        }
    }

    /** Makes a new object with the constructor taking these (non-game) parameter types. */
    Object construct(String classKey, Class<?>[] types, Object... args) {
        String key = classKey + "#<init>" + java.util.Arrays.toString(types);
        try {
            java.lang.reflect.Constructor<?> c = (java.lang.reflect.Constructor<?>) found.get(key);
            if (c == null) {
                c = cls(classKey).getDeclaredConstructor(types);
                c.setAccessible(true);
                found.put(key, c);
            }
            return c.newInstance(args);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("new " + classKey + " failed: " + cause, cause);
        }
    }

    /** Calls a method; null if {@code on} is null. */
    Object call(String key, Object on, Object... args) {
        if (on == null) return null;
        try {
            return method(key).invoke(on, args);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException(key + " failed: " + cause, cause);
        }
    }
}
