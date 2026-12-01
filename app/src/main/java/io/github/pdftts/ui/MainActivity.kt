package io.github.pdftts.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import io.github.pdftts.ui.theme.PdfTtsTheme

/**
 * Single activity hosting two screens (reader, voices). With only two screens,
 * a saveable flag is simpler than pulling in a navigation library.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIncomingIntent(intent)

        setContent {
            PdfTtsTheme {
                var showVoices by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = showVoices) { showVoices = false }
                if (showVoices) {
                    VoicesScreen(viewModel = viewModel, onBack = { showVoices = false })
                } else {
                    ReaderScreen(viewModel = viewModel, onOpenVoices = { showVoices = true })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    /** "Open with" (ACTION_VIEW) and "Share" (ACTION_SEND) of a PDF from another app. */
    private fun handleIncomingIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) viewModel.openDocument(uri)
    }

    companion object {
        val needsNotificationPermission: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}
