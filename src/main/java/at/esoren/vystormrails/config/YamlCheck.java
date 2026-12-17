package at.esoren.vystormrails.config;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * A YAML file with a syntax error must never be saved over. Bukkit's {@code reloadConfig()} logs the error and leaves
 * an EMPTY config, so anything saved afterwards replaces the admin's file. This loads the file strictly first.
 * Stateless; any thread.
 * Internal, not API.
 */
public final class YamlCheck {
    private static final Pattern MARK = Pattern.compile("line (\\d+), column (\\d+)");

    private YamlCheck() {}

    /** Null for a missing or valid file, else "line L, column C: problem" (SnakeYAML's last mark is the problem). Internal, not API. */
    public static String problem(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            new YamlConfiguration().load(file);
            return null;
        } catch (InvalidConfigurationException invalid) {
            return describe(invalid);
        } catch (IOException | RuntimeException unreadable) {
            return String.valueOf(unreadable.getMessage());
        }
    }

    static String describe(Throwable failure) {
        String message = String.valueOf(failure.getMessage());
        String[] lines = message.split("\\R");
        String at = null, problem = null, previous = null;
        for (String line : lines) {
            Matcher mark = MARK.matcher(line);
            if (mark.find()) { at = "line " + mark.group(1) + ", column " + mark.group(2); problem = previous; continue; }
            String text = line.strip();
            if (!text.isEmpty() && !text.equals("^") && !line.startsWith("    ")) previous = text.replaceFirst("^[\\w.$]+(Exception|Error):\\s*", "");
        }
        if (at == null) return message.strip().replaceFirst("^[\\w.$]+(Exception|Error):\\s*", "");
        return problem == null || problem.isBlank() ? at : at + ": " + problem;
    }

    /**
     * The first step of start AND reload: reads {@code config.yml} unless it has a YAML error. A broken file is left
     * untouched and reported (SEVERE, once per call); on a reload nothing is read, so the last good settings stay
     * active; at start Bukkit's defaults from the jar are used. Returns the problem, or null when the file was read.
     * Internal, not API.
     */
    public static String readConfig(JavaPlugin plugin, boolean reload) {
        File file = new File(plugin.getDataFolder(), "config.yml");
        String problem = problem(file);
        if (problem == null) {
            plugin.reloadConfig();
            if (file.isFile()) try {
                Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT.write(
                        file.toPath().resolveSibling("config.last-good.yml"), Files.readAllBytes(file.toPath()));
            } catch (IOException failure) { plugin.getLogger().warning("Cannot save last good settings: " + failure); }
            return null;
        }
        boolean restored = false;
        File previous = new File(plugin.getDataFolder(), "config.last-good.yml");
        if (!reload && previous.isFile()) try {
            YamlConfiguration good = new YamlConfiguration();
            good.load(previous);
            var active = plugin.getConfig();
            for (String key : java.util.Set.copyOf(active.getKeys(false))) active.set(key, null);
            for (String key : good.getKeys(true)) if (!good.isConfigurationSection(key)) active.set(key, good.get(key));
            restored = true;
        } catch (IOException | InvalidConfigurationException failure) {
            plugin.getLogger().warning("Cannot read config.last-good.yml: " + failure);
        }
        plugin.getLogger().severe("config.yml has a YAML error at " + problem + ". The file was not changed; "
                + (reload ? "the last good settings stay active." : restored ? "settings from config.last-good.yml are active." : "the plugin runs with its default settings.")
                + " Fix the file and reload.");
        return problem;
    }

    /**
     * Loads a data file the plugin writes again later. A file with a YAML error is first copied aside
     * ({@link #backup}), so the next save cannot lose it, and an empty configuration is returned.
     * Internal, not API.
     */
    public static YamlConfiguration loadData(Path file, Logger log) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (file == null || !Files.isRegularFile(file)) return yaml;
        if (backup(file, log) != null) return yaml;
        try { yaml.load(file.toFile()); }
        catch (IOException | InvalidConfigurationException | RuntimeException unreadable) {
            log.severe(file.getFileName() + " could not be read (" + unreadable.getMessage() + ").");
        }
        return yaml;
    }

    /**
     * Before a data file that failed to parse is written again: copies it to {@code <name>.broken-<yyyyMMdd-HHmmss>}
     * and logs that. Returns the copy, or null when the file is missing or valid.
     */
    static Path backup(Path file, Logger log) {
        String problem = problem(file.toFile());
        if (problem == null) return null;
        return backup(file, log, problem);
    }

    /** Internal, not API. */
    public static Path backup(Path file, Logger log, String problem) {
        Path copy = file.resolveSibling(file.getFileName() + ".broken-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
                + "-" + java.util.UUID.randomUUID());
        try {
            Files.copy(file, copy, StandardCopyOption.COPY_ATTRIBUTES);
            log.severe(file.getFileName() + " could not be loaded: " + problem + ". Recovery copy: " + copy.getFileName());
            return copy;
        } catch (IOException failure) {
            log.severe(file.getFileName() + " has a YAML error at " + problem + " and could not be copied (" + failure.getMessage() + ").");
            return null;
        }
    }
}
