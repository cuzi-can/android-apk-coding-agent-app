package dev.pocketagent

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.*
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Runs a web app Claude made. Pages are served from a private https address instead of file://,
 * so scripts, fetch() and localStorage work, and pages can only read files in their own folder.
 */
class PreviewActivity : ComponentActivity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The bars sit on our dark window background, so they always need light icons.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        val file = File(intent.getStringExtra(EXTRA_PATH) ?: return finish())
        if (!file.isFile) {
            Toast.makeText(this, "${file.name} is no longer there", Toast.LENGTH_LONG).show()
            return finish()
        }
        title = file.nameWithoutExtension
        val root = file.parentFile!!.canonicalFile
        // One origin per folder, so apps don't share saved data.
        val host = "app-${root.path.hashCode().toUInt().toString(16)}.pocketagent.invalid"
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.url.host == host) serve(root, request.url.path.orEmpty()) else null

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == host) return false
                if (request.url.scheme in setOf("http", "https", "mailto", "tel")) runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Toast.makeText(this@PreviewActivity, "Script error, line ${m.lineNumber()}: ${m.message()}", Toast.LENGTH_LONG).show()
                }
                return true
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            (v.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let {
                it.setMargins(bars.left, bars.top, bars.right, bars.bottom)
                v.layoutParams = it
            }
            WindowInsetsCompat.CONSUMED
        }
        setContentView(web)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = if (web.canGoBack()) web.goBack() else finish()
        })
        web.loadUrl("https://$host/${Uri.encode(file.name)}")
    }

    private fun serve(root: File, path: String): WebResourceResponse {
        val target = File(root, path).canonicalFile
        val file = if (target.isDirectory) File(target, "index.html") else target
        if (!file.isInside(root) || !file.isFile) {
            return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
        val ext = file.extension.lowercase()
        val type = MIME[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val charset = if (type.startsWith("text/") || type == "application/json" || type == "image/svg+xml") "utf-8" else null
        return WebResourceResponse(type, charset, 200, "OK", mapOf("Cache-Control" to "no-store"), file.inputStream())
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private val MIME = mapOf("html" to "text/html", "htm" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
            "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml", "wasm" to "application/wasm")

        fun isWebPage(path: String) = path.substringAfterLast('.').lowercase() in setOf("html", "htm")

        private fun intent(context: Context, path: String) = Intent(context, PreviewActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(Uri.parse("pocketagent:" + Uri.encode(path))).putExtra(EXTRA_PATH, path)

        /** Web pages open here; anything else goes to whichever app handles it. */
        fun open(context: Context, path: String) {
            if (isWebPage(path)) return context.startActivity(intent(context, path))
            try {
                val file = File(path)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "text/plain"
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: Exception) {
                Toast.makeText(context, "No app on this phone can open ${path.substringAfterLast('/')}", Toast.LENGTH_LONG).show()
            }
        }

        fun pin(context: Context, path: String) {
            val file = File(path)
            val name = (if (file.nameWithoutExtension == "index") file.parentFile?.name else file.nameWithoutExtension)
                .orEmpty().replace('-', ' ').replace('_', ' ').trim().replaceFirstChar { it.uppercase() }.ifEmpty { "App" }
            val shortcut = ShortcutInfoCompat.Builder(context, path).setShortLabel(name)
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher)).setIntent(intent(context, path)).build()
            if (!ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)) {
                Toast.makeText(context, "Your home screen doesn't support shortcuts", Toast.LENGTH_LONG).show()
            }
        }
    }
}
