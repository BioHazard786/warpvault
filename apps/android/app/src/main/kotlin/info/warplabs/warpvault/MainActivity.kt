package info.warplabs.warpvault

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import info.warplabs.warpvault.ui.WarpApp
import info.warplabs.warpvault.ui.theme.WarpTheme
import info.warplabs.warpvault.ui.theme.isDark
import info.warplabs.warpvault.vault.readSized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class MainActivity : ComponentActivity(), Platform {
    private val app get() = application as WarpApplication
    private val controller get() = app.controller

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::addFile) }
    private val fileSaver = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let(::write) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings = controller.settings
            val dark = settings.theme.isDark()
            // Bar icons follow the app's theme, not the system's: a Light app on a dark system needs dark icons.
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            WarpTheme(settings.theme, settings.dynamicColor) {
                // Surface sets the content color; without it text defaults to black in dark mode.
                Surface(color = MaterialTheme.colorScheme.surface) { WarpApp(controller, this) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A tapped share link opens it; the share sheet fills the Create tab. */
    private fun handle(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { controller.openLink(it.toString()) }
            Intent.ACTION_SEND -> {
                val stream = streamExtra(intent)
                if (stream != null) addFile(stream)
                else intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { controller.shareText(it.toString()) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun addFile(uri: Uri) {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { describe(uri) }
            if (file != null) controller.shareFile(file) else toast(R.string.share_unreadable)
        }
    }

    private fun describe(uri: Uri): PickedFile? = try {
        // another app chooses this URI: a file: one, or one of our own providers, could point at our history
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfter('@').startsWith(packageName)) null
        else {
            var name: String? = null
            var size = -1L
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            AndroidFile(
                applicationContext.contentResolver, uri,
                (name ?: uri.lastPathSegment ?: "file").replace(Regex("[\\\\/\u0000]"), "_"),
                contentResolver.getType(uri) ?: "application/octet-stream", size,
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun write(uri: Uri) {
        val secret = controller.session?.secret
        val context = applicationContext
        app.scope.launch {
            val saved = secret != null && withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { secret.writeTo(it) } }.isSuccess
            }
            Toast.makeText(context, if (saved) R.string.saved else R.string.save_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    // ---- Platform ----

    override fun pickFile() = filePicker.launch(arrayOf("*/*"))

    override fun save(suggestedName: String) = fileSaver.launch(suggestedName)

    override fun scanCode() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { it.rawValue?.let(controller::openLink) }
            .addOnFailureListener {
                // backing out of the scanner arrives here as a failure, not a cancel
                if ((it as? MlKitException)?.errorCode != MlKitException.CODE_SCANNER_CANCELLED) toast(R.string.scan_unavailable)
            }
    }

    override fun copy(text: String) {
        val clip = ClipData.newPlainText("Warpvault", text)
        if (Build.VERSION.SDK_INT >= 33) clip.description.extras =
            PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        try {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33) toast(R.string.copied)
        } catch (_: RuntimeException) { // TransactionTooLargeException, for very large secrets
            toast(R.string.copy_too_large)
        }
    }

    override fun paste(): String? =
        getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    override fun share(text: String) =
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

private class AndroidFile(
    private val resolver: ContentResolver,
    private val uri: Uri,
    override val name: String,
    override val mime: String,
    override val size: Long,
) : PickedFile {
    override fun read(limit: Long, headroom: Int): ByteArray {
        val tooBig = IOException("Too big: the limit is ${limit / 1024 / 1024} MB including encryption overhead.")
        if (size > limit) throw tooBig
        val input = resolver.openInputStream(uri) ?: throw IOException("Couldn't read $name")
        return input.use { it.readSized(size, limit, headroom) } ?: throw tooBig // the provider's size can be missing or wrong
    }
}
