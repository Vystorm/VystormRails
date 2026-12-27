package at.esoren.vystormrails;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core._uiMethods.settings.SetupDefinition;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T-364 (1.26.0): the setup.yml gameplay section parses with Core's own parser against the shipped config.yml, lists
 * every gameplay switch of the audit, and a fresh install starts with all of them off (empty carts pick up mobs as in
 * vanilla); menus, map, destinations and cart pickup stay on.
 */
class SetupGameplayTest {
    private static final List<String> GAMEPLAY = List.of("speed-blocks.enabled", "speed.slow-before-curves",
            "cart-blocks.slide.enabled", "cart-blocks.steer.enabled", "cart-blocks.jump.enabled", "cart-blocks.bounce.enabled",
            "cart-blocks.shift.enabled", "cart-blocks.spin.enabled", "cart-blocks.elevator.enabled", "cart-blocks.float.enabled",
            "cart-blocks.signal.enabled", "collisions.push-mobs", "collisions.pass-through-players", "trains.enabled",
            "signs.enabled", "routing.enabled", "freight.enabled", "fares.enabled");

    private static SetupDefinition.Target t(String path) { return new SetupDefinition.Target("config.yml", path); }

    @Test void givenShippedSetup_whenParsedByCore_thenEveryGameplaySwitchIsDeclaredAndStartsOff() throws Exception {
        var gameplay = SetupDefinition.fromResources(Path.of("src/main/resources")).gameplay();
        assertTrue(gameplay.declared());
        for (String path : GAMEPLAY) assertTrue(gameplay.switches().contains(t(path)), path);
        assertEquals(GAMEPLAY.size(), gameplay.switches().size(), "no switch outside the audit row");
        var inert = gameplay.inertValues();
        for (String path : GAMEPLAY) assertEquals(false, inert.get(t(path)), path);
        assertEquals(true, inert.get(t("collisions.empty-carts-pick-up-mobs")), "vanilla mob pickup while collisions are off");
        for (String stays : List.of("map.enabled", "stations.enabled", "destinations.enabled", "speedometer", "pickup.on-exit",
                "pickup.on-break", "info.enabled", "favorites.enabled", "tutorial.enabled"))
            assertFalse(inert.containsKey(t(stays)), stays + " is not gameplay (owner-approved audit)");
    }

    @Test void givenEveryGroup_whenRead_thenItHasAllSevenLanguagesAndTheChoicesResolve() throws Exception {
        var gameplay = SetupDefinition.fromResources(Path.of("src/main/resources")).gameplay();
        for (var group : gameplay.groups())
            for (String code : List.of("en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
                assertFalse(group.label().getOrDefault(code, "").isBlank(), group.id() + " label " + code);
                assertFalse(group.description().getOrDefault(code, "").isBlank(), group.id() + " description " + code);
            }
        assertEquals(7, gameplay.groupsOf("all").size());
        assertFalse(gameplay.groupsOf("recommended").contains("fares"), "fares cost players money: not recommended");
        assertEquals(Set.of("speed", "collisions"), gameplay.groupsOf("faster-tracks"));
        var on = gameplay.values(Set.of("collisions"), target -> target.path().equals("collisions.empty-carts-pick-up-mobs") ? Boolean.FALSE : Boolean.TRUE);
        assertEquals(false, on.get(t("collisions.empty-carts-pick-up-mobs")), "switched on: the jar default comes back");
        assertEquals(true, on.get(t("collisions.push-mobs")));
        assertEquals(false, on.get(t("trains.enabled")));
    }
}
