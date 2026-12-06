package app.carnetduo

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import app.carnetduo.data.Store
import app.carnetduo.ui.LibraryScreen
import app.carnetduo.ui.WorkspaceScreen

val InkBlue = Color(0xFF23304A)
val Accent = Color(0xFFE0703A)
val Sand = Color(0xFFECEAE4)

class MainActivity : ComponentActivity() {
    private var incomingPdf by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (Prefs.isBoox) runCatching {
            if (Build.VERSION.SDK_INT >= 30) org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("")
            com.onyx.android.sdk.rx.RxManager.Builder.initAppContext(applicationContext)
        }
        val store = Store(this)
        incomingPdf = pdfFrom(intent)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = InkBlue, secondary = Accent, background = if (Prefs.eInk) Color.White else Sand, surface = Color.White)) {
                var openId by rememberSaveable { mutableStateOf<String?>(null) }
                val id = openId
                if (id == null) {
                    LibraryScreen(
                        store = store,
                        incomingPdf = incomingPdf,
                        onIncomingHandled = { incomingPdf = null },
                        onOpen = { openId = it },
                    )
                } else {
                    WorkspaceScreen(store = store, id = id, onBack = { openId = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pdfFrom(intent)?.let { incomingPdf = it }
    }

    private fun pdfFrom(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }
}
