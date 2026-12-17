package at.esoren.vystormrails.config;

import org.bukkit.configuration.ConfigurationSection;

/**
 * YAML accepts NaN and infinities, but cart physics requires finite numbers before clamping.
 * Stateless; any thread. Internal, not API.
 */
public final class ConfigNumbers {
    private ConfigNumbers() {}

    /** Internal, not API. */
    public static double read(ConfigurationSection config, String key, double fallback) {
        double value = config.getDouble(key, fallback);
        return Double.isFinite(value) ? value : fallback;
    }
}
