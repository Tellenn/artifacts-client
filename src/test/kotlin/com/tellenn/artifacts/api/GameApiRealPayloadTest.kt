package com.tellenn.artifacts.api

import com.tellenn.artifacts.api.model.combat.FightActionData
import com.tellenn.artifacts.api.model.action.ItemActionRequest
import com.tellenn.artifacts.api.model.shared.DataPage
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.effect.Effect
import com.tellenn.artifacts.api.model.effect.EffectSubtype
import com.tellenn.artifacts.api.model.effect.EffectType
import com.tellenn.artifacts.api.model.item.Item
import com.tellenn.artifacts.api.model.map.GameMap
import com.tellenn.artifacts.api.model.shared.MapLayer
import com.tellenn.artifacts.api.model.map.MapAccessType
import com.tellenn.artifacts.api.model.monster.Monster
import com.tellenn.artifacts.api.model.monster.MonsterType
import com.tellenn.artifacts.api.model.shared.SimpleEffect
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Decode tests pinned against REAL payloads captured from
 * https://api.artifactsmmo.com (reference endpoints, 2026-12). They guard the
 * serialization stack against upstream shape changes — if one fails, the spec
 * and the affected models need a review.
 */
class GameApiRealPayloadTest {

	private val json: Json = GameApiHttp.DEFAULT_JSON

	@Test
	fun `item payload decodes`() {
		val payload = """
			{"data":{"name":"Copper Ore","code":"copper_ore","level":1,"type":"resource",
			"subtype":"mining","description":"A chunk of raw copper ore waiting to be smelted into something useful.",
			"conditions":[],"effects":[],"craft":null,"tradeable":true,"recyclable":false}}
		""".trimIndent()

		val envelope = json.decodeFromString(
			GameEnvelope.serializer(Item.serializer()),
			payload,
		)

		val item = requireNotNull(envelope.data)
		assertEquals("copper_ore", item.code)
		assertEquals("resource", item.type)
		assertEquals(true, item.tradeable)
		assertEquals(null, item.craft)
	}

	@Test
	fun `the delete action request encodes the upstream SimpleItemSchema`() {
		val encoded = json.encodeToString(
			ItemActionRequest.serializer(),
			ItemActionRequest(code = "copper_ore", quantity = 2),
		)

		assertEquals("""{"code":"copper_ore","quantity":2}""", encoded)
	}

	@Test
	fun `monster payload decodes with enum type and drops`() {
		val payload = """
			{"data":{"name":"Chicken","code":"chicken","level":1,"type":"normal","hp":60,
			"attack_fire":0,"attack_earth":0,"attack_water":4,"attack_air":0,
			"res_fire":0,"res_earth":0,"res_water":0,"res_air":0,
			"critical_strike":0,"initiative":50,"effects":[],"min_gold":0,"max_gold":3,
			"drops":[{"code":"raw_chicken","rate":2,"min_quantity":1,"max_quantity":1},
			{"code":"golden_egg","rate":1000,"min_quantity":1,"max_quantity":1}]}}
		""".trimIndent()

		val monster = requireNotNull(
			json.decodeFromString(GameEnvelope.serializer(Monster.serializer()), payload).data,
		)

		assertEquals(MonsterType.NORMAL, monster.type)
		assertEquals(2, monster.drops.size)
		assertEquals("golden_egg", monster.drops[1].code)
	}

	@Test
	fun `spider's embedded effects carry no type or subtype and decode as SimpleEffect`() {
		val payload = """
			{"data":{"name":"Spider","code":"spider","level":2,"type":"normal","hp":30,
			"attack_fire":0,"attack_earth":2,"attack_water":0,"attack_air":0,
			"res_fire":2,"res_earth":0,"res_water":0,"res_air":0,
			"critical_strike":1,"initiative":3,
			"effects":[{"code":"poison","value":20,"description":"At the start of its first turn, applies a 20 poison to its opponent. Loses 20 HP per turn."}],
			"min_gold":0,"max_gold":1,
			"drops":[{"code":"spider_web","rate":30,"min_quantity":1,"max_quantity":1}]}}
		""".trimIndent()

		val monster = requireNotNull(
			json.decodeFromString(GameEnvelope.serializer(Monster.serializer()), payload).data,
		)

		assertEquals(1, monster.effects.size)
		assertEquals("poison", monster.effects[0].code)
	}

	@Test
	fun `catalog effect decodes with its full typing and lifts a SimpleEffect`() {
		val haste = """
			{"data":{"name":"Haste","code":"haste","description":"Adds {value} Haste to its stats when equipped.",
			"type":"equipment","subtype":"stat"}}
		""".trimIndent()
		val hasteEffect = requireNotNull(
			json.decodeFromString(GameEnvelope.serializer(Effect.serializer()), haste).data,
		)
		assertEquals(EffectType.EQUIPMENT, hasteEffect.type)
		assertEquals(EffectSubtype.STAT, hasteEffect.subtype)

		// The embedded effect lifted into the catalog shape via the builder.
		val poison = SimpleEffect(
			code = "poison",
			value = 20,
			description = "At the start of its first turn, applies a 20 poison to its opponent.",
		)
		val lifted = Effect.fromSimpleEffect(poison, EffectType.COMBAT, EffectSubtype.DEBUFF)
		assertEquals("poison", lifted.code)
		assertEquals("poison", lifted.name)
		assertEquals(EffectType.COMBAT, lifted.type)
		assertEquals(EffectSubtype.DEBUFF, lifted.subtype)
	}

	@Test
	fun `map payload decodes with layer and access enums`() {
		val payload = """
			{"data":{"map_id":271,"name":"Spawn","skin":"spawn","x":0,"y":0,"layer":"overworld",
			"access":{"type":"standard","conditions":[]},
			"interactions":{"content":null,"transition":null}}}
		""".trimIndent()

		val map = requireNotNull(
			json.decodeFromString(GameEnvelope.serializer(GameMap.serializer()), payload).data,
		)

		assertEquals(MapLayer.OVERWORLD, map.layer)
		assertEquals(MapAccessType.STANDARD, map.access.type)
		assertEquals(271, map.mapId)
		assertEquals(null, map.interactions.content)
	}

	@Test
	fun `paged payload decodes via the direct path`() {
		val payload = """
			{"data":[{"name":"Copper Ore","code":"copper_ore","level":1,"type":"resource",
			"subtype":"mining","description":"d","tradeable":true}],
			"total":1,"page":1,"size":10,"pages":1}
		""".trimIndent()

		val page = json.decodeFromString(
			DataPage.serializer(Item.serializer()),
			payload,
		)

		assertEquals(1, page.total)
		assertEquals("copper_ore", page.data.single().code)
	}

	@Test
	fun `envelope array payload decodes through the list serializer`() {
		val payload = """{"data":[{"code":"a","quantity":1},{"code":"b","quantity":2}]}"""

		val data = requireNotNull(
			json.decodeFromString(
				GameEnvelope.serializer(ListSerializer(SimpleItem.serializer())),
				payload,
			).data,
		)

		assertEquals(2, data.size)
		assertEquals("b", data[1].code)
	}

	@Test
	fun `fight action payload decodes character_name`() {
		// Shape pinned from the live failure (sandbox, 2026-12): the per-character
		// results carry `character_name` (CharacterMultiFightResultSchema), not
		// `characterName`.
		val payload = """
			{"data":{"cooldown":{"total_seconds":1,"remaining_seconds":0,
			"started_at":"2026-12-10T10:16:00Z","expiration":"2026-12-10T10:16:01Z"},
			"fight":{"result":"win","turns":2,"opponent":"chicken","logs":["Cloud wins the fight"],
			"characters":[{"character_name":"Cloud","xp":10,"gold":5,"drops":[],"final_hp":80}]},
			"characters":[]}}
		""".trimIndent()

		val fight = requireNotNull(
			json.decodeFromString(GameEnvelope.serializer(FightActionData.serializer()), payload).data,
		)

		val cloud = fight.fight.characters.single()
		assertEquals("Cloud", cloud.characterName)
		assertEquals(80, cloud.finalHp)
	}
}
