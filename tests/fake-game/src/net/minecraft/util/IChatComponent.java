package net.minecraft.util;
public interface IChatComponent { String getUnformattedText(); String getFormattedText(); ChatStyle getChatStyle(); java.util.List<IChatComponent> getSiblings(); IChatComponent appendSibling(IChatComponent c); }
