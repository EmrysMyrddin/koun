package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.models.Actor
import com.pixelbrew.koun.api.models.CaptureDetail
import com.pixelbrew.koun.api.models.CaptureStatus
import com.pixelbrew.koun.api.models.ChangeAction
import com.pixelbrew.koun.api.models.EventKind
import com.pixelbrew.koun.api.models.ItemKind
import com.pixelbrew.koun.api.models.ItemRecord
import com.pixelbrew.koun.api.models.ItemState
import com.pixelbrew.koun.api.models.ReviewBatch
import com.pixelbrew.koun.api.models.ReviewStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// What the app says about the API's values. A value newer than the app (`unknown_default_open_api`)
// gets a neutral label instead of failing.

/** The first pass is still running: the detail is worth polling. */
val CaptureStatus.isProcessing: Boolean
    get() = this == CaptureStatus.received || this == CaptureStatus.transcribing || this == CaptureStatus.classifying

val CaptureStatus.label: String
    get() = when (this) {
        CaptureStatus.received -> "Reçu"
        CaptureStatus.transcribing -> "Transcription…"
        CaptureStatus.classifying -> "Analyse…"
        CaptureStatus.done -> "✅ Traité"
        CaptureStatus.needs_review -> "⚠️ À vérifier"
        CaptureStatus.failed -> "❌ Échec"
        CaptureStatus.unknown_default_open_api -> "En cours"
    }

val ItemState.label: String
    get() = when (this) {
        ItemState.active -> "En cours"
        ItemState.done -> "Fait"
        ItemState.cancelled -> "Annulé"
        ItemState.unknown_default_open_api -> "?"
    }

val ItemRecord.title: String get() = item.title ?: "Sans titre"
val ItemRecord.isActive: Boolean get() = state == ItemState.active

/** "À faire", "Rappel"…, or the type as the server sent it. */
val ItemRecord.kindLabel: String
    get() = when (kind) {
        ItemKind.todo -> "À faire"
        ItemKind.reminder -> "Rappel"
        ItemKind.event -> "Événement"
        ItemKind.note -> "Mémoire"
        ItemKind.complex -> "Agent"
        ItemKind.unknown_default_open_api -> item.type
    }

val Actor.label: String
    get() = when (this) {
        Actor.classifier -> "Tri rapide"
        Actor.reviewer -> "Relecteur"
        Actor.agent -> "Agent"
        Actor.user -> "Vous"
        Actor.unknown_default_open_api -> "Koun"
    }

val ChangeAction.label: String
    get() = when (this) {
        ChangeAction.created -> "a créé"
        ChangeAction.updated -> "a modifié"
        ChangeAction.completed -> "a marqué fait"
        ChangeAction.cancelled -> "a annulé"
        ChangeAction.reopened -> "a rouvert"
        ChangeAction.unknown_default_open_api -> "a changé"
    }

val EventKind.isError: Boolean get() = this == EventKind.error

/** The user's last message, not answered yet: waiting for the review, or being read by [review]. */
fun CaptureDetail.isWaitingForReply(review: ReviewBatch?): Boolean {
    val last = messages.lastOrNull() ?: return false
    if (last.author != Actor.user) return false
    val reviewId = last.reviewId ?: return true
    return review?.id == reviewId && review.status == ReviewStatus.submitted
}

private val prettyJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

/** Indented JSON; a string that holds a JSON object is shown as that object. */
fun JsonElement.pretty(): String {
    if (this is JsonPrimitive && isString) {
        val parsed = runCatching { Json.parseToJsonElement(content) }.getOrNull()
        return if (parsed is JsonObject) parsed.pretty() else content
    }
    return prettyJson.encodeToString(JsonElement.serializer(), this)
}

/** A string value, or null. */
val JsonElement.string: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

val JsonElement.strings: List<String> get() = (this as? JsonArray)?.mapNotNull { it.string } ?: emptyList()
