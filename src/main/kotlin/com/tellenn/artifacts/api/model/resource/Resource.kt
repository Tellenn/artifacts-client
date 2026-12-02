package com.tellenn.artifacts.api.model.resource

import com.tellenn.artifacts.api.model.shared.DropRate
import com.tellenn.artifacts.api.model.shared.GatheringSkill
import kotlinx.serialization.Serializable

/** ResourceSchema — a gatherable resource catalog entry. */
@Serializable
data class Resource(
	val name: String,
	val code: String,
	val skill: GatheringSkill,
	val level: Int,
	val drops: List<DropRate>,
)
