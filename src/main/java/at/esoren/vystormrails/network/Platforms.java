package at.esoren.vystormrails.network;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Free platforms (1.27.0): a cart whose station stop is over waits while another cart still stands at the platform it
 * is heading for, so two carts never meet at one station. Positions are packed rail positions ({@link Network#pack}).
 * Two carts that wait for each other's platform would wait forever: then the cart with the smaller id leaves first.
 * After {@code maxMillis} a cart leaves anyway (a cart parked at a station for good never blocks a line). Pure logic.
 * Any thread.
 * Internal, not API.
 */
public final class Platforms {
    private Platforms() {}

    /**
     * Internal, not API.
     * @param self      the cart that wants to leave
     * @param target    the platform it heads for, null when unknown (then it never waits)
     * @param standing  every held cart (stopped at a station) and the rail it stands on
     * @param heading   carts that already wait and the platform each one heads for
     * @param sameTrain the carts of the leaving cart's own train (they never block it)
     * @param waited    how long the cart has been waiting already
     */
    public static boolean mustWait(UUID self, Long target, Map<UUID, Long> standing, Map<UUID, Long> heading, Set<UUID> sameTrain,
                            long waited, long maxMillis) {
        if (target == null || waited >= maxMillis) return false;
        Long here = standing.get(self);
        if (target.equals(here)) return false;
        for (Map.Entry<UUID, Long> other : standing.entrySet()) {
            UUID id = other.getKey();
            if (id.equals(self) || sameTrain.contains(id) || !target.equals(other.getValue())) continue;
            if (here != null && here.equals(heading.get(id)) && self.compareTo(id) < 0) continue;
            return true;
        }
        return false;
    }
}
