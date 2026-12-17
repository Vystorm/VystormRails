package at.esoren.vystormrails.blocks;

import at.esoren.vystormrails.config.ConfigNumbers;
import at.esoren.vystormrails.RailSwitches;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Reads the {@code cart-blocks} section of config.yml into {@link CartBlocks} and lists the active blocks for
 * {@code /rails blocks}. Split out of CartBlocks; the settings stay there. Server thread only.
 * Internal, not API.
 */
public final class CartBlockConfig {
    private final CartBlocks blocks;

    CartBlockConfig(CartBlocks blocks) { this.blocks = blocks; }

    void load(ConfigurationSection config, Logger logger) {
        Map<Material, Double> ground = new EnumMap<>(Material.class);
        Set<Material> floatOn = EnumSet.noneOf(Material.class);
        blocks.jumpBlock = blocks.bounceBlock = blocks.shiftBlock = blocks.spinBlock = blocks.liftBlock = blocks.signalBlock = null;
        if (config == null) { blocks.ground = ground; blocks.floatOn = floatOn; return; }
        // 1.21.0: every cart block has its own switch; "none" and an empty list keep their meaning
        ConfigurationSection grounds = RailSwitches.on(config, "slide.enabled") ? config.getConfigurationSection("ground") : null;
        if (grounds != null)
            for (String key : grounds.getKeys(false)) {
                Material material = block(key, logger);
                if (material != null) ground.put(material, Math.clamp(ConfigNumbers.read(grounds, key, 0.5), 0.0, 0.999));
            }
        blocks.steer = config.getBoolean("steer.enabled", true);
        blocks.steerDegrees = Math.clamp(ConfigNumbers.read(config, "steer.degrees-per-tick", 4), 0, 20);
        blocks.pushSpeed = Math.clamp(ConfigNumbers.read(config, "steer.push-up-to", 0.3), 0, 1);
        blocks.jumpBlock = RailSwitches.on(config, "jump.enabled") ? block(config.getString("jump.block", "SLIME_BLOCK"), logger) : null;
        blocks.jumpPower = Math.clamp(ConfigNumbers.read(config, "jump.power", 0.5), 0, 3);
        blocks.jumpFactor = Math.clamp(ConfigNumbers.read(config, "jump.speed-factor", 0.4), 0, 3);
        blocks.jumpMin = Math.max(0, ConfigNumbers.read(config, "jump.min-speed", 0.2));
        blocks.airKeep = Math.clamp(ConfigNumbers.read(config, "jump.air-keep", 0.99), 0.5, 1.0);
        blocks.bounceBlock = RailSwitches.on(config, "bounce.enabled") ? block(config.getString("bounce.block", "SLIME_BLOCK"), logger) : null;
        blocks.bounceKeep = Math.clamp(ConfigNumbers.read(config, "bounce.keep", 0.8), 0, 1.5);
        blocks.shiftBlock = RailSwitches.on(config, "shift.enabled") ? block(config.getString("shift.block", "SLIME_BLOCK"), logger) : null;
        blocks.shiftRange = Math.clamp(config.getInt("shift.range", 4), 1, 8);
        blocks.spinBlock = RailSwitches.on(config, "spin.enabled") ? block(config.getString("spin.block", "MAGMA_BLOCK"), logger) : null;
        blocks.spinTicks = Math.clamp(config.getInt("spin.ticks", 20), 4, 200);
        blocks.spinReverse = config.getBoolean("spin.reverse", true);
        blocks.liftBlock = RailSwitches.on(config, "elevator.enabled") ? block(config.getString("elevator.block", "SCAFFOLDING"), logger) : null;
        blocks.liftSpeed = Math.clamp(ConfigNumbers.read(config, "elevator.speed", 0.25), 0.05, 2);
        blocks.liftHeight = Math.clamp(config.getInt("elevator.max-height", 64), 2, 384);
        if (RailSwitches.on(config, "float.enabled")) for (String name : config.getStringList("float.fluids")) {
            Material material = block(name, logger);
            if (material != null) floatOn.add(material);
        }
        blocks.floatSpeed = Math.clamp(ConfigNumbers.read(config, "float.speed", 0.35), 0.05, 1);
        blocks.visualFire = config.getBoolean("float.visual-fire", true);
        blocks.signalBlock = RailSwitches.on(config, "signal.enabled") ? block(config.getString("signal.block", "REDSTONE_LAMP"), logger) : null;
        blocks.clearAhead = Math.clamp(config.getInt("signal.clear-ahead", 8), 0, 32);
        blocks.ground = ground;
        blocks.floatOn = floatOn;
    }

    private static Material block(String name, Logger logger) {
        if (name == null || name.isBlank() || name.equalsIgnoreCase("none")) return null;
        Material material = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
        if (material == null || !material.isBlock()) { logger.warning("cart-blocks: unknown block " + name); return null; }
        return material;
    }

    /** The cart blocks switched on, in order, as {language key, block names} for {@code /rails blocks}. */

    List<String[]> describe() {
        List<String[]> lines = new ArrayList<>();
        Set<Material> slide = new TreeSet<>(), stick = new TreeSet<>();
        blocks.ground.forEach((material, keep) -> (keep >= 0.5 ? slide : stick).add(material));
        add(lines, "blocks-slide", slide);
        add(lines, "blocks-catch", stick);
        add(lines, "blocks-jump", blocks.jumpBlock);
        add(lines, "blocks-bounce", blocks.bounceBlock);
        add(lines, "blocks-shift", blocks.shiftBlock);
        add(lines, "blocks-spin", blocks.spinBlock);
        add(lines, "blocks-elevator", blocks.liftBlock);
        add(lines, "blocks-signal", blocks.signalBlock);
        add(lines, "blocks-float", new TreeSet<>(blocks.floatOn));
        return lines;
    }

    private static void add(List<String[]> lines, String key, Material material) {
        if (material != null) add(lines, key, Set.of(material));
    }

    static void add(List<String[]> lines, String key, Set<Material> materials) {
        if (materials.isEmpty()) return;
        StringBuilder names = new StringBuilder();
        for (Material material : materials) names.append(names.isEmpty() ? "" : ", ").append(name(material.name()));
        lines.add(new String[] {key, names.toString()});
    }

    /** SLIME_BLOCK -> "slime block", *COPPER -> "…copper". Internal, not API. */
    public static String name(String material) {
        String name = material.toLowerCase(Locale.ROOT).replace('_', ' ');
        return name.startsWith("*") ? "…" + name.substring(1) : name;
    }
}
