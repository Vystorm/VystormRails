package at.esoren.vystormrails;

import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/** Bukkit entry point. The full runtime is only constructed after checking Core's plugin metadata. */
public final class RailsBootstrap extends JavaPlugin {
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.\\d+)?(?:[-+].+)?");
    private Object delegate;
    private Runnable shutdown;
    private java.util.function.BooleanSupplier economyReady;

    @Override public java.io.InputStream getResource(String name) {
        var stream = super.getResource(name);
        if (!"setup.yml".equals(name) || stream == null || economyReady == null || economyReady.getAsBoolean()) return stream;
        return setupWithoutEconomy(stream);
    }

    static java.io.InputStream setupWithoutEconomy(java.io.InputStream original) {
        try (original) {
            var definition = com.google.gson.JsonParser.parseReader(
                    new java.io.InputStreamReader(original, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            for (var entry : definition.getAsJsonArray("questions")) {
                var question = entry.getAsJsonObject();
                if (!question.get("id").getAsString().equals("fares")) continue;
                question.addProperty("recommended", "off");
                var text = question.getAsJsonObject("text");
                var status = java.util.Map.of("en", "No economy is connected.", "de", "Keine Wirtschaft angebunden.",
                        "fr", "Aucune économie connectée.", "it", "Nessuna economia collegata.",
                        "pt_br", "Nenhuma economia conectada.", "ru", "Экономика не подключена.", "zh_cn", "未连接经济插件。");
                for (String code : status.keySet()) text.addProperty(code, status.get(code) + " " + text.get(code).getAsString());
            }
            return new java.io.ByteArrayInputStream(definition.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    /** Returns the Core-backed implementation, or null in Lite mode or after shutdown. */
    public Object fullPlugin() {
        return delegate;
    }

    @Override public void onEnable() {
        if (enableLiteIfNeeded(this, getServer().getPluginManager())) return;
        RailsPlugin full = new RailsPlugin(this);
        delegate = full;
        economyReady = full::economyReady;
        shutdown = full::onDisable;
        full.onEnable();
    }

    static boolean enableLiteIfNeeded(Plugin owner, PluginManager plugins) {
        Plugin core = plugins.getPlugin("vystorm_core");
        if (core != null && core.isEnabled() && supported(core.getDescription().getVersion())) return false;
        plugins.registerEvents(new LiteMode(), owner);
        owner.getLogger().info(LiteMode.MESSAGE);
        return true;
    }

    static boolean supported(String version) {
        var match = VERSION.matcher(version);
        if (!match.matches()) return false;
        try {
            return Integer.parseInt(match.group(1)) > 0 || Integer.parseInt(match.group(2)) >= 65;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    @Override public void onDisable() {
        economyReady = null;
        delegate = null;
        if (shutdown != null) {
            shutdown.run();
            shutdown = null;
        }
    }
}
