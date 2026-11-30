package org.ewsk.spectrummobs.mob

import org.bukkit.entity.Entity
import org.ewsk.spectrummobs.core.MobModel
import java.util.Base64
import java.util.UUID

/** This adapter is resolved only for player-skin mobs on Paper versions with native mannequins. */
internal object MannequinSkin {
    private val mannequin = Class.forName("org.bukkit.entity.Mannequin")
    private val profile = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile")
    private val builder = Class.forName("${profile.name}\$Builder")
    private val property = Class.forName("com.destroystokyo.paper.profile.ProfileProperty")
    private val create = profile.getMethod("resolvableProfile")
    private val add = builder.getMethod("addProperty", property)
    private val uuid = builder.getMethod("uuid", UUID::class.java)
    private val build = builder.getMethod("build")
    private val set = mannequin.getMethod("setProfile", profile)
    private val description = mannequin.methods.single { it.name == "setDescription" }

    fun apply(entity: Entity, model: MobModel) {
        val metadata = if (model.options["variant"] == "slim") ""","metadata":{"model":"slim"}""" else ""
        val json = """{"textures":{"SKIN":{"url":"https://textures.minecraft.net/texture/${model.id}"$metadata}}}"""
        val value = model.options["value"] ?: Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        val texture = property.getConstructor(String::class.java, String::class.java, String::class.java)
            .newInstance("textures", value, model.options["signature"])
        val payload = create.invoke(null)
        val decoded = String(Base64.getDecoder().decode(value), Charsets.UTF_8)
        val profileId = Regex(""""profileId"\s*:\s*"([a-fA-F0-9]{32})"""").find(decoded)?.groupValues?.get(1)
        val id = profileId?.replace(Regex("(.{8})(.{4})(.{4})(.{4})(.{12})"), "$1-$2-$3-$4-$5")?.let(UUID::fromString)
            ?: UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8))
        uuid.invoke(payload, id)
        add.invoke(payload, texture)
        set.invoke(entity, build.invoke(payload))
        description.invoke(entity, null as Any?)
    }
}
