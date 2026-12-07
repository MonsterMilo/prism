package prism.core.game;

/**
 * Names for the client's naming scheme ("mcp" for Lunar, "srg" for Forge, "notch" for vanilla).
 * Code names a member by its MCP and SRG names and a class by its MCP name; vanilla's names come
 * from {@link Vanilla}. Game data has its own table ({@link Names}).
 */
public final class Remap {
    private Remap() {}

    public static boolean vanilla(String mappings) { return "notch".equals(mappings); }

    /** A method or field: {@code mcp} on Lunar, {@code srg} on Forge, its vanilla name on vanilla. */
    public static String member(String mappings, String mcp, String srg) {
        if ("srg".equals(mappings)) return srg;
        if (vanilla(mappings)) {
            if (!srg.startsWith("func_") && !srg.startsWith("field_")) return srg;   // not Minecraft's (e.g. Netty's channelActive)
            String n = Vanilla.MEMBERS.get(srg);
            if (n == null) throw new IllegalArgumentException("no vanilla name for " + srg);
            return n;
        }
        return mcp;
    }

    /** A class by its MCP name, dotted ({@code net.minecraft.client.Minecraft}) or internal ({@code net/minecraft/...}). */
    public static String cls(String mappings, String mcp) {
        if (!vanilla(mappings) || !mcp.startsWith("net")) return mcp;
        boolean internal = mcp.indexOf('/') >= 0;
        String n = Vanilla.CLASSES.get(internal ? mcp.replace('/', '.') : mcp);
        if (n == null) {
            if (mcp.startsWith("net.minecraftforge") || mcp.startsWith("net/minecraftforge")) return mcp;   // not on vanilla
            throw new IllegalArgumentException("no vanilla name for " + mcp);
        }
        return n;   // vanilla classes have no package: the same in both forms
    }

    /** A class's simple name as the client has it ({@code "NetworkManager"} is {@code "ek"} on vanilla). */
    public static String simple(String mappings, String mcpSimple) {
        if (!vanilla(mappings)) return mcpSimple;
        for (java.util.Map.Entry<String, String> e : Vanilla.CLASSES.entrySet()) {
            if (e.getKey().endsWith("." + mcpSimple)) return e.getValue();
        }
        throw new IllegalArgumentException("no vanilla name for " + mcpSimple);
    }

    /** A descriptor written with MCP class names, e.g. {@code (Lnet/minecraft/network/Packet;)V}. */
    public static String desc(String mappings, String desc) {
        if (!vanilla(mappings) || desc.indexOf('L') < 0) return desc;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < desc.length()) {
            char c = desc.charAt(i);
            if (c == 'L') {
                int end = desc.indexOf(';', i);
                sb.append('L').append(cls(mappings, desc.substring(i + 1, end))).append(';');
                i = end + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** A packet's class name as the client has it, from its MCP name ("net.minecraft.network.play.server.S3APacketTabComplete"). */
    public static String packetClass(String mappings, String mcp) {
        if (!vanilla(mappings)) return mcp;
        String simple = mcp.substring(mcp.lastIndexOf('.') + 1);
        for (java.util.Map.Entry<String, String> e : Vanilla.PACKETS.entrySet()) if (e.getValue().equals(simple)) return e.getKey();
        throw new IllegalArgumentException("no vanilla name for " + mcp);
    }

    /** A packet's name as MCP has it ("S02PacketChat"), on every client. */
    public static String packetName(Class<?> c) {
        if (c.getName().indexOf('.') < 0) {   // vanilla: no packages
            String mcp = Vanilla.PACKETS.get(c.getName());
            if (mcp != null) return mcp;
        }
        return c.getSimpleName();
    }
}
