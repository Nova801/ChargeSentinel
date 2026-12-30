package com.chargesentinel.data.remote

class ChargingException internal constructor(
    val kind: Kind,
    message: String,
    val httpStatus: Int? = null,
    internal val retryAfter: String? = null,
) : Exception(message) {
    enum class Kind(val retryable: Boolean) {
        INVALID_REQUEST(false),
        AUTHORIZATION(false),
        RATE_LIMITED(false),
        REQUEST_REJECTED(false),
        TIMEOUT(true),
        NETWORK(true),
        SERVICE_UNAVAILABLE(true),
        INVALID_RESPONSE(true),
    }
}
