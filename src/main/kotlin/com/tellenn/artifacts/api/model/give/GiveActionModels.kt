package com.tellenn.artifacts.api.model.give

import com.tellenn.artifacts.api.model.account.PendingItem
import com.tellenn.artifacts.api.model.character.Character
import com.tellenn.artifacts.api.model.shared.Cooldown
import com.tellenn.artifacts.api.model.shared.CooledAction
import com.tellenn.artifacts.api.model.shared.SimpleItem
import com.tellenn.artifacts.api.model.offering.OfferingReward
import com.tellenn.artifacts.api.model.offering.SeasonalOffering
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GiveGoldSchema — gold transfer to another character. */
@Serializable
data class GiveGoldRequest(
	/** "Gold quantity." */
	val quantity: Int,
	/** "Character name. The name of the character who will receive the gold." */
	val character: String,
)

/** GiveItemsSchema — item transfer to another character. */
@Serializable
data class GiveItemsRequest(
	/** "List of items to give" */
	val items: List<SimpleItem>,
	/** "Character name. The name of the character who will receive the items." */
	val character: String,
)

/** SimpleItemSchema request shape for deleting an item. */
@Serializable
data class DeleteItemRequest(
	/** "Item code." */
	val code: String,
	/** "Item quantity." */
	val quantity: Int,
)

/** ChangeSkinCharacterSchema — desired character skin. */
@Serializable
data class ChangeSkinRequest(
	/** "Your desired skin." */
	val skin: String,
)

/** RenameCharacterSchema — desired unique character name. */
@Serializable
data class RenameCharacterRequest(
	/** "Your desired character name. It's unique and all players can see it." */
	val name: String,
)

/** AcceptOfferingRequestSchema — offering to accept. */
@Serializable
data class AcceptOfferingRequest(
	/** "Offering identifier to complete." */
	@SerialName("offering_id") val offeringId: String,
)

/** CompleteOfferingRequestSchema — accepted offering to complete. */
@Serializable
data class CompleteOfferingRequest(
	/** "Offering identifier to complete." */
	@SerialName("offering_id") val offeringId: String,
)

/** GiveGoldDataSchema — result of giving gold to another character. */
@Serializable
data class GiveGoldActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Quantity of gold given." */
	val quantity: Int,
	/** "Character details of the receiving character." */
	@SerialName("receiver_character") val receiverCharacter: Character,
	/** "Character details." */
	val character: Character,
) : CooledAction

/** GiveItemDataSchema — result of giving items to another character. */
@Serializable
data class GiveItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Items given." */
	val items: List<SimpleItem>,
	/** "Character details of the receiving character." */
	@SerialName("receiver_character") val receiverCharacter: Character,
	/** "Character details of the sending character." */
	val character: Character,
) : CooledAction

/** ClaimPendingItemDataSchema — result of claiming a pending item. */
@Serializable
data class ClaimItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "The claimed pending item." */
	val item: PendingItem,
	/** "Character details." */
	val character: Character,
) : CooledAction

/** DeleteItemSchema — result of deleting an inventory item. */
@Serializable
data class DeleteItemActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Item details." */
	val item: SimpleItem,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** RenameCharacterDataSchema — result of renaming a character. */
@Serializable
data class RenameActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Previous character name." */
	@SerialName("old_name") val oldName: String,
	/** "New character name." */
	@SerialName("new_name") val newName: String,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** ChangeSkinCharacterDataSchema — result of changing a character skin. */
@Serializable
data class ChangeSkinActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	/** "Craft details." */
	val skin: String,
	/** "Player details." */
	val character: Character,
) : CooledAction

/** AcceptOfferingDataSchema — result of accepting a seasonal offering. */
@Serializable
data class AcceptOfferingActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	val offering: SeasonalOffering,
	@SerialName("favor_expires_at") val favorExpiresAt: String,
	val character: Character,
) : CooledAction

/** CompleteOfferingDataSchema — result of completing a seasonal offering. */
@Serializable
data class CompleteOfferingActionData(
	/** "Cooldown details." */
	override val cooldown: Cooldown,
	val offering: SeasonalOffering,
	val reward: OfferingReward,
	@SerialName("favor_expires_at") val favorExpiresAt: String,
	val character: Character,
) : CooledAction
