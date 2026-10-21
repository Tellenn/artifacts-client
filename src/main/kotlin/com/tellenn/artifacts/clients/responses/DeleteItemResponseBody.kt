package com.tellenn.artifacts.clients.responses

import com.fasterxml.jackson.annotation.JsonProperty
import com.tellenn.artifacts.models.ArtifactsCharacter
import com.tellenn.artifacts.models.Cooldown
import com.tellenn.artifacts.models.SimpleItem

/**
 * Réponse de `/my/{name}/action/delete` (`DeleteItemSchema`).
 *
 * Contrairement à [UseItemResponseBody], l'item renvoyé est un [SimpleItem]
 * (`code` + `quantity`) et non un `ItemDetails` : typer l'item en `ItemDetails` faisait
 * échouer la désérialisation faute de `name`, `description`, `type`, …
 */
class DeleteItemResponseBody(
    @param:JsonProperty("cooldown") val cooldown: Cooldown?,
    @param:JsonProperty("character") val character: ArtifactsCharacter,
    @param:JsonProperty("item") val item: SimpleItem?
)
