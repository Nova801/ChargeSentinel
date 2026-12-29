package com.chargesentinel.data.remote

import com.chargesentinel.data.remote.ChargingException.Kind
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class ChargingDto(
    val qrNo: String,
    val stationName: String,
    val distanceMeters: Double,
    val total: Int,
    val used: Int,
    val disabled: Int,
    val isNormal: Boolean,
)

private val STATION_ID = Regex("\\p{Nd}{9}")
private const val DIGITS = "[0-9](?:_?[0-9])*+"
private val DECIMAL = Regex("[+-]?(?:$DIGITS(?:\\.(?:$DIGITS)?)?|\\.$DIGITS)(?:[eE][+-]?$DIGITS)?")
private val JSON_INTEGER = Regex("-?(?:0|[1-9][0-9]*+)")
private val JSON_NUMBER = Regex("-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?(?:[eE][+-]?[0-9]++)?")
private val JSON_LITERALS = setOf("true", "false", "null")

internal fun finiteDecimal(value: String): Double? {
    val text = value.trim()
    if (!DECIMAL.matches(text)) return null
    return text.replace("_", "").toDoubleOrNull()?.takeIf { it.isFinite() }
}

internal fun parseDevices(text: String): List<ChargingDto> {
    val payload = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        throw ChargingException(Kind.AUTHORIZATION, "服务未返回有效 JSON，请检查授权状态")
    }
    if (payload != null && !payload.hasValidLiterals()) {
        throw ChargingException(Kind.AUTHORIZATION, "服务未返回有效 JSON，请检查授权状态")
    }
    if (payload == null || payload["code"].numericValue() != 200.0) {
        throw ChargingException(Kind.AUTHORIZATION, "业务响应未成功，请检查授权状态")
    }
    val rows = payload["data"] as? JsonArray
    if (rows.isNullOrEmpty()) {
        throw ChargingException(Kind.INVALID_RESPONSE, "设备列表为空或结构异常")
    }

    val devices = linkedMapOf<String, ChargingDto>()
    for (row in rows) {
        val device = (row as? JsonObject)?.toDevice() ?: continue
        val previous = devices.put(device.qrNo, device)
        if (previous != null && previous != device) {
            throw ChargingException(Kind.INVALID_RESPONSE, "同一设备的数据出现矛盾，本次查询结果已丢弃")
        }
    }
    if (devices.isEmpty()) {
        throw ChargingException(Kind.INVALID_RESPONSE, "未发现有效设备记录")
    }
    return devices.values.toList()
}

private fun JsonElement.hasValidLiterals(): Boolean {
    // JsonElement can retain malformed unquoted literals without throwing during parsing.
    val pending = ArrayDeque<JsonElement>()
    pending.add(this)
    while (pending.isNotEmpty()) {
        when (val element = pending.removeLast()) {
            is JsonObject -> pending.addAll(element.values)
            is JsonArray -> pending.addAll(element)
            is JsonPrimitive -> if (!element.isString && element.content !in JSON_LITERALS &&
                !JSON_NUMBER.matches(element.content)
            ) return false
        }
    }
    return true
}

private fun JsonObject.toDevice(): ChargingDto? {
    val id = this["qrNo"].stringValue()?.takeIf(STATION_ID::matches) ?: return null
    val name = this["stationName"].stringValue()?.trim() ?: return null
    val counts = this["itemStatusNum"] as? JsonObject ?: return null
    val total = counts["totalNum"].nonnegativeInt() ?: return null
    val used = counts["useNum"].nonnegativeInt() ?: return null
    val disabled = counts["disableNum"].nonnegativeInt() ?: return null
    if (total == 0 || used > total - disabled) return null

    val distance = (this["distance"] as? JsonPrimitive)?.content?.let(::finiteDecimal) ?: return null
    if (distance < 0) return null
    return ChargingDto(
        qrNo = id,
        stationName = name,
        distanceMeters = if (distance == 0.0) 0.0 else distance,
        total = total,
        used = used,
        disabled = disabled,
        isNormal = this["onlineStatus"].numericValue() == 1.0 && this["deviceStatus"].numericValue() == 1.0,
    )
}

private fun JsonElement?.stringValue(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement?.numericValue(): Double? =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.content?.let(::finiteDecimal)

private fun JsonElement?.nonnegativeInt(): Int? =
    (this as? JsonPrimitive)?.takeUnless { it.isString }?.content
        ?.takeIf(JSON_INTEGER::matches)?.toIntOrNull()?.takeIf { it >= 0 }
