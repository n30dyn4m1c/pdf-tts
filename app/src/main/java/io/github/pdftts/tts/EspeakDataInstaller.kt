package io.github.pdftts.tts

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Unpacks the English subset of espeak-ng's data files from the APK assets to
 * internal storage (espeak-ng needs real file paths, not assets).
 *
 * Only ~1 MB is needed for English: phoneme tables, intonation rules, the
 * English dictionary and the West-Germanic language definitions. The install is
 * atomic (temp dir + rename) and versioned, so an interrupted first launch or an
 * app upgrade with newer data never leaves a half-written directory behind.
 */
object EspeakDataInstaller {

    /** Bump when the piper-phonemize AAR (and thus its espeak-ng data) changes. */
    private const val DATA_VERSION = "piper-phonemize-1.6.1/en-1"

    private const val ASSET_ROOT = "espeak-ng-data"
    private val CORE_FILES = listOf("phontab", "phonindex", "phondata", "intonations")
    private const val LANG_DIR = "lang/gmw"

    /** Stored without its original name so the `!*_dict` asset filter keeps it (see app/build.gradle.kts). */
    private const val EN_DICT_ASSET = "espeak-ng-data-en/en_dict.bin"

    /** @return the directory to pass to the phonemizer. */
    @Synchronized
    fun ensureInstalled(context: Context): File {
        val base = File(context.noBackupFilesDir, "espeak")
        val dataDir = File(base, ASSET_ROOT)
        val marker = File(base, "version")
        if (dataDir.isDirectory && marker.isFile && marker.readText() == DATA_VERSION) return dataDir

        val tmpBase = File(context.noBackupFilesDir, "espeak.tmp")
        tmpBase.deleteRecursively()
        val tmpData = File(tmpBase, ASSET_ROOT)
        tmpData.mkdirs()

        val assets = context.assets
        for (name in CORE_FILES) copyAsset(context, "$ASSET_ROOT/$name", File(tmpData, name))
        copyAsset(context, EN_DICT_ASSET, File(tmpData, "en_dict"))
        val langFiles = assets.list("$ASSET_ROOT/$LANG_DIR").orEmpty()
        if (langFiles.isEmpty()) throw IOException("espeak-ng language files missing from APK")
        for (name in langFiles) copyAsset(context, "$ASSET_ROOT/$LANG_DIR/$name", File(tmpData, "$LANG_DIR/$name"))
        File(tmpBase, "version").writeText(DATA_VERSION)

        base.deleteRecursively()
        if (!tmpBase.renameTo(base)) throw IOException("Could not install espeak-ng data")
        return dataDir
    }

    private fun copyAsset(context: Context, assetPath: String, target: File) {
        target.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input -> target.outputStream().use { input.copyTo(it) } }
    }
}
