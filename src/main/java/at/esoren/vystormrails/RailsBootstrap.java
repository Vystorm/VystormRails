package at.esoren.vystormrails;

import org.bukkit.plugin.java.JavaPlugin;

/** Bukkit entry point. Checks the Core version and starts the Core-backed implementation. */
public final class RailsBootstrap extends JavaPlugin {
    static final String MIN_CORE = "0.91.0";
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
                var status = new java.util.HashMap<String, String>(java.util.Map.of("en", "No economy is connected.", "de", "Keine Wirtschaft angebunden.",
                        "fr", "Aucune économie connectée.", "es", "No hay ninguna economía conectada.", "it", "Nessuna economia collegata.",
                        "pt_br", "Nenhuma economia conectada.", "ru", "Экономика не подключена.", "zh_cn", "未连接经济插件。"));
                status.putAll(java.util.Map.of("nl", "Geen economie gekoppeld.", "pl", "Nie połączono żadnej ekonomii.", "id", "Tidak ada ekonomi yang terhubung.",
                        "ja", "経済プラグインが接続されていません。", "ko", "경제 플러그인이 연결되어 있지 않습니다.", "tr", "Hiçbir ekonomi bağlı değil.",
                        "vi", "Chưa kết nối kinh tế nào.", "el", "Δεν έχει συνδεθεί οικονομία."));
                for (String code : status.keySet()) text.addProperty(code, status.get(code) + " " + text.get(code).getAsString());
            }
            return new java.io.ByteArrayInputStream(definition.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    /** Returns the Core-backed implementation, or null before it started or after shutdown. */
    public Object fullPlugin() {
        return delegate;
    }

    @Override public void onEnable() {
        if (!Vystorm.vystorm_core.CoreApi.atLeast(MIN_CORE)) {
            getLogger().severe("Vystorm Core " + MIN_CORE + " or newer is required; please update Core first.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        RailsPlugin full = new RailsPlugin(this);
        delegate = full;
        economyReady = full::economyReady;
        shutdown = full::onDisable;
        full.onEnable();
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
