package at.esoren.vystormrails.signs;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * Moves items between a freight cart and a container, stack by stack, up to a limit; nothing is ever lost.
 * Server thread (Folia: the cart's region thread). Internal, not API.
 */
public final class Freight {
    private Freight() {}

    /**
     * Moves up to {@code limit} items from {@code from} to {@code to}. Only what fits is taken out; a partly fitting
     * stack leaves the rest in place. Returns the number of items moved.
     * Internal, not API.
     */
    public static int move(Inventory from, Inventory to, int limit) {
        return move(from, to, limit, null);
    }

    /** Internal, not API. */
    public static int exchange(Inventory cart, Inventory container, int limit) {
        ItemStack[] before = container.getStorageContents();
        int[] outgoing = new int[before.length];
        int available = 0;
        for (int i = 0; i < before.length; i++) if (before[i] != null && !before[i].getType().isAir()) {
            outgoing[i] = before[i].getAmount();
            available += outgoing[i];
        }
        int unloaded = move(cart, container, limit - Math.min(available, limit / 2));
        return unloaded + move(container, cart, limit - unloaded, outgoing);
    }

    private static int move(Inventory from, Inventory to, int limit, int[] eligible) {
        if (from == null || to == null || limit <= 0) return 0;
        int moved = 0;
        ItemStack[] contents = from.getStorageContents();
        for (int slot = 0; slot < contents.length && moved < limit; slot++) {
            ItemStack stack = contents[slot];
            if (stack == null || stack.getAmount() <= 0 || stack.getType().isAir()) continue;
            int take = Math.min(stack.getAmount(), limit - moved);
            if (eligible != null) take = Math.min(take, eligible[slot]);
            if (take == 0) continue;
            ItemStack offer = stack.clone();
            offer.setAmount(take);
            int left = 0;
            for (ItemStack rest : to.addItem(offer).values()) left += rest.getAmount();
            int done = take - left;
            if (done <= 0) continue;
            moved += done;
            int remaining = stack.getAmount() - done;
            if (remaining <= 0) from.setItem(slot, null);
            else { ItemStack keep = stack.clone(); keep.setAmount(remaining); from.setItem(slot, keep); }
        }
        return moved;
    }
}
