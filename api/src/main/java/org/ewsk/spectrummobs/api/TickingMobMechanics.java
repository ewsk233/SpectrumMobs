package org.ewsk.spectrummobs.api;

import java.util.Map;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/** An optional capability of the MobMechanics service for effects owned by a skill execution. */
public interface TickingMobMechanics extends MobMechanics {
    interface Effect {
        /** Called on subsequent server ticks. Return false to end the effect. */
        boolean tick();
        /** Called once on completion, cancellation, or provider shutdown. */
        void close();
    }
    @FunctionalInterface
    interface Start {
        /** Return null if the mechanic cannot start. */
        Effect start(LivingEntity caster, Map<String, Object> arguments);
    }
    void registerTicking(Plugin owner, String name, Map<String, Type> parameters, Start start);
}
