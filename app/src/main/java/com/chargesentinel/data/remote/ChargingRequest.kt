package com.chargesentinel.data.remote

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 请求配置仅在内存中传递，默认字符串表示不包含请求地址或请求头。 */
class ChargingRequest private constructor(
    internal val url: HttpUrl,
    internal val headers: Headers,
) {
    internal fun normalizedText(): String = buildString {
        fun quoted(value: String): String = "'" + value.replace("'", "'\\''") + "'"
        append("curl ").append(quoted(url.toString()))
        for ((name, value) in headers) append(" -H ").append(quoted("$name: $value"))
    }

    companion object {
        private const val HOST = "charger-user.confong.cn"
        private const val PATH = "/user/devices"
        private val CMD_CONTINUATION = Regex("\\^\\s*\\n")
        private val HEADER_NAME = Regex("[A-Za-z0-9_-]+")
        private val TRANSPORT_HEADERS = setOf(
            "host", "content-length", "transfer-encoding", "connection", "accept-encoding",
            "proxy-authorization", "proxy-connection", "keep-alive", "te", "trailer", "upgrade",
        )
        private val FLAG_OPTIONS = setOf("--compressed", "--http1.1", "--http2", "--silent", "-s")

        /** 解析 DevTools 的 Copy as cURL (bash) 文本，不调用 shell。 */
        fun fromCurl(text: String): ChargingRequest {
            val normalized = text.trimStart('\uFEFF').replace("\r\n", "\n")
            if (CMD_CONTINUATION.containsMatchIn(normalized)) {
                invalid("请复制 cURL (bash) 版本")
            }
            val args = tokenize(normalized.replace("\\\n", ""))
            if (args.firstOrNull()?.lowercase(Locale.ROOT) !in setOf("curl", "curl.exe")) {
                invalid("请求文本应以 curl 开头")
            }

            var address: String? = null
            var method = "GET"
            val headers = linkedMapOf<String, String>()

            fun setAddress(value: String) {
                if (address != null) invalid("只接受一个设备查询地址")
                address = value
            }

            fun setHeader(rawName: String, rawValue: String) {
                val name = rawName.trim().lowercase(Locale.ROOT)
                if (!HEADER_NAME.matches(name) || rawValue.any { it != '\t' && it !in ' '..'~' }) {
                    invalid("请求头格式无效")
                }
                if (name !in TRANSPORT_HEADERS) headers[name] = rawValue.trimStart()
            }

            val options = args.listIterator(1)
            fun nextValue(): String {
                if (!options.hasNext()) invalid("请求参数不完整")
                return options.next()
            }

            while (options.hasNext()) {
                val option = options.next()
                when (option) {
                    in FLAG_OPTIONS -> Unit
                    "-H", "--header" -> {
                        val header = nextValue()
                        val separator = header.indexOf(':')
                        if (separator < 0) invalid("请求头格式无效")
                        setHeader(header.substring(0, separator), header.substring(separator + 1))
                    }
                    "-b", "--cookie" -> {
                        val cookie = nextValue()
                        if ('=' !in cookie) invalid("请使用包含会话 Cookie 的完整请求文本")
                        setHeader("Cookie", cookie)
                    }
                    "-X", "--request" -> method = nextValue().uppercase(Locale.ROOT)
                    "-A", "--user-agent" -> setHeader("User-Agent", nextValue())
                    "-e", "--referer" -> setHeader("Referer", nextValue())
                    "--url" -> setAddress(nextValue())
                    else -> {
                        if (!option.startsWith("https://")) invalid("发现不支持的 cURL 参数")
                        setAddress(option)
                    }
                }
            }
            if (method != "GET") invalid("只支持喵充电设备列表的 GET 请求")
            val url = validateUrl(address ?: invalid("缺少设备查询地址"))
            val requestHeaders = Headers.Builder().apply {
                for ((name, value) in headers) add(name, value)
            }.build()
            return ChargingRequest(url, requestHeaders)
        }

        private fun validateUrl(raw: String): HttpUrl {
            val uri = try {
                URI(raw)
            } catch (_: URISyntaxException) {
                invalid("设备查询地址格式无效")
            }
            if (!"https".equals(uri.scheme, ignoreCase = true) ||
                !HOST.equals(uri.host, ignoreCase = true) || uri.rawPath != PATH ||
                uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in setOf(-1, 443)
            ) {
                invalid("只允许指定的喵充电 HTTPS 设备查询接口")
            }
            val url = raw.toHttpUrlOrNull() ?: invalid("设备查询地址格式无效")
            val latitude = url.queryParameter("latitude")?.let(::finiteDecimal)
            val longitude = url.queryParameter("longitude")?.let(::finiteDecimal)
            if (url.querySize != 2 || latitude == null || latitude !in -90.0..90.0 ||
                longitude == null || longitude !in -180.0..180.0
            ) {
                invalid("请求必须包含有效的经纬度参数")
            }
            return url
        }

        private fun tokenize(text: String): List<String> {
            val tokens = mutableListOf<String>()
            val token = StringBuilder()
            var quote: Char? = null
            var started = false
            var i = 0
            while (i < text.length) {
                val char = text[i++]
                when {
                    quote == null && char in " \t\r\n" -> {
                        if (started) {
                            tokens.add(token.toString())
                            token.clear()
                            started = false
                        }
                    }
                    char == quote -> quote = null
                    quote == null && (char == '\'' || char == '"') -> {
                        started = true
                        quote = char
                    }
                    char == '\\' && quote != '\'' -> {
                        val next = text.getOrNull(i) ?: invalid("cURL 文本中的转义不完整")
                        started = true
                        if (quote == null || next == '"' || next == '\\') {
                            token.append(next)
                            i++
                        } else {
                            token.append(char)
                        }
                    }
                    else -> {
                        started = true
                        token.append(char)
                    }
                }
            }
            if (quote != null) invalid("cURL 文本中的引号不完整")
            if (started) tokens.add(token.toString())
            return tokens
        }

        private fun invalid(message: String): Nothing =
            throw ChargingException(ChargingException.Kind.INVALID_REQUEST, message)
    }
}
