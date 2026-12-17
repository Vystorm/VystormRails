package at.esoren.vystormrails;

import java.util.EnumMap;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.region.AreaFlag;

/** Internal, not API. */
public interface RailsFlags {
    enum Key {
        CART_BLOCKS, RAIL_SIGNS, RAIL_ROUTING, RAIL_SPEED, CART_COLLISIONS, CART_RETURN, TRAINS, FREIGHT, FARES;

        String id() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    }

    RailsFlags NONE = new RailsFlags() {};
    default boolean allowed(Key key, Location at) { return true; }
    default boolean allowed(Key key, Player player, Location at) { return true; }
    default boolean allowedOrTell(Key key, Player player, Location at) { return true; }

    static RailsFlags create(boolean supported, API core, Plugin plugin, Lang lang) {
        return supported ? new Registered(core, plugin, lang) : NONE;
    }

    final class Registered implements RailsFlags {
        private final EnumMap<Key, AreaFlag> flags = new EnumMap<>(Key.class);

        Registered(API core, Plugin plugin, Lang lang) {
            var registry = core.area().flags();
            for (Key key : Key.values()) {
                var kind = switch (key) {
                    case CART_RETURN, TRAINS, FARES -> AreaFlag.Kind.PLAYER;
                    default -> AreaFlag.Kind.WORLD;
                };
                String label = "area-flag." + key.id();
                flags.put(key, registry.register(plugin, key.id(), kind, lang.ref(label), lang.ref(label + "-desc")));
            }
        }

        public boolean allowed(Key key, Location at) { return flags.get(key).allowed(at); }
        public boolean allowed(Key key, Player player, Location at) { return flags.get(key).allowed(player, at); }
        public boolean allowedOrTell(Key key, Player player, Location at) { return flags.get(key).allowedOrTell(player, at); }
    }
}
