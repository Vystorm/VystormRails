package at.esoren.vystormrails.compat;

import org.bukkit.entity.Player;

/**
 * Rider input through {@code Player.getCurrentInput()}; loaded by {@link CartCompat} only where that API exists.
 * Server thread only.
 */
public final class ModernControls implements CartCompat.Controls {
    @Override
    public CartCompat.Input read(Player player) {
        var input = player.getCurrentInput();
        return new CartCompat.Input(input.isLeft(), input.isRight(), input.isBackward(), input.isForward());
    }
}
