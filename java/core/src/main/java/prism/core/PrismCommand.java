package prism.core;

import java.util.List;
import java.util.Locale;

import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.command.CommandException;
import prism.api.settings.SettingType;

/** {@code /prism}: the menu (no arguments), help, plugins, turning them on and off, settings, version. */
final class PrismCommand {
    private PrismCommand() {}

    static void register(CommandRegistry registry, PluginManager plugins, Catalog catalog, String version, String mappings,
                         java.util.function.Consumer<String> openMenu, Runnable openHudEditor,
                         java.util.function.Supplier<String> clientReport) {
        registry.owned("prism", "Prism").register(Command.builder("prism")
                .description("Prism itself")
                .usage("[menu|hud|help|plugins|browse|install|on|off|settings|set|version]")
                .completes(args -> complete(plugins, args))
                .executes(call -> {
                    String sub = call.args().isEmpty() ? "menu" : call.args().get(0).toLowerCase(Locale.ROOT);
                    switch (sub) {
                        case "menu": openMenu.accept(null); break;
                        case "browse": openMenu.accept("catalog"); break;
                        case "hud": openHudEditor.run(); break;
                        case "install": case "update": install(call, plugins, catalog); break;
                        case "help": registry.help(call); break;
                        case "plugins": list(call, plugins); break;
                        case "on": case "enable": toggle(call, plugins, true); break;
                        case "off": case "disable": toggle(call, plugins, false); break;
                        case "settings": settings(call, plugins); break;
                        case "set": set(call, plugins); break;
                        case "clientreport": call.reply(clientReport.get()); break;   // unlisted: for bug reports
                        case "version": call.reply("Prism §f" + version + Style.source(mappings + " names")); break;
                        default: throw CommandException.usage();
                    }
                })
                .build());
    }

    /** Tab: the subcommands, then a plugin for on/off/settings/set, then a setting's key for set. */
    private static List<String> complete(PluginManager plugins, List<String> args) {
        List<String> out = new java.util.ArrayList<>();
        String sub = args.get(0).toLowerCase(Locale.ROOT);
        if (args.size() == 1) {
            java.util.Collections.addAll(out, "menu", "hud", "help", "plugins", "browse", "install", "on", "off", "settings", "set", "version");
        } else if (args.size() == 2 && (sub.equals("on") || sub.equals("off") || sub.equals("enable") || sub.equals("disable")
                || sub.equals("settings") || sub.equals("set"))) {
            for (PluginManager.State s : plugins.states()) if (s.info != null) out.add(s.info.id());
        } else if (args.size() == 3 && sub.equals("set")) {
            PluginManager.State s = plugins.find(args.get(1));
            if (s != null && s.settings != null) {
                for (java.util.Map.Entry<String, List<PluginSettings.SettingImpl<?>>> section : s.settings.bySection())
                    for (PluginSettings.SettingImpl<?> st : section.getValue()) if (!st.type().valueless()) out.add(st.key());
            }
        }
        return out;
    }

    private static void list(CommandCall call, PluginManager plugins) {
        List<PluginManager.State> builtin = new java.util.ArrayList<>(), own = new java.util.ArrayList<>();
        for (PluginManager.State s : plugins.states()) (s.builtin ? builtin : own).add(s);
        if (!builtin.isEmpty()) call.reply(line("Built in", builtin));
        call.reply(own.isEmpty() ? "No plugins. Drop .jar files in the plugins folder." : line("Plugins §8(" + own.size() + ")", own));
    }

    private static String line(String title, List<PluginManager.State> list) {
        StringBuilder sb = new StringBuilder(title);
        for (int i = 0; i < list.size(); i++) {
            PluginManager.State s = list.get(i);
            sb.append(i == 0 ? Style.SEP : "§7, ");
            sb.append(s.enabled ? "§a" : s.error != null ? "§c" : "§7").append(s.name());
            if (s.info != null && !s.builtin) sb.append(" §8").append(s.info.version());
        }
        return sb.toString();
    }

    /** Installs or updates a plugin from the website's catalog; the reply comes when it's done. */
    private static void install(CommandCall call, PluginManager plugins, Catalog catalog) throws CommandException {
        if (call.args().size() < 2) throw new CommandException("Usage: §e/prism install <plugin>");
        String name = join(call, 1);
        catalog.load(false, () -> {
            Catalog.Entry e = catalog.find(name);
            if (e == null) {
                call.reply(catalog.entries() == null ? "§c" + catalog.error()
                        : "§cNo plugin called '" + name + "' on the website §8(see /prism browse)");
                return;
            }
            PluginManager.State s = MenuService.installedState(plugins, e.id);
            String have = s == null ? catalog.justInstalled(e.id) : s.info.version();
            if (have != null && Catalog.compare(e.version, have) <= 0) {
                call.reply("§f" + e.name + " " + have + " §7is already installed");
                return;
            }
            if (s != null && s.builtin) {
                call.reply("§f" + e.name + " §7is built into Prism");
                return;
            }
            if (e.needsNewerPrism()) {
                call.reply("§c" + e.name + " " + e.version + " needs Prism " + e.prism + " (this is " + Prism.VERSION + ")");
                return;
            }
            if (catalog.installing(e.id)) {
                call.reply("§f" + e.name + " §7is already being installed");
                return;
            }
            call.reply((have == null ? "Installing §f" : "Updating §f") + e.name + " " + e.version + "§7…");
            catalog.install(e, s == null ? null : s.file, error -> call.reply(error == null
                    ? "§aInstalled §f" + e.name + " " + e.version
                    : "§cCouldn't install " + e.name + ": " + error));
        });
    }

    private static void toggle(CommandCall call, PluginManager plugins, boolean on) throws CommandException {
        if (call.args().size() < 2) throw new CommandException("Usage: §e/prism " + (on ? "on" : "off") + " <plugin>");
        String name = join(call, 1);
        PluginManager.State s = plugins.find(name);
        if (s == null || s.info == null) throw new CommandException("No plugin called '" + name + "'");
        // never on the client thread: a plugin's onEnable/onDisable may wait for it
        plugins.setEnabledLater(s.info.id(), on, call::reply);
    }

    private static PluginManager.State running(CommandCall call, PluginManager plugins, String name) throws CommandException {
        PluginManager.State s = plugins.find(name);
        if (s == null) throw new CommandException("No plugin called '" + name + "'");
        if (s.settings == null) throw new CommandException(s.name() + " is off");
        return s;
    }

    private static void settings(CommandCall call, PluginManager plugins) throws CommandException {
        if (call.args().size() < 2) throw new CommandException("Usage: §e/prism settings <plugin>");
        PluginManager.State s = running(call, plugins, join(call, 1));
        List<prism.api.settings.Setting<?>> all = s.settings.all();
        if (all.isEmpty()) {
            call.reply("§f" + s.name() + " §7has no settings");
            return;
        }
        call.reply("Settings" + Style.SEP + "§f" + s.name() + Style.source("hover a row for its key"));
        for (java.util.Map.Entry<String, List<PluginSettings.SettingImpl<?>>> section : s.settings.bySection()) {
            List<PluginSettings.SettingImpl<?>> rows = new java.util.ArrayList<>();
            for (PluginSettings.SettingImpl<?> st : section.getValue()) if (!st.type().valueless()) rows.add(st);   // buttons and sources live in the menu
            if (rows.isEmpty()) continue;
            call.reply("§f" + section.getKey());
            for (int i = 0; i < rows.size(); i++) {
                PluginSettings.SettingImpl<?> st = rows.get(i);
                String hover = "§7Change it with\n§e/prism set " + s.info.id() + " " + st.key() + " <value>";
                CommandRegistry.reply(call, Style.row(st.label() + Style.DASH + shown(st), i == rows.size() - 1), hover);
            }
        }
    }

    /** A setting's value for chat, On/Off in colour. */
    private static String shown(PluginSettings.SettingImpl<?> st) {
        if (st.type() == SettingType.TOGGLE) return Boolean.TRUE.equals(st.get()) ? "§aOn" : "§cOff";
        return "§f" + st.display();
    }

    private static void set(CommandCall call, PluginManager plugins) throws CommandException {
        if (call.args().size() < 4) throw new CommandException("Usage: §e/prism set <plugin> <setting> <value>");
        PluginManager.State s = running(call, plugins, call.args().get(1));
        String key = call.args().get(2);
        PluginSettings.SettingImpl<?> impl = s.settings.impl(key);
        if (impl == null) throw new CommandException(s.name() + " has no setting '" + key + "'" + Style.source("see /prism settings " + s.info.id()));
        if (impl.type() == SettingType.SOURCE) throw new CommandException(impl.label() + ": turn it on and set its key on Sources and keys");
        if (impl.type().valueless()) {
            impl.press();
            call.reply("Pressed §f" + impl.label());
            return;
        }
        try {
            impl.setFromText(join(call, 3));
        } catch (IllegalArgumentException e) {
            throw new CommandException(impl.label() + ": " + e.getMessage());
        }
        call.reply(impl.label() + Style.SEP + "§f" + impl.display());
    }

    private static String join(CommandCall call, int from) {
        return String.join(" ", call.args().subList(from, call.args().size()));
    }
}
