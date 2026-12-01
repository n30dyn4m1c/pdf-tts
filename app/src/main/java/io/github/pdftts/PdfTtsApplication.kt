package io.github.pdftts

import android.app.Application
import android.content.ComponentCallbacks2
import io.github.pdftts.data.DocumentRepository
import io.github.pdftts.data.Settings
import io.github.pdftts.pdf.PdfTextExtractor
import io.github.pdftts.playback.ReaderPlayer
import io.github.pdftts.tts.VoiceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency injection: one instance of each long-lived component for
 * the whole process. Small enough that a DI framework would add more than it saves.
 */
class AppContainer(app: Application) {
    /** Process-wide scope on the main thread; components switch dispatchers internally. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = Settings(app)
    val voices = VoiceRepository(app, scope)
    val player = ReaderPlayer(app, voices, settings, scope)
    val documents = DocumentRepository(PdfTextExtractor(app), player, settings, scope)
}

class PdfTtsApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    @Suppress("DEPRECATION") // still delivered on all API levels; there's no replacement for "UI hidden"
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // A loaded voice model holds 100+ MB of native memory; free it when the
        // app is in the background and not reading.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) container.player.releaseEngineIfIdle()
    }
}
