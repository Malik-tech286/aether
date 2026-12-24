package com.aether.app.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Measures the connection itself: latency, download throughput and upload
 * throughput, from inside the app rather than from the agent's Linux shell.
 *
 * The shell runs in a proot container with no working outbound network on many
 * devices (the router case this tool was added for), so `curl`, `wget` and
 * `speedtest-cli` report nothing there. This tool uses the app's own OkHttp
 * client, which has the same network access the rest of the app has, and it
 * reports numbers the agent can act on instead of a raw byte count.
 *
 * Endpoints are Cloudflare's public speed endpoints
 * (https://speed.cloudflare.com/__down and /__up), which are unmetered,
 * worldwide and return a known number of bytes. The tool refuses private or
 * loopback addresses: it measures the internet path, not the LAN.
 */
class SpeedTestTool(
    private val client: OkHttpClient,
) : Tool {
    override val name = "speed_test"
    override val description =
        "Measure the real internet connection: ping (minimum and average round trip plus jitter), " +
            "download and upload throughput in Mbps, measured against Cloudflare's public speed endpoints. " +
            "Use this instead of curl/speedtest-cli in the shell, which has no working outbound network on " +
            "many devices. Returns numbers plus a plain reading of what they support (SD/HD/4K streaming, " +
            "video calls). Sizes are adjustable; defaults are 10 MB down and 5 MB up. Public addresses only."
    override val parametersSchema = Schema.obj(
        mapOf(
            "download_bytes" to Schema.integer("Payload size for the download test in bytes (default 10000000, max 50000000)."),
            "upload_bytes" to Schema.integer("Payload size for the upload test in bytes (default 5000000, max 20000000)."),
            "skip_upload" to Schema.boolean("Measure latency and download only (default false)."),
            "ping_count" to Schema.integer("Number of latency probes (default 5, max 10)."),
            "endpoint" to Schema.string("Base URL to measure against (default https://speed.cloudflare.com)."),
        ),
    )
    override val isReadOnly = true

    private companion object {
        const val DEFAULT_ENDPOINT = "https://speed.cloudflare.com"
        const val WARMUP_BYTES = 256 * 1024
    }

    override suspend fun execute(args: JsonObject, ctx: ToolContext): ToolResult = withContext(Dispatchers.IO) {
        val endpoint = (args["endpoint"]?.jsonPrimitive?.contentOrNull ?: DEFAULT_ENDPOINT).trimEnd('/')
        val downloadBytes = (args["download_bytes"]?.jsonPrimitive?.intOrNull ?: 10_000_000).coerceIn(256 * 1024, 50_000_000)
        val uploadBytes = (args["upload_bytes"]?.jsonPrimitive?.intOrNull ?: 5_000_000).coerceIn(256 * 1024, 20_000_000)
        val skipUpload = args["skip_upload"]?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() } ?: false
        val pingCount = (args["ping_count"]?.jsonPrimitive?.intOrNull ?: 5).coerceIn(1, 10)

        val base = runCatching { endpoint.toHttpUrlOrNull() }.getOrNull()
            ?: return@withContext ToolResult(false, "Not a valid endpoint URL: $endpoint")
        if (base.scheme != "http" && base.scheme != "https") {
            return@withContext ToolResult(false, "Only http(s) endpoints can be measured.")
        }
        // A speed test is about the internet path; refuse loopback and LAN
        // targets instead of turning the tool into a LAN port scanner.
        val resolved = runCatching { client.dns.lookup(base.host) }
        if (resolved.isFailure) {
            return@withContext ToolResult(
                false,
                "Could not resolve ${base.host}: ${resolved.exceptionOrNull()?.message ?: "no DNS answer"}. " +
                    "Check the connection first.",
            )
        }
        val publicCheck = runCatching { PublicHttpAddresses.validate(resolved.getOrThrow()) }
        if (publicCheck.isFailure) {
            return@withContext ToolResult(
                false,
                "speed_test only measures public internet endpoints, and ${base.host} resolves to a private " +
                    "or loopback address. Use browser_navigate or http_request for a device on your own network.",
            )
        }

        val http = client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .callTimeout(240, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        val report = StringBuilder()
        report.append("Speed test against ").append(endpoint).append('\n')
        report.append("(payloads: ").append(fmtBytes(downloadBytes.toLong())).append(" down, ")
            .append(if (skipUpload) "upload skipped" else fmtBytes(uploadBytes.toLong()) + " up").append(")\n\n")

        // Warm-up: opens TLS and the connection pool so the first measured
        // request is not paying for the handshake.
        runCatching { download(http, "$endpoint/__down?bytes=$WARMUP_BYTES") }

        val latencies = mutableListOf<Long>()
        for (i in 1..pingCount) {
            val probe = runCatching { ping(http, "$endpoint/__down?bytes=0") }
            probe.getOrNull()?.let { latencies += it }
            if (i == 1 && latencies.isEmpty()) {
                return@withContext ToolResult(
                    false,
                    "Could not reach $endpoint: ${probe.exceptionOrNull()?.message ?: "no answer"}",
                )
            }
        }
        if (latencies.isEmpty()) return@withContext ToolResult(false, "Could not reach $endpoint: no latency probe answered.")

        val minPing = latencies.minOrNull() ?: 0L
        val avgPing = latencies.average()
        val jitter = if (latencies.size < 2) 0.0 else
            latencies.zipWithNext { a, b -> abs(b - a) }.average()
        report.append(String.format(Locale.US, "Ping:    min %d ms, avg %.0f ms, jitter %.1f ms (%d probes)\n",
            minPing, avgPing, jitter, latencies.size))

        val download = runCatching { download(http, "$endpoint/__down?bytes=$downloadBytes") }
        val downMbps = download.getOrNull()?.let { (bytes, nanos) -> mbps(bytes, nanos) }
        if (downMbps == null) {
            report.append("Download: failed (").append(download.exceptionOrNull()?.message ?: "unknown error").append(")\n")
        } else {
            val (bytes, nanos) = download.getOrThrow()
            report.append(String.format(Locale.US, "Download: %.1f Mbps (%s in %.2f s)\n",
                downMbps, fmtBytes(bytes), nanos / 1_000_000_000.0))
        }

        var upMbps: Double? = null
        if (!skipUpload) {
            val upload = runCatching { upload(http, "$endpoint/__up", uploadBytes) }
            upMbps = upload.getOrNull()?.let { (bytes, nanos) -> mbps(bytes, nanos) }
            if (upMbps == null) {
                report.append("Upload:   failed (").append(upload.exceptionOrNull()?.message ?: "unknown error").append(")\n")
            } else {
                val (bytes, nanos) = upload.getOrThrow()
                report.append(String.format(Locale.US, "Upload:   %.1f Mbps (%s in %.2f s)\n",
                    upMbps, fmtBytes(bytes), nanos / 1_000_000_000.0))
            }
        }

        report.append('\n').append(reading(minPing, jitter, downMbps, upMbps))
        ToolResult(true, report.toString())
    }

    private fun ping(http: OkHttpClient, url: String): Long {
        val request = Request.Builder().url(url).header("Cache-Control", "no-store").build()
        val started = System.nanoTime()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body?.byteStream()?.use { it.readBytes() }
        }
        return (System.nanoTime() - started) / 1_000_000
    }

    /** Returns (bytes read, elapsed nanoseconds) for the whole body. */
    private fun download(http: OkHttpClient, url: String): Pair<Long, Long> {
        val request = Request.Builder().url(url).header("Cache-Control", "no-store").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("empty response body")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            body.byteStream().use { stream ->
                val started = System.nanoTime()
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                }
                val elapsed = System.nanoTime() - started
                if (total <= 0L) throw IOException("server returned no bytes")
                return total to elapsed
            }
        }
    }

    /** Returns (bytes sent, elapsed nanoseconds) for the upload. */
    private fun upload(http: OkHttpClient, url: String, size: Int): Pair<Long, Long> {
        val body = RandomBytesBody(size, "application/octet-stream".toMediaTypeOrNull())
        val request = Request.Builder().url(url).post(body).build()
        val started = System.nanoTime()
        http.newCall(request).execute().use { response ->
            response.body?.byteStream()?.use { it.readBytes() }
            val elapsed = System.nanoTime() - started
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return size.toLong() to elapsed
        }
    }

    private fun mbps(bytes: Long, nanos: Long): Double =
        if (nanos <= 0L) 0.0 else bytes * 8.0 / (nanos / 1_000_000_000.0) / 1_000_000.0

    private fun fmtBytes(bytes: Long): String = when {
        bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
        bytes >= 1_000 -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }

    /** Turns the numbers into what they actually support, which is what the agent reports onward. */
    private fun reading(pingMs: Long, jitterMs: Double, downMbps: Double?, upMbps: Double?): String {
        val lines = StringBuilder()
        val down = downMbps
        val verdict = when {
            down == null -> "the download leg failed, so throughput is unknown"
            down >= 100 -> "fast enough for 4K streaming and large downloads"
            down >= 25 -> "comfortable for 4K streaming and video calls"
            down >= 10 -> "fine for HD streaming and video calls"
            down >= 3 -> "enough for SD streaming and browsing; HD will buffer"
            else -> "slow: streaming and video calls will struggle"
        }
        lines.append("Reading: ").append(verdict)
        if (upMbps != null) {
            lines.append("; upload ").append(String.format(Locale.US, "%.1f", upMbps)).append(" Mbps is ")
            lines.append(
                when {
                    upMbps >= 20 -> "plenty for uploading video and backups"
                    upMbps >= 5 -> "enough for video calls and normal uploads"
                    upMbps >= 1 -> "thin: large uploads will crawl"
                    else -> "very thin: video calls and uploads will fail"
                },
            )
        }
        lines.append(".\n")
        val quality = when {
            pingMs <= 20 && jitterMs <= 5 -> "low latency, stable"
            pingMs <= 60 -> "normal latency"
            pingMs <= 120 -> "noticeable latency"
            else -> "high latency"
        }
        lines.append("Latency: ").append(quality)
        if (jitterMs > 30) lines.append("; the jitter is high, which makes calls and games choppy")
        lines.append(".\n")
        return lines.toString()
    }

    /** Random bytes, so no compression or deduplication can make the upload look faster than it is. */
    private class RandomBytesBody(
        private val size: Int,
        private val mediaType: okhttp3.MediaType?,
    ) : RequestBody() {
        override fun contentType() = mediaType

        override fun contentLength() = size.toLong()

        override fun writeTo(sink: BufferedSink) {
            val chunk = ByteArray(64 * 1024)
            var remaining = size
            var seed = 0x2545F4914F6CDD1DL
            while (remaining > 0) {
                val count = minOf(chunk.size, remaining)
                var i = 0
                while (i < count) {
                    seed = seed * 6364136223846793005L + 1442695040888963407L
                    chunk[i] = (seed ushr 33).toByte()
                    i++
                }
                sink.write(chunk, 0, count)
                remaining -= count
            }
        }
    }
}
