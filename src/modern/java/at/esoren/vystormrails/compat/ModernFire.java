package at.esoren.vystormrails.compat;

import net.kyori.adventure.util.TriState;
import org.bukkit.entity.Entity;

/**
 * Tri-state visual fire for floating carts; loaded by {@link CartCompat} only where that API exists. Server thread
 * only.
 */
public final class ModernFire implements CartCompat.Fire {
    @Override
    public void suppress(Entity entity, boolean suppress) {
        entity.setVisualFire(suppress ? TriState.FALSE : TriState.NOT_SET);
    }
}
