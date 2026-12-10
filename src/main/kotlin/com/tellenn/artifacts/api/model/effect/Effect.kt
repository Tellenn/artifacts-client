package com.tellenn.artifacts.api.model.effect

import com.tellenn.artifacts.api.model.shared.SimpleEffect
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** EffectType — the category of an effect. */
@Serializable
enum class EffectType {
	@SerialName("equipment") EQUIPMENT,
	@SerialName("consumable") CONSUMABLE,
	@SerialName("combat") COMBAT,
}

/** EffectSubtype — the behavior category of an effect. */
@Serializable
enum class EffectSubtype {
	@SerialName("stat") STAT,
	@SerialName("other") OTHER,
	@SerialName("heal") HEAL,
	@SerialName("buff") BUFF,
	@SerialName("debuff") DEBUFF,
	@SerialName("special") SPECIAL,
	@SerialName("gathering") GATHERING,
	@SerialName("teleport") TELEPORT,
	@SerialName("gold") GOLD,
}

/**
 * EffectSchema — a catalog effect from `/effects`, with its full typing
 * (name, type and subtype are always present there).
 *
 * Embedded effects (a monster's or an item's) use the lighter
 * [SimpleEffect] shape instead; [fromSimpleEffect] lifts one into this
 * richer shape when logic needs a uniform type.
 */
@Serializable
data class Effect(
	val name: String,
	val code: String,
	val description: String,
	val type: EffectType,
	val subtype: EffectSubtype,
) {
	companion object {
		/**
		 * Builds a catalog-shaped [Effect] from an embedded [SimpleEffect]
		 * (e.g. a monster's effect), supplying the typing the embedded shape
		 * does not carry. The name defaults to the effect code.
		 */
		fun fromSimpleEffect(
			source: SimpleEffect,
			type: EffectType,
			subtype: EffectSubtype,
			name: String = source.code,
		): Effect = Effect(
			name = name,
			code = source.code,
			description = source.description,
			type = type,
			subtype = subtype,
		)
	}
}
