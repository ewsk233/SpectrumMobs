package org.ewsk.spectrummobs.api;

import java.util.Collection;
import java.util.function.Function;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/** Optional capability on the MobMechanics service. Selectors run synchronously and must be read-only. */
public interface MobSelectors {
    /** The element type is ENTITY or PLAYER. Only live entities in the caster's world are returned. */
    void registerSelector(Plugin owner, String name, MobMechanics.Type elementType,
                          Function<LivingEntity, Collection<? extends Entity>> select);
}
