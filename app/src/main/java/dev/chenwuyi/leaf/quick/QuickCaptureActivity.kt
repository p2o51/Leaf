package dev.chenwuyi.leaf.quick

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.chenwuyi.leaf.LeafApplication
import dev.chenwuyi.leaf.data.voice.VoiceRecognizers
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.ui.capture.Capture
import dev.chenwuyi.leaf.ui.capture.CaptureHold
import dev.chenwuyi.leaf.ui.capture.CaptureSheet
import dev.chenwuyi.leaf.ui.capture.VoiceSession
import dev.chenwuyi.leaf.ui.capture.captureFrom
import dev.chenwuyi.leaf.ui.capture.photoLostMessage
import dev.chenwuyi.leaf.ui.capture.saved
import dev.chenwuyi.leaf.ui.theme.LeafMotion
import dev.chenwuyi.leaf.AppTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * The capture sheet on its own, over whatever was on screen: opened from the tile, the launcher
 * shortcuts, the widget, sharing and selected text. It saves to the wall and goes away; Leaf itself
 * does not open.
 */
class QuickCaptureActivity : ComponentActivity() {
    private val container by lazy { (application as LeafApplication).container }
    private val hold = CaptureHold { text, color, photo -> save(text, color, photo) }

    /** Every save so far: a shared photo can only be read while this activity holds the grant to it. */
    private val saves = mutableListOf<Job>()

    private fun save(text: String, color: NotionColor, photo: Picture?) {
        saves += container.scope.launch {
            val saved = container.repository.addScribble(text, color, photo)
            if (photo != null && saved?.photo == null) {
                hold.photoLost()
                // Too late for the sheet to say it: it is closing, or already holds something else.
                Toast.makeText(applicationContext, photoLostMessage(saved), Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A rotation brings back what the sheet held, which can be more than the last intent alone.
        val first = (savedInstanceState?.getString(HeldKey)?.let(::captureFrom) ?: QuickIntents.capture(intent)) ?: return finish()
        hold.open(first)
        setContent {
            AppTheme(container.appearance) {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val voice = remember { VoiceSession(VoiceRecognizers.forScribbles(context), scope) }
                val capture = hold.capture
                var finished by remember { mutableStateOf(false) }
                DisposableEffect(Unit) { onDispose { voice.cancel() } }
                LaunchedEffect(capture) {
                    if (capture != Capture.Voice) voice.cancel()
                    if (capture == null) {
                        // The copies of shared photos finish before the activity does. A save first shows the
                        // sheet's tick; then the slide-out plays.
                        saves.toList().joinAll()
                        delay(if (finished) LeafMotion.SheetFinishMillis + SlideOutMillis else SlideOutMillis)
                        finish()
                    }
                }
                BackHandler(capture != null, hold::close)
                CaptureSheet(
                    capture,
                    voice,
                    onDismiss = hold::close,
                    onSave = { text, color, photo ->
                        // The sheet's own tick says 记下了, so there is no toast.
                        save(text, color, photo)
                        finished = true
                        hold.close()
                    },
                    hint = if (hold.keptPhoto) KeptPhotoHint else null,
                    onDraft = hold::drafted,
                    canRead = container.repository::canRead,
                    onUnreadable = hold::cannotRead,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        QuickIntents.capture(intent)?.let {
            setIntent(intent)
            // Over an unsaved scribble the new words are added to it, and a photo that has to give way is
            // saved first; nothing is thrown away.
            hold.arrive(it)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(HeldKey, hold.capture.saved())
    }

    override fun finish() {
        super.finish()
        // The sheet already slid away; the window itself should not animate again.
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}

private const val SlideOutMillis = 260L
private const val HeldKey = "capture"
private const val KeptPhotoHint = "上一张照片已经记下了"
