package net.jejer.hipda.data.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import net.jejer.hipda.BuildConfig
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.source

internal class UpdateVerificationException(message: String) : IOException(message)

internal const val UPDATE_USER_AGENT: String = "HiPDA-Next/${BuildConfig.VERSION_NAME}"

internal object UpdateNetwork {
    const val MANIFEST_URL: String = "https://api.github.com/repos/motodefy520/hipda-next-cat/releases/latest"
    const val MAX_REDIRECTS: Int = 5
    const val MAX_MANIFEST_BYTES: Long = 64L * 1024L
    const val MAX_APK_BYTES: Long = 200L * 1024L * 1024L
    const val PROGRESS_MIN_BYTES: Long = 256L * 1024L

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "api.github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com",
    )
    private val json = Json { ignoreUnknownKeys = true }

    internal fun resolveAndValidateUrl(base: HttpUrl?, raw: String): HttpUrl? {
        if (raw.isEmpty() || '\\' in raw || raw.any { it.isISOControl() || it.isWhitespace() || Character.isSpaceChar(it) || it == '\u200B' || it == '\uFEFF' }) return null
        val head = raw.substringBefore('?').substringBefore('#')
        if (base == null && !head.startsWith("https://", ignoreCase = true)) return null
        val authorityPrefix = when {
            "://" in head -> head.substringAfter("://").takeIf { it.isNotEmpty() && !it.startsWith('/') } ?: return null
            head.startsWith("//") -> head.substring(2)
            else -> null
        }
        if (authorityPrefix != null && authorityPrefix.substringBefore('/').let { it.isEmpty() || '@' in it }) return null
        val resolved = (if (base == null) raw.toHttpUrlOrNull() else base.resolve(raw)) ?: return null
        if (resolved.scheme != "https" || resolved.port != 443 || resolved.host.lowercase(Locale.ROOT) !in ALLOWED_HOSTS) return null
        if (resolved.username.isNotEmpty() || resolved.password.isNotEmpty() || resolved.encodedUsername.isNotEmpty() || resolved.encodedPassword.isNotEmpty() || '@' in resolved.host) return null
        return resolved
    }

    internal suspend fun <T> executeAllowedGet(client: OkHttpClient, rawUrl: String, activeCall: AtomicReference<Call?>? = null, onResponse: (Call, Response) -> T): T {
        val ctx = currentCoroutineContext()
        var currentUrl = resolveAndValidateUrl(null, rawUrl) ?: throw IOException("Disallowed update URL")
        var redirects = 0
        while (true) {
            ctx.ensureActive()
            val call = client.newCall(Request.Builder().url(currentUrl).get().build())
            activeCall?.set(call)
            if (!ctx.isActive) { call.cancel(); activeCall?.compareAndSet(call, null); throw CancellationException() }
            val handle = ctx.job.invokeOnCompletion { if (it != null) call.cancel() }
            val nextUrl: HttpUrl = try {
                call.execute().use { res ->
                    when {
                        res.code in REDIRECT_CODES -> {
                            val location = res.header("Location")
                            if (location.isNullOrEmpty() || redirects >= MAX_REDIRECTS) throw IOException("Invalid or excessive redirects")
                            resolveAndValidateUrl(currentUrl, location) ?: throw IOException("Disallowed redirect URL")
                        }
                        res.code != 200 -> throw IOException("HTTP ${res.code}")
                        else -> return onResponse(call, res)
                    }
                }
            } finally {
                handle.dispose()
                activeCall?.compareAndSet(call, null)
            }
            currentUrl = nextUrl
            redirects++
        }
    }

    internal suspend fun fetchManifest(client: OkHttpClient, activeCall: AtomicReference<Call?>? = null): UpdateManifest {
        val ctx = currentCoroutineContext()
        return executeAllowedGet(client, MANIFEST_URL, activeCall) { call, response ->
            val body = response.body
            if (body.contentLength() > MAX_MANIFEST_BYTES) { call.cancel(); throw IOException("Manifest exceeds limit") }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            var total = 0L
            body.byteStream().use { input ->
                while (true) {
                    if (!ctx.isActive) { call.cancel(); throw CancellationException() }
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > MAX_MANIFEST_BYTES) { call.cancel(); throw IOException("Manifest exceeds limit") }
                    out.write(buf, 0, read)
                }
            }
            val payload = out.toByteArray().decodeToString(throwOnInvalidSequence = true)
            val root = json.parseToJsonElement(payload).jsonObject
            val manifest = if (root["tag_name"] is JsonPrimitive) {
                parseGithubReleaseManifest(root)
            } else {
                json.decodeFromString(UpdateManifest.serializer(), payload)
            }
            if (manifest.versionCode <= 0 || manifest.versionName.isBlank() || manifest.minSdk < 1 ||
                manifest.size !in 1L..MAX_APK_BYTES || !SHA256_REGEX.matches(manifest.sha256) ||
                resolveAndValidateUrl(null, manifest.apkUrl) == null
            ) throw IOException("Invalid update manifest")
            manifest
        }
    }

    internal suspend fun downloadApkToPart(client: OkHttpClient, manifest: UpdateManifest, partFile: File, activeCall: AtomicReference<Call?>? = null, onProgress: (Long) -> Unit) {
        val ctx = currentCoroutineContext()
        var completed = false
        try {
            partFile.parentFile?.mkdirs()
            executeAllowedGet(client, manifest.apkUrl, activeCall) { call, response ->
                val body = response.body
                if (body.contentLength() > manifest.size) { call.cancel(); throw UpdateVerificationException("APK exceeds manifest size") }
                val digest = MessageDigest.getInstance("SHA-256")
                val minStep = minOf(PROGRESS_MIN_BYTES, maxOf(1L, manifest.size / 100L))
                val buf = ByteArray(8 * 1024)
                var written = 0L
                var reported = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            if (!ctx.isActive) { call.cancel(); throw CancellationException() }
                            val read = input.read(buf)
                            if (read < 0) break
                            if (written + read > manifest.size) { call.cancel(); throw UpdateVerificationException("APK exceeds manifest size") }
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            written += read
                            if (written - reported >= minStep || written == manifest.size) { reported = written; onProgress(written) }
                        }
                        output.fd.sync()
                    }
                }
                if (written != manifest.size || !digest.digest().toByteString().hex().equals(manifest.sha256, ignoreCase = true)) {
                    throw UpdateVerificationException("APK integrity mismatch")
                }
                completed = true
            }
        } finally {
            if (!completed) partFile.delete()
        }
    }

    internal fun verifyFileSizeAndSha256(file: File, manifest: UpdateManifest): Boolean {
        if (!file.isFile || file.length() != manifest.size) return false
        val sink = HashingSink.sha256(blackholeSink())
        file.source().buffer().use { it.readAll(sink) }
        return sink.hash.hex().equals(manifest.sha256, ignoreCase = true)
    }

    /** 将 GitHub Releases `/releases/latest` API 返回转换为内部 [UpdateManifest]，选择与本机版本匹配的 APK 资产。 */
    internal fun parseGithubReleaseManifest(root: JsonObject): UpdateManifest {
        if ((root["draft"] as? JsonPrimitive)?.content == "true" || (root["prerelease"] as? JsonPrimitive)?.content == "true") {
            throw IOException("Prerelease or draft release is not an update target")
        }
        val tagName = (root["tag_name"] as? JsonPrimitive)?.content.orEmpty()
        val versionName = tagName.trim().removePrefix("v").removePrefix("V").trim()
        if (versionName.isBlank()) throw IOException("Empty release tag_name")
        val parts = parseVersionNumberParts(versionName)
        val scaleMajor = 10_000
        val scaleMinor = 100
        val derivedVersionCode = parts[0] * scaleMajor + parts[1] * scaleMinor + parts[2] + versionSuffixOrdinal(versionName)
        if (derivedVersionCode <= 0) throw IOException("Invalid release version number: $versionName")

        val assets = (root["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val apkAssets = assets.filter {
            (it["name"] as? JsonPrimitive)?.content.orEmpty().endsWith(".apk", ignoreCase = true)
        }
        if (apkAssets.isEmpty()) throw IOException("Release has no APK asset")
        val selected = selectReleaseApkAsset(apkAssets) ?: throw IOException("No suitable APK asset")

        val apkUrl = (selected["browser_download_url"] as? JsonPrimitive)?.content.orEmpty()
        val size = (selected["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        val digestRaw = (selected["digest"] as? JsonPrimitive)?.content.orEmpty()
        val sha256 = digestRaw.removePrefix("sha256:").trim()
        val notes = (root["body"] as? JsonPrimitive)?.content.orEmpty()
        return UpdateManifest(
            versionCode = derivedVersionCode,
            versionName = versionName,
            apkUrl = apkUrl,
            sha256 = sha256,
            size = size,
            notes = notes,
            minSdk = 26,
        )
    }

    private fun selectReleaseApkAsset(apkAssets: List<JsonObject>): JsonObject? {
        val magicVFirst = BuildConfig.IS_MAGIC_V_BUILD
        fun nameOf(asset: JsonObject): String = (asset["name"] as? JsonPrimitive)?.content.orEmpty().lowercase(Locale.ROOT)
        return if (magicVFirst) {
            apkAssets.firstOrNull { "magicv" in nameOf(it) } ?: apkAssets.firstOrNull()
        } else {
            apkAssets.firstOrNull { "magicv" !in nameOf(it) && "signed-release" in nameOf(it) }
                ?: apkAssets.firstOrNull { "magicv" !in nameOf(it) }
                ?: apkAssets.firstOrNull()
        }
    }
}

/** 解析语义化版本号前三段整数（忽略 `-magicv` 等后缀与 `0.6.8a` 的修订字母）。 */
internal fun parseVersionNumberParts(version: String): List<Int> {
    val clean = version.trim().removePrefix("v").removePrefix("V").substringBefore('-')
    val raw = clean.split('.')
    return List(3) { idx ->
        raw.getOrNull(idx).orEmpty().takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0
    }
}

/** 修订后缀顺序：无后缀=0，`a`=1、`b`=2 …，使 `0.6.8a` 高于 `0.6.8` 且 versionCode 与 609 对齐。 */
internal fun versionSuffixOrdinal(version: String): Int {
    val clean = version.trim().removePrefix("v").removePrefix("V").substringBefore('-')
    val suffix = clean.split('.').getOrNull(2).orEmpty().dropWhile { it in '0'..'9' }.lowercase(Locale.ROOT)
    val first = suffix.firstOrNull() ?: return 0
    return if (first in 'a'..'z') first - 'a' + 1 else 0
}

/** 版本号（tag_name）对比：`remote` 高于 `current` 时返回 true（如 `0.6.7` > `0.6.6`、`0.6.8a` > `0.6.8`）。 */
internal fun isVersionNameNewer(remote: String, current: String): Boolean {
    val r = parseVersionNumberParts(remote)
    val c = parseVersionNumberParts(current)
    for (i in r.indices) {
        if (r[i] != c[i]) return r[i] > c[i]
    }
    return versionSuffixOrdinal(remote) > versionSuffixOrdinal(current)
}
