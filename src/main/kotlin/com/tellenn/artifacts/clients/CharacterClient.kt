package com.tellenn.artifacts.clients

import com.fasterxml.jackson.module.kotlin.readValue
import com.tellenn.artifacts.models.SimpleItem
import com.tellenn.artifacts.clients.requests.EquipRequest
import com.tellenn.artifacts.clients.requests.UnequipRequest
import com.tellenn.artifacts.clients.responses.ArtifactsResponseBody
import com.tellenn.artifacts.clients.responses.ClaimPendingItemResponseBody
import com.tellenn.artifacts.clients.responses.DeleteItemResponseBody
import com.tellenn.artifacts.clients.responses.EquipmentResponseBody
import com.tellenn.artifacts.clients.responses.RestResponseBody
import com.tellenn.artifacts.clients.responses.UseItemResponseBody
import org.springframework.stereotype.Component

@Component
class CharacterClient(deps: BaseClientDependencies) : BaseArtifactsClient(deps) {

    fun rest(characterName: String): ArtifactsResponseBody<RestResponseBody> {
        waitForCooldown(characterName)
        return sendPostRequest("/my/$characterName/action/rest", "").use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<RestResponseBody>>(responseBody)
        }
    }

    fun equipItem(characterName: String, itemCode: String, slot: String, quantity: Int): ArtifactsResponseBody<EquipmentResponseBody> {
        waitForCooldown(characterName)
        val request = EquipRequest(itemCode, slot, quantity)
        val requestBody = objectMapper.writeValueAsString(listOf(request))
        return sendPostRequest("/my/$characterName/action/equip", requestBody).use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<EquipmentResponseBody>>(responseBody)
        }
    }

    fun unequipItem(characterName: String, slot: String, quantity: Int): ArtifactsResponseBody<EquipmentResponseBody> {
        waitForCooldown(characterName)
        val request = UnequipRequest(slot, quantity)
        val requestBody = objectMapper.writeValueAsString(listOf(request))
        return sendPostRequest("/my/$characterName/action/unequip", requestBody).use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<EquipmentResponseBody>>(responseBody)
        }
    }

    fun useItem(characterName: String, itemCode: String, quantity: Int = 1): ArtifactsResponseBody<UseItemResponseBody> {
        waitForCooldown(characterName)
        val request = SimpleItem(itemCode, quantity)
        val requestBody = objectMapper.writeValueAsString(request)
        return sendPostRequest("/my/$characterName/action/use", requestBody).use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<UseItemResponseBody>>(responseBody)
        }
    }

    fun destroy(characterName: String, code: String, quantity: Int) : ArtifactsResponseBody<DeleteItemResponseBody> {
        waitForCooldown(characterName)
        // `/action/delete` attend un objet SimpleItemSchema, pas un tableau (422 sinon).
        val request = SimpleItem(code, quantity)
        val requestBody = objectMapper.writeValueAsString(request)
        return sendPostRequest("/my/$characterName/action/delete", requestBody).use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<DeleteItemResponseBody>>(responseBody)
        }
    }

    fun claimPendingItem(characterName: String, id: String) : ArtifactsResponseBody<ClaimPendingItemResponseBody>{
        waitForCooldown(characterName)
        return sendPostRequest("/my/$characterName/action/claim_item/$id", "{}").use { response ->
            val responseBody = response.body!!.string()
            objectMapper.readValue<ArtifactsResponseBody<ClaimPendingItemResponseBody>>(responseBody)
        }
    }

}
