package io.github.pdftts.tts

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** Install state of a voice pack, observed by the UI. */
sealed interface PackState {
    data object NotInstalled : PackState
    data class Downloading(val bytesDone: Long, val bytesTotal: Long) : PackState {
        val fraction: Float? get() = if (bytesTotal > 0) bytesDone.toFloat() / bytesTotal else null
    }
    data object Installing : PackState
    data object Installed : PackState
    data class Failed(val message: String) : PackState
}

/**
 * Downloads, imports, verifies and deletes voice packs.
 *
 * Packs live in `filesDir/voices/<pack-id>/`. A pack directory only appears
 * under that name once fully extracted (extract to a temp dir, then rename), so
 * a crash or cancel never leaves a half-installed voice that would fail to load.
 *
 * Downloads are resumable (HTTP Range), so a dropped connection on a large
 * pack continues where it stopped on the next attempt.
 */
class VoiceRepository(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val voicesDir = File(context.filesDir, "voices").apply { mkdirs() }
    private val downloadsDir = File(context.cacheDir, "voice-downloads").apply { mkdirs() }
    private val jobs = HashMap<String, Job>()

    private val _states = MutableStateFlow(scanInstalled())
    val states: StateFlow<Map<String, PackState>> = _states.asStateFlow()

    fun state(packId: String): PackState = _states.value[packId] ?: PackState.NotInstalled

    fun isInstalled(packId: String): Boolean = state(packId) == PackState.Installed

    /** Directory of an installed pack, or null. */
    fun installDir(packId: String): File? =
        File(voicesDir, packId).takeIf { isInstalled(packId) }

    /** All voices (pack + speaker) that are ready to use, in catalog order. */
    fun installedVoices(): List<VoiceRef> =
        VoiceCatalog.packs.filter { isInstalled(it.id) }
            .flatMap { pack -> pack.speakers.map { VoiceRef(pack.id, it.id) } }

    fun download(pack: VoicePack) {
        synchronized(jobs) {
            if (jobs[pack.id]?.isActive == true || isInstalled(pack.id)) return
            jobs[pack.id] = scope.launch(Dispatchers.IO) {
                try {
                    // Archive + extracted model (+ margin) must fit; fail early with a clear message.
                    val needed = pack.downloadSizeMb * 1024L * 1024L * 5 / 2
                    if (voicesDir.usableSpace < needed) {
                        throw IOException("Not enough storage: about ${needed / (1024 * 1024)} MB free space needed")
                    }
                    setState(pack.id, PackState.Downloading(0, pack.downloadSizeMb * 1024L * 1024L))
                    val archive = downloadArchive(pack)
                    setState(pack.id, PackState.Installing)
                    archive.inputStream().use { install(it, expectedPackId = pack.id) }
                    archive.delete()
                    setState(pack.id, PackState.Installed)
                } catch (e: CancellationException) {
                    setState(pack.id, PackState.NotInstalled) // partial download is kept for resuming
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Voice download failed: ${pack.id}", e)
                    // A complete-but-unusable archive must not be reused on retry (a partial one is resumed).
                    File(downloadsDir, "${pack.id}.tar.bz2").delete()
                    setState(pack.id, PackState.Failed(describe(e)))
                } finally {
                    synchronized(jobs) { jobs.remove(pack.id) }
                }
            }
        }
    }

    fun cancel(packId: String) {
        synchronized(jobs) { jobs[packId]?.cancel() }
    }

    /**
     * Installs a pack from a user-selected `.tar.bz2` (e.g. downloaded on a PC
     * and copied to the phone) — the fully offline installation route.
     *
     * @return the installed pack
     */
    suspend fun importArchive(uri: Uri): VoicePack = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open file")
        val packId = input.use { install(it, expectedPackId = null) }
        setState(packId, PackState.Installed)
        VoiceCatalog.pack(packId)!!
    }

    fun delete(packId: String) {
        cancel(packId)
        File(voicesDir, packId).deleteRecursively()
        File(downloadsDir, "$packId.tar.bz2.part").delete()
        setState(packId, PackState.NotInstalled)
    }

    // ---------------------------------------------------------------------

    private fun scanInstalled(): Map<String, PackState> =
        VoiceCatalog.packs.associate { pack ->
            val dir = File(voicesDir, pack.id)
            pack.id to if (VoiceArchiveExtractor.isCompleteInstall(dir, pack.engine)) {
                PackState.Installed
            } else {
                PackState.NotInstalled
            }
        }

    private fun setState(packId: String, state: PackState) =
        _states.update { it + (packId to state) }

    /** Extracts into a temp dir, validates, then atomically moves into place. Returns the pack id. */
    private suspend fun install(input: InputStream, expectedPackId: String?): String {
        val ctx = coroutineContext
        val tmp = File(voicesDir, ".tmp-${System.nanoTime()}")
        try {
            val packId = VoiceArchiveExtractor.extract(input, tmp) { ctx.ensureActive() }
            val pack = VoiceCatalog.pack(packId) ?: throw IOException(
                "\"$packId\" is not a supported voice pack. Supported: " +
                    VoiceCatalog.packs.joinToString { it.id },
            )
            if (expectedPackId != null && packId != expectedPackId) {
                throw IOException("Downloaded archive contains \"$packId\", expected \"$expectedPackId\"")
            }
            if (!VoiceArchiveExtractor.isCompleteInstall(tmp, pack.engine)) {
                throw IOException("Voice pack \"$packId\" is incomplete or corrupted")
            }
            val target = File(voicesDir, packId)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Could not move voice into place")
            return packId
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Streams the archive to cache, resuming a previous partial download if present. */
    private suspend fun downloadArchive(pack: VoicePack): File {
        val ctx = coroutineContext
        val part = File(downloadsDir, "${pack.id}.tar.bz2.part")
        val done = File(downloadsDir, "${pack.id}.tar.bz2")
        if (done.isFile) return done

        var redirects = 0
        var url = URL(pack.downloadUrl)
        while (true) {
            val existing = if (part.isFile) part.length() else 0L
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false // handled below so the Range header survives redirects
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            try {
                when (val code = conn.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        if (++redirects > 5) throw IOException("Too many redirects")
                        url = URL(url, conn.getHeaderField("Location"))
                        continue
                    }
                    416 -> { // range not satisfiable: the part file is already complete or stale
                        part.delete()
                        continue
                    }
                    200, 206 -> {
                        val append = code == 206
                        val offset = if (append) existing else 0L
                        val total = conn.contentLengthLong.let { if (it > 0) it + offset else -1L }
                        conn.inputStream.use { input ->
                            java.io.FileOutputStream(part, append).use { out ->
                                val buffer = ByteArray(1 shl 16)
                                var written = offset
                                var lastReport = 0L
                                while (true) {
                                    ctx.ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    written += n
                                    if (written - lastReport > 256 * 1024) {
                                        lastReport = written
                                        setState(pack.id, PackState.Downloading(written, total))
                                    }
                                }
                                if (total > 0 && written != total) throw IOException("Connection closed early")
                            }
                        }
                        if (!part.renameTo(done)) throw IOException("Could not save download")
                        return done
                    }
                    else -> throw IOException("Server returned HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "No internet connection"
        is java.net.SocketTimeoutException -> "Connection timed out — tap Download to resume"
        is IOException -> if (e.message?.contains("ENOSPC") == true) "Not enough storage space" else e.message ?: "Download failed"
        else -> e.message ?: e.javaClass.simpleName
    }

    private companion object {
        const val TAG = "VoiceRepository"
    }
}
