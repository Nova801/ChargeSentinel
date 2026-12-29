package com.chargesentinel.data.remote

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import okio.buffer
import okio.source

private const val MAX_CONFIG_BYTES = 256L * 1024

internal fun readChargingRequest(resolver: ContentResolver, uri: Uri): ChargingRequest {
    val stream = resolver.openInputStream(uri) ?: throw IOException()
    return stream.source().buffer().use { source ->
        if (source.request(MAX_CONFIG_BYTES + 1)) throw IOException()
        ChargingRequest.fromCurl(source.readUtf8())
    }
}
