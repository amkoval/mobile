package ai.hub.phone.sessions

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Holds Kotlin types against [definitions] of a written schema, and collects the [differences]. */
@OptIn(ExperimentalSerializationApi::class)
class SchemaComparison(private val definitions: Map<String, JsonElement>) {
    /** The definitions that were compared. */
    val seen = HashSet<String>()
    val differences = ArrayList<String>()

    fun compare(given: JsonObject, type: SerialDescriptor, at: String) {
        val name = given["\$ref"]?.jsonPrimitive?.content?.substringAfterLast('/')
        if (name != null && !seen.add(name)) return
        val schema = if (name != null) definitions.getValue(name).jsonObject else given
        if (type.serialName.removeSuffix("?") in OPAQUE) return
        val real = choices(schema)?.filter { types(it) != setOf("null") }
        if (real?.size == 1) return compare(real.single(), type, at)
        when (type.kind) {
            PolymorphicKind.SEALED -> {
                val tag = TAGS.first { name -> (real.orEmpty().first().properties()[name] as? JsonObject)?.containsKey("const") == true }
                val kinds = real.orEmpty().groupBy { it.properties().getValue(tag).jsonObject.getValue("const").jsonPrimitive.content }
                val cases = type.getElementDescriptor(1).let { it.elementNames.zip(it.elementDescriptors) }.toMap().filterKeys { "Unknown" !in it }
                same(kinds.keys, cases.keys, at)
                for ((kind, case) in cases) fields(kinds[kind] ?: continue, case, "$at $kind", tag)
            }
            StructureKind.CLASS -> fields(real ?: listOf(schema), type, at, null)
            StructureKind.LIST -> compare(schema.getValue("items").jsonObject, type.getElementDescriptor(0), "$at[]")
            StructureKind.MAP -> compare(schema.getValue("additionalProperties").jsonObject, type.getElementDescriptor(1), "$at{}")
            SerialKind.ENUM -> same(schema.getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet(), type.elementNames.toSet(), at)
            else -> same(types(schema) - "null", setOf(NAMES[type.kind]), at)
        }
    }

    /** One Kotlin class can stand for several objects with the same tag, as for the two kinds of result. */
    private fun fields(objects: List<JsonObject>, type: SerialDescriptor, at: String, tag: String?) {
        val properties = objects.flatMap { it.properties().entries }.filter { it.key != tag }.groupBy({ it.key }, { it.value.jsonObject })
        same(properties.keys, type.elementNames.toSet(), at)
        for ((name, schemas) in properties) {
            val index = type.getElementIndex(name)
            if (index < 0) continue
            val certain = objects.all { o -> (o["required"] as? JsonArray)?.any { it.jsonPrimitive.content == name } == true } && schemas.none(::nullable)
            val field = type.getElementDescriptor(index)
            same(certain, !field.isNullable, "$at.$name always there")
            compare(schemas.first(), field, "$at.$name")
        }
    }

    /** The choices of a union, also of a union within it. */
    private fun choices(schema: JsonObject): List<JsonObject>? =
        (schema["oneOf"] ?: schema["anyOf"])?.jsonArray?.flatMap { choices(it.jsonObject) ?: listOf(it.jsonObject) }

    private fun types(schema: JsonObject): Set<String> = when (val type = schema["type"]) {
        null -> emptySet()
        is JsonArray -> type.map { it.jsonPrimitive.content }.toSet()
        else -> setOf(type.jsonPrimitive.content)
    }

    private fun nullable(schema: JsonObject) = "null" in types(schema) || choices(schema).orEmpty().any { "null" in types(it) }
    private fun JsonObject.properties() = getValue("properties").jsonObject

    private fun same(schema: Any?, kotlin: Any?, at: String) {
        if (schema != kotlin) differences += "$at: the schema has $schema, Kotlin has $kotlin"
    }

    private companion object {
        val TAGS = listOf("do", "type", "service", "where")

        /** Passed on without a type. */
        val OPAQUE = setOf("kotlinx.serialization.json.JsonElement", "kotlinx.serialization.json.JsonObject")
        val NAMES = mapOf(PrimitiveKind.STRING to "string", PrimitiveKind.INT to "integer", PrimitiveKind.BOOLEAN to "boolean")
    }
}
