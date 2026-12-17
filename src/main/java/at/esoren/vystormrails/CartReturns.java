package at.esoren.vystormrails;

import static at.esoren.vystormrails.RailsFlags.Key.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

/**
 * Carts that go back to their owner on exit or break, and claiming them later. Split out of
 * {@link RailsPlugin}; the state stays there. Server thread (Folia: the cart's or player's thread) only.
 * Internal, not API.
 */
public final class CartReturns {
    private final RailsPlugin rails;

    /** Internal, not API. */
    public CartReturns(RailsPlugin rails) { this.rails = rails; }

    /** A rider left his cart (VehicleExitEvent, MONITOR): the cart goes back to its owner. */
    void exit(VehicleExitEvent event) {
        if (!rails.returnOnExit || !(event.getVehicle() instanceof RideableMinecart cart) || !(event.getExited() instanceof Player player)) return;
        if (!survival(player) || !player.hasPermission("vystormrails.use") || !ownedBy(cart, player) || rails.trains.coupled(cart.getUniqueId())) return;
        if (player.getPersistentDataContainer().has(RailsPlugin.PARK, PersistentDataType.BYTE) || new Destinations(rails).scheduled(cart) || !rails.flags.allowed(CART_RETURN, player, cart.getLocation())) return;
        rails.tasks.entity(cart, () -> {
            if (cart.isValid() && !new Destinations(rails).scheduled(cart) && !rails.trains.coupled(cart.getUniqueId()) && cart.getPassengers().isEmpty() && player.isOnline()) {
                rails.holds.remove(cart.getUniqueId());
                returnCart(cart, player.getUniqueId(), rails.work().mine(player) ? player : null); // Folia: walked into another region: claim later
            }
        });
    }

    /** A player broke a cart (VehicleDestroyEvent, HIGH): it goes into his inventory instead of dropping. */
    void destroy(VehicleDestroyEvent event) {
        if (!rails.returnOnBreak || !(event.getVehicle() instanceof RideableMinecart cart) || !(event.getAttacker() instanceof Player player)) return;
        if (!survival(player) || !player.hasPermission("vystormrails.use")) return;
        if (!rails.flags.allowedOrTell(CART_RETURN, player, cart.getLocation())) return;
        event.setCancelled(true);
        cart.eject();
        rails.holds.remove(cart.getUniqueId());
        returnCart(cart, player.getUniqueId(), player);
    }

    void collect(Minecart cart) {
        rails.holds.remove(cart.getUniqueId());
        String owner = cart.getPersistentDataContainer().get(rails.ownerKey, PersistentDataType.STRING);
        if (owner != null) try {
            UUID id = UUID.fromString(owner);
            Player ownerOnline = rails.getServer().getPlayer(id);
            returnCart(cart, id, ownerOnline != null && rails.work().mine(ownerOnline) ? ownerOnline : null); // Folia: elsewhere: claim later
            return;
        } catch (IllegalArgumentException invalidOwner) { rails.getLogger().warning("Unrecognized cart owner: " + owner); }
        Location at = cart.getLocation();
        at.getWorld().dropItemNaturally(at, returnedItem(cart));
        cart.remove();
    }

    private Path returns(UUID ownerId) { return rails.getDataFolder().toPath().resolve("returns").resolve(ownerId.toString()); }

    void returnCart(Minecart cart, UUID ownerId, Player player) {
        Path folder = returns(ownerId);
        Path pending = folder.resolve(cart.getUniqueId() + ".yml");
        if (Files.isRegularFile(pending)) {
            cart.remove();
            if (player != null) rails.lang.send(player, "rail-claim");
            return;
        }
        if (player != null && survival(player) && player.getInventory().addItem(returnedItem(cart)).isEmpty()) {
            cart.remove();
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.4f, 1f);
            return;
        }
        try {
            Files.createDirectories(folder);
            var record = new org.bukkit.configuration.file.YamlConfiguration();
            record.set("material", cartMaterial(cart).name());
            record.set("name", cart.getCustomName());
            rails.core.data().files().write(pending,
                    record.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            cart.remove();
            if (player != null) rails.lang.send(player, "rail-claim");
        } catch (IOException failure) {
            cart.setVelocity(new Vector());
            rails.getLogger().severe("Cart return failed. Cart " + cart.getUniqueId() + " remains at " + cart.getLocation() + ": " + failure);
        }
    }

    public void pendingReturns(org.bukkit.event.player.PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Path folder = returns(player.getUniqueId());
        if (!Files.isDirectory(folder)) return;
        try (var entries = Files.newDirectoryStream(folder, "*.yml")) {
            if (entries.iterator().hasNext()) {
                if (RailSwitches.on(rails.getConfig(), RailSwitches.INFO)) rails.lang.send(player, "rail-claim");
                else claim(player);
            }
        } catch (IOException failure) { rails.getLogger().warning("Cannot check pending returns: " + failure); }
    }

    /** Internal, not API. */
    public void claim(Player player) {
        Path folder = returns(player.getUniqueId());
        if (!Files.isDirectory(folder)) { rails.lang.send(player, "rail-claimed", "count", 0); return; }
        int count = 0;
        try (var entries = Files.newDirectoryStream(folder, "*.yml")) {
            for (Path file : entries) {
                String id = file.getFileName().toString().replace(".yml", "");
                NamespacedKey receipt = new NamespacedKey(rails.owner, "returned/" + UUID.fromString(id));
                var data = player.getPersistentDataContainer();
                if (!data.has(receipt, PersistentDataType.BYTE)) {
                    var yaml = new org.bukkit.configuration.file.YamlConfiguration();
                    yaml.load(file.toFile());
                    Material material = Material.matchMaterial(yaml.getString("material", ""));
                    if (material == null || !material.name().endsWith("MINECART")) throw new IOException("Invalid return " + file.getFileName());
                    ItemStack item = namedCart(material, yaml.getString("name"));
                    if (!player.getInventory().addItem(item).isEmpty()) { rails.lang.send(player, "rail-claim"); break; }
                    data.set(receipt, PersistentDataType.BYTE, (byte) 1);
                    player.saveData();
                    count++;
                }
                Files.delete(file);
                data.remove(receipt);
            }
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException | RuntimeException failure) {
            rails.getLogger().severe("Cannot claim pending carts: " + failure);
        }
        rails.lang.send(player, "rail-claimed", "count", count);
    }

    private static Material cartMaterial(Minecart cart) {
        return switch (cart.getType().name()) {
            case "CHEST_MINECART", "MINECART_CHEST" -> Material.CHEST_MINECART;
            case "FURNACE_MINECART", "MINECART_FURNACE" -> Material.FURNACE_MINECART;
            case "HOPPER_MINECART", "MINECART_HOPPER" -> Material.HOPPER_MINECART;
            case "TNT_MINECART", "MINECART_TNT" -> Material.TNT_MINECART;
            case "COMMAND_BLOCK_MINECART", "MINECART_COMMAND" -> Material.COMMAND_BLOCK_MINECART;
            default -> Material.MINECART;
        };
    }

    private static ItemStack returnedItem(Minecart cart) {
        return namedCart(cartMaterial(cart), cart.getCustomName());
    }

    private static ItemStack namedCart(Material material, String name) {
        ItemStack item = new ItemStack(material);
        if (name != null) {
            var meta = item.getItemMeta();
            meta.setDisplayName(name);
            item.setItemMeta(meta);
        }
        return item;
    }

    boolean ownedBy(Minecart cart, Player player) {
        return player.getUniqueId().toString().equals(cart.getPersistentDataContainer().get(rails.ownerKey, PersistentDataType.STRING));
    }

    private static boolean survival(Player player) { return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE; }
}
