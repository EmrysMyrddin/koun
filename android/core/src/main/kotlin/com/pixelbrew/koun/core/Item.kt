package com.pixelbrew.koun.core

import com.pixelbrew.koun.api.models.ComplexItem
import com.pixelbrew.koun.api.models.EventItem
import com.pixelbrew.koun.api.models.Insistence
import com.pixelbrew.koun.api.models.NoteItem
import com.pixelbrew.koun.api.models.ReminderItem
import com.pixelbrew.koun.api.models.TodoItem
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What koun understood: one of the schema's `Item` variants, told apart by `type`.
 *
 * Written by hand, in place of the generated `Item` (see `schemaMappings` in build.gradle.kts): the generator
 * makes it a sealed class that none of the generated variants extend, so nothing can be decoded into it. An
 * item of a type the app does not know, or that it cannot read, becomes [Unknown] instead of failing the whole
 * response.
 */
@Serializable(with = ItemSerializer::class)
sealed interface Item {
    data class Todo(val value: TodoItem) : Item
    data class Reminder(val value: ReminderItem) : Item
    data class Event(val value: EventItem) : Item
    data class Note(val value: NoteItem) : Item
    data class Complex(val value: ComplexItem) : Item
    data class Unknown(val json: JsonObject) : Item

    /** `todo`, `reminder`…, as sent. */
    val type: String
        get() = when (this) {
            is Todo -> "todo"
            is Reminder -> "reminder"
            is Event -> "event"
            is Note -> "note"
            is Complex -> "complex"
            is Unknown -> json.string("type") ?: ""
        }

    val title: String?
        get() = when (this) {
            is Todo -> value.title
            is Reminder -> value.title
            is Event -> value.title
            is Note -> value.title
            is Complex -> value.title
            is Unknown -> json.string("title")
        }

    val excerpt: String?
        get() = when (this) {
            is Todo -> value.excerpt
            is Reminder -> value.excerpt
            is Event -> value.excerpt
            is Note -> value.excerpt
            is Complex -> value.excerpt
            is Unknown -> json.string("excerpt")
        }

    val doubt: String?
        get() = when (this) {
            is Todo -> value.doubt
            is Reminder -> value.doubt
            is Event -> value.doubt
            is Note -> value.doubt
            is Complex -> value.doubt
            is Unknown -> json.string("doubt")
        }

    /** A reminder that must not be missed. */
    val isImportant: Boolean
        get() = this is Reminder && value.insistence == Insistence.important
}

private fun JsonObject.string(key: String): String? = runCatching { get(key)?.jsonPrimitive?.contentOrNull }.getOrNull()

object ItemSerializer : KSerializer<Item> {
    override val descriptor = JsonObject.serializer().descriptor

    override fun deserialize(decoder: Decoder): Item {
        val input = decoder as? JsonDecoder ?: throw SerializationException("Item is only read from JSON")
        val json = input.decodeJsonElement().jsonObject
        val format = input.json
        return try {
            when (json.string("type")) {
                "todo" -> Item.Todo(format.decodeFromJsonElement(TodoItem.serializer(), json))
                "reminder" -> Item.Reminder(format.decodeFromJsonElement(ReminderItem.serializer(), json))
                "event" -> Item.Event(format.decodeFromJsonElement(EventItem.serializer(), json))
                "note" -> Item.Note(format.decodeFromJsonElement(NoteItem.serializer(), json))
                "complex" -> Item.Complex(format.decodeFromJsonElement(ComplexItem.serializer(), json))
                else -> Item.Unknown(json)
            }
        } catch (_: SerializationException) {
            Item.Unknown(json)
        } catch (_: IllegalArgumentException) {
            Item.Unknown(json)
        }
    }

    // Each variant carries its own `type`, so it is written exactly once.
    override fun serialize(encoder: Encoder, value: Item) {
        val output = encoder as? JsonEncoder ?: throw SerializationException("Item is only written as JSON")
        val format = output.json
        val element = when (value) {
            is Item.Todo -> format.encodeToJsonElement(TodoItem.serializer(), value.value)
            is Item.Reminder -> format.encodeToJsonElement(ReminderItem.serializer(), value.value)
            is Item.Event -> format.encodeToJsonElement(EventItem.serializer(), value.value)
            is Item.Note -> format.encodeToJsonElement(NoteItem.serializer(), value.value)
            is Item.Complex -> format.encodeToJsonElement(ComplexItem.serializer(), value.value)
            is Item.Unknown -> value.json
        }
        output.encodeJsonElement(element)
    }
}
