package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.RemoteServerConfig
import com.flacsentinel.pro.core.model.RemoteTrackItem
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.data.local.RemoteServerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Tailscale / Plex / HTTP-WebDAV remote lossless library controller supporting
 * HTTP `Range: bytes=0-65535` FLAC `STREAMINFO` header audits and chunked stream piping
 * into [NativeAudioBridge].
 */
class RemoteLibraryManager(
    private val database: FlacSentinelDatabase,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient()
) : RemoteLibraryController {

    private val dao = database.remoteServerDao()
    private val json = Json { ignoreUnknownKeys = true }

    override fun observeServers(): Flow<List<RemoteServerConfig>> {
        return dao.observeServers().map { entities ->
            entities.map { entity ->
                RemoteServerConfig(
                    id = entity.id,
                    name = entity.name,
                    baseUrl = entity.baseUrl,
                    serverType = entity.serverType,
                    authToken = entity.authToken,
                    isEnabled = entity.isEnabled
                )
            }
        }
    }

    override suspend fun saveServer(config: RemoteServerConfig): Long = withContext(Dispatchers.IO) {
        val cleanUrl = config.baseUrl.trim().trimEnd('/')
        dao.upsertServer(
            RemoteServerEntity(
                id = config.id,
                name = config.name.trim(),
                baseUrl = cleanUrl,
                serverType = config.serverType.trim().uppercase(),
                authToken = config.authToken.trim(),
                isEnabled = config.isEnabled
            )
        )
    }

    override suspend fun deleteServer(serverId: Long) = withContext(Dispatchers.IO) {
        dao.deleteServer(serverId)
    }

    override suspend fun fetchRemoteTracks(serverId: Long): Result<List<RemoteTrackItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val server = dao.getServer(serverId)
                    ?: throw IllegalArgumentException("Remote server not found: $serverId")
                if (!server.isEnabled) {
                    throw IllegalStateException("Remote server '${server.name}' is disabled")
                }

                if (server.serverType.equals("PLEX", ignoreCase = true)) {
                    fetchPlexTracks(server)
                } else {
                    fetchHttpOrWebDavTracks(server)
                }
            }
        }

    override suspend fun auditRemoteTrackHeader(remoteTrack: RemoteTrackItem): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val server = dao.getServer(remoteTrack.serverId)
                val reqBuilder = Request.Builder()
                    .url(remoteTrack.streamUrl)
                    .header("Range", "bytes=0-65535")
                applyAuthHeaders(reqBuilder, server)

                val headerBytes = okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 206) {
                        throw IOException("HTTP ${response.code} fetching remote header")
                    }
                    val stream = response.body?.byteStream()
                        ?: throw IOException("Empty HTTP body")
                    stream.use { input ->
                        val buffer = ByteArray(65536)
                        var total = 0
                        while (total < buffer.size) {
                            val read = input.read(buffer, total, buffer.size - total)
                            if (read <= 0) break
                            total += read
                        }
                        buffer.copyOf(total)
                    }
                }

                val parsed = parseFlacStreamInfo(headerBytes)
                    ?: throw IOException("Not a valid FLAC bitstream (missing fLaC/STREAMINFO in initial 64 KB)")

                val durationSec = if (parsed.sampleRate > 0) {
                    parsed.totalSamples.toDouble() / parsed.sampleRate.toDouble()
                } else {
                    0.0
                }
                val estBitrateKbps = if (durationSec > 0.0 && remoteTrack.fileSizeBytes > 0L) {
                    ((remoteTrack.fileSizeBytes * 8.0) / durationSec / 1000.0).toInt()
                } else {
                    remoteTrack.bitrateKbps
                }

                buildString {
                    appendLine("FLAC Remote Header Audit (${headerBytes.size} bytes ranged)")
                    appendLine("Format: ${parsed.bitDepth}-bit / ${parsed.sampleRate} Hz (${parsed.channels} ch)")
                    appendLine("Total Samples: ${parsed.totalSamples} (%.2f s)".format(durationSec))
                    appendLine("Estimated Bitrate: $estBitrateKbps kbps")
                    appendLine("STREAMINFO MD5: ${parsed.streaminfoMd5Hex}")
                    if (parsed.allZeroMd5) {
                        appendLine("Warning: STREAMINFO MD5 is all zeros (unverified encoder)")
                    }
                }.trim()
            }
        }

    /**
     * Streams chunked HTTP response bytes from [remoteTrack] directly into
     * `NativeAudioBridge.nativeStartStreamSession` / `nativePushStreamChunk`.
     */
    suspend fun streamRemoteTrackToNative(
        remoteTrack: RemoteTrackItem,
        lufsNormalizeGainDb: Float,
        shouldContinue: () -> Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!NativeAudioBridge.isNativeLoaded) {
                throw IllegalStateException("Native audio engine is not loaded")
            }
            val server = dao.getServer(remoteTrack.serverId)
            val reqBuilder = Request.Builder().url(remoteTrack.streamUrl)
            applyAuthHeaders(reqBuilder, server)

            okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} opening remote audio stream")
                }
                val body = response.body ?: throw IOException("Empty audio response body")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: remoteTrack.fileSizeBytes

                val started = NativeAudioBridge.nativeStartStreamSession(
                    totalBytes = totalBytes,
                    lufsNormalizeGainDb = lufsNormalizeGainDb
                )
                if (!started) {
                    throw IOException("Native stream session failed to initialize")
                }

                try {
                    val buffer = ByteArray(STREAM_CHUNK_BYTES)
                    body.byteStream().use { input ->
                        while (shouldContinue()) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue

                            var offset = 0
                            while (offset < read && shouldContinue()) {
                                val slice = if (offset == 0) buffer else buffer.copyOfRange(offset, read)
                                val remaining = read - offset
                                val pushed = NativeAudioBridge.nativePushStreamChunk(slice, remaining)
                                if (pushed > 0) {
                                    offset += pushed
                                } else if (pushed == 0) {
                                    // Ring buffer temporarily full; yield briefly before retry
                                    delay(10L)
                                } else {
                                    throw IOException("Native stream ring buffer rejected chunk ($pushed)")
                                }
                            }
                        }
                    }
                } finally {
                    NativeAudioBridge.nativeEndStreamSession()
                }
            }
        }
    }

    private fun fetchPlexTracks(server: RemoteServerEntity): List<RemoteTrackItem> {
        val baseUrl = server.baseUrl.trimEnd('/')
        val sectionsUrl = "$baseUrl/library/sections"
        val sectionsBody = executeGetString(sectionsUrl, server)

        val sectionIds = parsePlexMusicSectionKeys(sectionsBody)
        if (sectionIds.isEmpty()) return emptyList()

        val tracks = mutableListOf<RemoteTrackItem>()
        for (sectionId in sectionIds) {
            val tracksUrl = "$baseUrl/library/sections/$sectionId/all?type=10"
            val body = executeGetString(tracksUrl, server)
            tracks += parsePlexTrackList(body, server)
        }
        return tracks
    }

    private fun parsePlexMusicSectionKeys(body: String): List<String> {
        val trimmed = body.trimStart()
        if (trimmed.startsWith("{")) {
            val root = json.parseToJsonElement(trimmed).jsonObject
            val directories = root["MediaContainer"]?.jsonObject?.get("Directory")?.jsonArray ?: return emptyList()
            val musicKeys = directories.mapNotNull { dirEl ->
                val obj = dirEl.jsonObject
                val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (type.equals("artist", ignoreCase = true) || type.equals("music", ignoreCase = true)) {
                    obj["key"]?.jsonPrimitive?.contentOrNull
                } else {
                    null
                }
            }
            return musicKeys.ifEmpty {
                directories.mapNotNull { it.jsonObject["key"]?.jsonPrimitive?.contentOrNull }
            }
        }

        // XML fallback
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(body))
        val musicKeys = mutableListOf<String>()
        val allKeys = mutableListOf<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Directory") {
                val key = parser.getAttributeValue(null, "key")
                val type = parser.getAttributeValue(null, "type")
                if (!key.isNullOrBlank()) {
                    allKeys += key
                    if (type.equals("artist", ignoreCase = true) || type.equals("music", ignoreCase = true)) {
                        musicKeys += key
                    }
                }
            }
            event = parser.next()
        }
        return musicKeys.ifEmpty { allKeys }
    }

    private fun parsePlexTrackList(body: String, server: RemoteServerEntity): List<RemoteTrackItem> {
        val trimmed = body.trimStart()
        val baseUrl = server.baseUrl.trimEnd('/')
        val tokenSuffix = if (server.authToken.isNotBlank()) "?X-Plex-Token=${server.authToken}" else ""

        if (trimmed.startsWith("{")) {
            val root = json.parseToJsonElement(trimmed).jsonObject
            val metadataArr = root["MediaContainer"]?.jsonObject?.get("Metadata")?.jsonArray
                ?: return emptyList()

            return metadataArr.mapNotNull { itemEl ->
                val item = itemEl.jsonObject
                val media = item["Media"]?.jsonArray?.firstOrNull()?.jsonObject
                val part = media?.get("Part")?.jsonArray?.firstOrNull()?.jsonObject
                val partKey = part?.get("key")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null

                val streams = part["Stream"]?.jsonArray
                val audioStream = streams?.firstOrNull {
                    it.jsonObject["streamType"]?.jsonPrimitive?.intOrNull == 2
                }?.jsonObject

                val codec = media["audioCodec"]?.jsonPrimitive?.contentOrNull
                    ?: audioStream?.get("codec")?.jsonPrimitive?.contentOrNull
                    ?: ""
                val container = media["container"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isFlac = codec.equals("flac", ignoreCase = true) ||
                    container.equals("flac", ignoreCase = true) ||
                    partKey.endsWith(".flac", ignoreCase = true)
                if (!isFlac) return@mapNotNull null

                val thumbPath = item["thumb"]?.jsonPrimitive?.contentOrNull
                    ?: item["parentThumb"]?.jsonPrimitive?.contentOrNull
                    ?: ""

                RemoteTrackItem(
                    id = item["ratingKey"]?.jsonPrimitive?.contentOrNull ?: partKey,
                    serverId = server.id,
                    title = item["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    artist = item["grandparentTitle"]?.jsonPrimitive?.contentOrNull
                        ?: item["originalTitle"]?.jsonPrimitive?.contentOrNull
                        ?: "",
                    album = item["parentTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    durationMs = item["duration"]?.jsonPrimitive?.longOrNull ?: 0L,
                    sampleRate = audioStream?.get("samplingRate")?.jsonPrimitive?.intOrNull ?: 44100,
                    bitDepth = audioStream?.get("bitDepth")?.jsonPrimitive?.intOrNull ?: 16,
                    bitrateKbps = media["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                    streamUrl = buildPlexUrl(baseUrl, partKey, tokenSuffix),
                    coverUrl = if (thumbPath.isNotBlank()) buildPlexUrl(baseUrl, thumbPath, tokenSuffix) else "",
                    fileSizeBytes = part["size"]?.jsonPrimitive?.longOrNull ?: 0L
                )
            }
        }

        // XML fallback
        val result = mutableListOf<RemoteTrackItem>()
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(body))
        var event = parser.eventType

        var currentId = ""
        var currentTitle = ""
        var currentArtist = ""
        var currentAlbum = ""
        var currentDuration = 0L
        var currentThumb = ""
        var currentCodec = ""
        var currentContainer = ""
        var currentBitrate = 0
        var currentSampleRate = 44100
        var currentBitDepth = 16
        var currentPartKey = ""
        var currentSize = 0L

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "Track" -> {
                        currentId = parser.getAttributeValue(null, "ratingKey").orEmpty()
                        currentTitle = parser.getAttributeValue(null, "title").orEmpty()
                        currentArtist = parser.getAttributeValue(null, "grandparentTitle").orEmpty()
                        currentAlbum = parser.getAttributeValue(null, "parentTitle").orEmpty()
                        currentDuration = parser.getAttributeValue(null, "duration")?.toLongOrNull() ?: 0L
                        currentThumb = parser.getAttributeValue(null, "thumb")
                            ?: parser.getAttributeValue(null, "parentThumb")
                            ?: ""
                        currentCodec = ""
                        currentContainer = ""
                        currentBitrate = 0
                        currentSampleRate = 44100
                        currentBitDepth = 16
                        currentPartKey = ""
                        currentSize = 0L
                    }
                    "Media" -> {
                        currentCodec = parser.getAttributeValue(null, "audioCodec").orEmpty()
                        currentContainer = parser.getAttributeValue(null, "container").orEmpty()
                        currentBitrate = parser.getAttributeValue(null, "bitrate")?.toIntOrNull() ?: 0
                    }
                    "Part" -> {
                        currentPartKey = parser.getAttributeValue(null, "key").orEmpty()
                        currentSize = parser.getAttributeValue(null, "size")?.toLongOrNull() ?: 0L
                    }
                    "Stream" -> {
                        val sType = parser.getAttributeValue(null, "streamType")
                        if (sType == "2") {
                            currentSampleRate = parser.getAttributeValue(null, "samplingRate")?.toIntOrNull()
                                ?: currentSampleRate
                            currentBitDepth = parser.getAttributeValue(null, "bitDepth")?.toIntOrNull()
                                ?: currentBitDepth
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (parser.name == "Track" && currentPartKey.isNotBlank()) {
                    val isFlac = currentCodec.equals("flac", true) ||
                        currentContainer.equals("flac", true) ||
                        currentPartKey.endsWith(".flac", true)
                    if (isFlac) {
                        result += RemoteTrackItem(
                            id = currentId.ifBlank { currentPartKey },
                            serverId = server.id,
                            title = currentTitle,
                            artist = currentArtist,
                            album = currentAlbum,
                            durationMs = currentDuration,
                            sampleRate = currentSampleRate,
                            bitDepth = currentBitDepth,
                            bitrateKbps = currentBitrate,
                            streamUrl = buildPlexUrl(baseUrl, currentPartKey, tokenSuffix),
                            coverUrl = if (currentThumb.isNotBlank()) buildPlexUrl(baseUrl, currentThumb, tokenSuffix) else "",
                            fileSizeBytes = currentSize
                        )
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun fetchHttpOrWebDavTracks(server: RemoteServerEntity): List<RemoteTrackItem> {
        val baseUrl = server.baseUrl.trimEnd('/')
        val body = executeGetString(baseUrl, server)
        val trimmed = body.trimStart()

        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            val rootEl = json.parseToJsonElement(trimmed)
            val array = when (rootEl) {
                is JsonArray -> rootEl
                is JsonObject -> rootEl["tracks"]?.jsonArray
                    ?: rootEl["items"]?.jsonArray
                    ?: rootEl["files"]?.jsonArray
                    ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            return parseJsonTrackIndex(array, server, baseUrl)
        }

        // WebDAV XML multistatus fallback or HTML href listing fallback
        if (trimmed.startsWith("<")) {
            val hrefRegex = Regex("""<(?:[a-zA-Z0-9]+:)?href[^>]*>([^<]+)</(?:[a-zA-Z0-9]+:)?href>|href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val items = mutableListOf<RemoteTrackItem>()
            hrefRegex.findAll(body).forEachIndexed { idx, match ->
                val rawHref = (match.groupValues[1].ifBlank { match.groupValues[2] }).trim()
                if (rawHref.endsWith(".flac", ignoreCase = true)) {
                    val fullUrl = resolveUrl(baseUrl, rawHref)
                    val fileName = URLDecoder.decode(rawHref.substringAfterLast('/'), "UTF-8")
                    items += RemoteTrackItem(
                        id = "${server.id}_$idx",
                        serverId = server.id,
                        title = fileName.substringBeforeLast('.'),
                        artist = "",
                        album = server.name,
                        durationMs = 0L,
                        sampleRate = 44100,
                        bitDepth = 16,
                        bitrateKbps = 0,
                        streamUrl = fullUrl,
                        coverUrl = "",
                        fileSizeBytes = 0L
                    )
                }
            }
            return items
        }

        return emptyList()
    }

    private fun parseJsonTrackIndex(
        array: JsonArray,
        server: RemoteServerEntity,
        baseUrl: String
    ): List<RemoteTrackItem> {
        return array.mapIndexedNotNull { index, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val rawUrl = obj["streamUrl"]?.jsonPrimitive?.contentOrNull
                ?: obj["url"]?.jsonPrimitive?.contentOrNull
                ?: obj["path"]?.jsonPrimitive?.contentOrNull
                ?: obj["name"]?.jsonPrimitive?.contentOrNull
                ?: return@mapIndexedNotNull null
            val type = obj["type"]?.jsonPrimitive?.contentOrNull
            if (type.equals("directory", ignoreCase = true)) return@mapIndexedNotNull null
            if (!rawUrl.endsWith(".flac", ignoreCase = true) && obj["streamUrl"] == null) {
                return@mapIndexedNotNull null
            }

            val fullUrl = resolveUrl(baseUrl, rawUrl)
            val fileName = rawUrl.substringAfterLast('/')
            val title = obj["title"]?.jsonPrimitive?.contentOrNull
                ?: fileName.substringBeforeLast('.')
            val cover = obj["coverUrl"]?.jsonPrimitive?.contentOrNull
                ?.let { resolveUrl(baseUrl, it) }
                .orEmpty()

            RemoteTrackItem(
                id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "${server.id}_$index",
                serverId = server.id,
                title = title,
                artist = obj["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                album = obj["album"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                sampleRate = obj["sampleRate"]?.jsonPrimitive?.intOrNull ?: 44100,
                bitDepth = obj["bitDepth"]?.jsonPrimitive?.intOrNull ?: 16,
                bitrateKbps = obj["bitrateKbps"]?.jsonPrimitive?.intOrNull ?: 0,
                streamUrl = fullUrl,
                coverUrl = cover,
                fileSizeBytes = obj["fileSizeBytes"]?.jsonPrimitive?.longOrNull
                    ?: obj["size"]?.jsonPrimitive?.longOrNull
                    ?: 0L
            )
        }
    }

    private fun executeGetString(url: String, server: RemoteServerEntity): String {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, application/xml, text/xml")
        applyAuthHeaders(reqBuilder, server)
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} from $url")
            }
            return response.body?.string() ?: throw IOException("Empty response from $url")
        }
    }

    private fun applyAuthHeaders(builder: Request.Builder, server: RemoteServerEntity?) {
        if (server == null || server.authToken.isBlank()) return
        if (server.serverType.equals("PLEX", ignoreCase = true)) {
            builder.header("X-Plex-Token", server.authToken)
        } else {
            builder.header("Authorization", "Bearer ${server.authToken}")
        }
    }

    private fun buildPlexUrl(baseUrl: String, path: String, tokenSuffix: String): String {
        val normalized = if (path.startsWith("http://") || path.startsWith("https://")) {
            path
        } else {
            val cleanPath = if (path.startsWith('/')) path else "/$path"
            "$baseUrl$cleanPath"
        }
        return if (tokenSuffix.isEmpty() || normalized.contains("X-Plex-Token=")) {
            normalized
        } else if (normalized.contains('?')) {
            "$normalized&${tokenSuffix.removePrefix("?")}"
        } else {
            "$normalized$tokenSuffix"
        }
    }

    private fun resolveUrl(baseUrl: String, pathOrUrl: String): String {
        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) return pathOrUrl
        val base = baseUrl.toHttpUrlOrNull() ?: return "$baseUrl/${pathOrUrl.trimStart('/')}"
        return base.resolve(pathOrUrl)?.toString() ?: "$baseUrl/${pathOrUrl.trimStart('/')}"
    }

    data class FlacStreamInfoHeader(
        val sampleRate: Int,
        val channels: Int,
        val bitDepth: Int,
        val totalSamples: Long,
        val streaminfoMd5Hex: String,
        val allZeroMd5: Boolean
    )

    companion object {
        private const val STREAM_CHUNK_BYTES = 32 * 1024

        internal fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /**
         * Parses a FLAC `STREAMINFO` metadata block from an initial header byte buffer.
         */
        internal fun parseFlacStreamInfo(bytes: ByteArray): FlacStreamInfoHeader? {
            if (bytes.size < 42) return null

            var offset = 0
            // Skip optional ID3v2 tag prepended before fLaC
            if (bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte() &&
                bytes.size >= 10
            ) {
                val id3Size = ((bytes[6].toInt() and 0x7F) shl 21) or
                    ((bytes[7].toInt() and 0x7F) shl 14) or
                    ((bytes[8].toInt() and 0x7F) shl 7) or
                    (bytes[9].toInt() and 0x7F)
                offset = 10 + id3Size
            }

            if (offset + 42 > bytes.size) return null
            if (bytes[offset] != 'f'.code.toByte() ||
                bytes[offset + 1] != 'L'.code.toByte() ||
                bytes[offset + 2] != 'a'.code.toByte() ||
                bytes[offset + 3] != 'C'.code.toByte()
            ) {
                return null
            }

            offset += 4
            val blockType = bytes[offset].toInt() and 0x7F
            val blockLength = ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            offset += 4

            if (blockType != 0 || blockLength < 34 || offset + 34 > bytes.size) {
                return null
            }

            // STREAMINFO bytes 10..17 hold 64 bits:
            // [20 bits sampleRate][3 bits channels-1][5 bits bps-1][36 bits totalSamples]
            var packed = 0L
            for (i in 0 until 8) {
                packed = (packed shl 8) or (bytes[offset + 10 + i].toLong() and 0xFFL)
            }

            val sampleRate = ((packed ushr 44) and 0xFFFFFL).toInt()
            val channels = ((packed ushr 41) and 0x07L).toInt() + 1
            val bitDepth = ((packed ushr 36) and 0x1FL).toInt() + 1
            val totalSamples = packed and 0xFFFFFFFFFL

            val md5Hex = buildString(32) {
                for (i in 0 until 16) {
                    val b = bytes[offset + 18 + i].toInt() and 0xFF
                    append("%02x".format(b))
                }
            }
            val allZero = md5Hex.all { it == '0' }

            return FlacStreamInfoHeader(
                sampleRate = sampleRate,
                channels = channels,
                bitDepth = bitDepth,
                totalSamples = totalSamples,
                streaminfoMd5Hex = md5Hex,
                allZeroMd5 = allZero
            )
        }
    }
}
