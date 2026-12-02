package prism.builtin.nicks;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import prism.api.json.Json;

/**
 * The skin check: a nicked player who kept their own skin still carries their real name in the
 * skin's data. Hypixel's own nick skins carry someone else's, so those are left out (the list in
 * nick-skins.txt is every skin in Hypixel's nick menu, by texture hash).
 */
final class Skins {
    private final Set<String> nickSkins = new HashSet<>();

    Skins() {
        try (InputStream in = Skins.class.getResourceAsStream("/nick-skins.txt")) {
            if (in == null) return;
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (!line.isEmpty()) nickSkins.add(line);
            }
        } catch (Exception ignored) {
            // without the list every skin counts as a real one's: the check stays off then
        }
    }

    boolean ready() { return !nickSkins.isEmpty(); }

    /**
     * The real name in a nick's skin, or null: when the skin isn't one of Hypixel's nick skins and
     * names someone other than the nick.
     */
    String realName(String nick, String textures) {
        if (textures == null || nickSkins.isEmpty()) return null;
        Object skin;
        try {
            skin = Json.parse(new String(Base64.getDecoder().decode(textures.trim()), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return null;
        }
        String owner = Json.str(skin, "profileName");
        String url = Json.str(skin, "textures.SKIN.url");
        if (owner == null || url == null || owner.equalsIgnoreCase(nick)) return null;
        if (!owner.matches("[A-Za-z0-9_]{1,16}")) return null;
        String hash = url.substring(url.lastIndexOf('/') + 1);
        return nickSkins.contains(hash) ? null : owner;
    }
}
