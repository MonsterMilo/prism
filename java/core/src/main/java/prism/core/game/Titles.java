package prism.core.game;

import prism.api.event.TitleEvent;

/** Reads the server's title packets (S45PacketTitle) into {@link TitleEvent}s; other kinds (times, clear) give null. */
public final class Titles {
    private final Mapped m;

    public Titles(String mappings, ClassLoader loader) { this.m = new Mapped(mappings, loader); }

    public TitleEvent read(Object packet) throws Exception {
        Object type = m.call("S45PacketTitle#getType", packet);
        String name = type instanceof Enum ? ((Enum<?>) type).name() : "";
        TitleEvent.Kind kind = name.equals("TITLE") ? TitleEvent.Kind.TITLE : name.equals("SUBTITLE") ? TitleEvent.Kind.SUBTITLE : null;
        Object message = kind == null ? null : m.call("S45PacketTitle#getMessage", packet);
        if (message == null) return null;
        String formatted = (String) m.call("IChatComponent#getFormattedText", message);
        return new TitleEvent(kind, formatted.replaceAll("§.", ""), formatted);
    }
}
