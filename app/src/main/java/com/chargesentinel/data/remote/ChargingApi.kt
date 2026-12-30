package com.chargesentinel.data.remote

import com.chargesentinel.data.remote.ChargingException.Kind
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import okio.GzipSource
import okio.buffer
import kotlin.coroutines.resumeWithException

internal class ChargingApi(private val client: OkHttpClient = HttpClient.instance) {
    suspend fun fetchDevices(config: ChargingRequest): List<ChargingDto> =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder()
                .url(config.url)
                .headers(config.headers)
                .header("Accept-Encoding", "gzip")
                .get()
                .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(networkFailure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        try {
                            response.use { parseDevices(readResponse(it)) }
                        } catch (e: IOException) {
                            throw networkFailure(e)
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    private fun readResponse(response: Response): String {
        val status = response.code
        when (status) {
            401, 403, in 300..399 -> throw ChargingException(
                Kind.AUTHORIZATION, "HTTP $status，服务未接受当前会话，请通过正常方式重新授权", status,
            )
            429 -> throw ChargingException(
                Kind.RATE_LIMITED, "HTTP 429，触发频率限制，请遵循平台要求", status,
                retryAfter = response.header("Retry-After"),
            )
            in 400..499 -> throw ChargingException(
                Kind.REQUEST_REJECTED, "HTTP $status，请求未被接受", status,
            )
            !in 200..299 -> throw ChargingException(
                Kind.SERVICE_UNAVAILABLE, "服务暂时不可用（HTTP $status）", status,
            )
        }

        val raw = response.body?.source()?.readLimited() ?: byteArrayOf()
        val bytes = if (response.header("Content-Encoding").equals("gzip", ignoreCase = true)) {
            try {
                GzipSource(Buffer().write(raw)).buffer().use { it.readLimited() }
            } catch (_: IOException) {
                throw ChargingException(Kind.INVALID_RESPONSE, "gzip 响应解压失败")
            }
        } else {
            raw
        }
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            throw ChargingException(Kind.AUTHORIZATION, "服务未返回有效 JSON，请检查授权状态")
        }
        if (text.isBlank()) {
            throw ChargingException(Kind.AUTHORIZATION, "服务返回空正文，请检查授权状态")
        }
        return text
    }

    private fun BufferedSource.readLimited(): ByteArray {
        if (request(MAX_BODY_BYTES + 1)) {
            throw ChargingException(Kind.INVALID_RESPONSE, "响应超过 2 MiB，已停止解析")
        }
        return readByteArray()
    }

    private fun networkFailure(error: IOException): ChargingException = when (error) {
        is InterruptedIOException -> ChargingException(Kind.TIMEOUT, "查询超时，请检查网络连接")
        is UnknownHostException -> ChargingException(Kind.NETWORK, "无法解析充电服务地址，请检查网络连接")
        is SSLPeerUnverifiedException -> ChargingException(Kind.NETWORK, "HTTPS 对端身份验证失败")
        is SSLException -> ChargingException(Kind.NETWORK, "HTTPS 安全连接失败")
        is ConnectException, is NoRouteToHostException -> ChargingException(Kind.NETWORK, "暂时无法连接充电服务")
        else -> ChargingException(Kind.NETWORK, "查询连接中断，请稍后重试")
    }

    private companion object {
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
    }
}
