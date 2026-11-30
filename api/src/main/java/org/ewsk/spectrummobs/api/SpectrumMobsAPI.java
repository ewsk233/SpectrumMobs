package org.ewsk.spectrummobs.api;

import java.util.Optional;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** Main-thread Bukkit service, available once SpectrumMobs has enabled. */
public interface SpectrumMobsAPI {
    /** A snapshot of the loaded namespaced definition IDs. */
    Set<String> definitionIds();

    /** The definition ID attached to this entity, or empty for an unmanaged entity. */
    Optional<String> definitionId(Entity entity);

    /** Spawns a managed entity and runs the definition's normal spawn hooks.
     * @throws IllegalArgumentException if the ID is unknown
     * @throws IllegalStateException if the world or entity could not be initialized
     */
    Entity spawn(String definitionId, Location location);

    /** Interrupt active casts and their effects, preserving caster variables and cooldowns. */
    default void interruptSkills(Entity entity) {}

    /** Let an owning plugin decide when this mob and its script summons may end after unloading or leaving a world.
     * Releasing management cancels remaining casts and applies the mob's summon cleanup policy.
     */
    default void setExternallyManaged(Entity entity, boolean managed) {}

    /** Dispatch the definition's signal_<name> handlers on the existing entity. */
    default void signal(Entity entity, String name) {}
}
