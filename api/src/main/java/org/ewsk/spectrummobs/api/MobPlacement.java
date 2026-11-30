package org.ewsk.spectrummobs.api;

import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** Main-thread service for movement mechanics. Available during plugin load. */
public interface MobPlacement {
    /** Try safe ground around the target at the given radius (1..32 blocks).
     * The read-only filter receives candidate feet locations after terrain and occupancy checks.
     * Returns false if no destination qualifies or the teleport is cancelled. */
    boolean blink(Entity caster, Entity target, double distance, Predicate<Location> accepts);

    /** Search neighboring block centers within 1..3 horizontal blocks (square radius), trying
     * the target's floor first. Providers without this search can decline the request. */
    default boolean blinkNearby(Entity caster, Entity target, int radius, Predicate<Location> accepts) {
        return false;
    }
}
