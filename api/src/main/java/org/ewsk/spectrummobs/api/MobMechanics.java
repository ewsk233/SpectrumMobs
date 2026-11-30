package org.ewsk.spectrummobs.api;

import java.util.Map;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/** Main-thread Bukkit service. Register during onLoad, before the initial skill compilation. */
public interface MobMechanics {
    /** DURATION supplies a Long in ticks. STRING_LIST supplies a List of Strings. */
    enum Type { PLAYER, ENTITY, STRING, BOOLEAN, NUMBER, DURATION, STRING_LIST, POSITION }

    @FunctionalInterface
    interface Handler {
        /** Arguments use the registered names. A stale entity argument rejects the call before invocation. */
        boolean execute(LivingEntity caster, Map<String, Object> arguments);
    }

    /** Parameters iterate in positional order. Use mechanic.* for actions or condition.* for
     * read-only predicates. Conditions may be evaluated in cast requirements and rules. */
    void register(Plugin owner, String name, Map<String, Type> parameters, Handler handler);
    void unregister(Plugin owner);
}
