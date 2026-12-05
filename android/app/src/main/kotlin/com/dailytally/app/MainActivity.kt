package com.dailytally.app

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Hosts the Daily Tally web app (bundled in assets/) in a full-screen WebView.
 * Food data lives in the WebView's localStorage; Samsung Health data is read
 * through Health Connect and handed to the page via the AndroidBridge.
 */
class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private val health by lazy { HealthBridge(this) }

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraUri: Uri? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        var result: Array<Uri>? = null
        if (res.resultCode == RESULT_OK) {
            val picked = res.data?.data
            result = when {
                picked != null -> arrayOf(picked)             // chosen from gallery
                cameraUri != null -> arrayOf(cameraUri!!)     // photo just taken
                else -> null
            }
        }
        cameraUri = null
        fileCallback?.onReceiveValue(result)
        fileCallback = null
    }

    private var permissionResult: CompletableDeferred<Set<String>>? = null
    private val requestHealthPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            permissionResult?.complete(granted)
            permissionResult = null
        }

    suspend fun askHealthPermissions(permissions: Set<String>): Set<String> {
        val result = CompletableDeferred<Set<String>>()
        permissionResult = result
        requestHealthPermissions.launch(permissions)
        return result.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.statusBarColor = 0xFF121417.toInt()
        @Suppress("DEPRECATION")
        window.navigationBarColor = 0xFF121417.toInt()

        web = WebView(this)
        web.setBackgroundColor(0xFF121417.toInt())
        setContentView(web)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true

        // Serve bundled assets from a stable https origin so localStorage persists.
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
        }

        // Enables alert/confirm dialogs and the photo / backup file pickers.
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val wantsImage = params.acceptTypes?.firstOrNull()?.startsWith("image") == true
                val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (wantsImage) "image/*" else "*/*"
                }
                val chooser = Intent.createChooser(pick, if (wantsImage) "Meal photo" else "Choose file")
                if (wantsImage) {
                    // The camera app writes the shot into our cache via a FileProvider,
                    // so this app needs no camera permission of its own.
                    try {
                        val dir = File(cacheDir, "photos").apply { mkdirs() }
                        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", File(dir, "meal.jpg"))
                        cameraUri = uri
                        val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                            putExtra(MediaStore.EXTRA_OUTPUT, uri)
                            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cam))
                    } catch (e: Exception) {
                        cameraUri = null
                    }
                }
                pickFile.launch(chooser)
                return true
            }
        }

        web.addJavascriptInterface(Bridge(), "AndroidBridge")

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private inner class Bridge {
        /** Saves a backup file to Downloads (a WebView can't download blobs itself). */
        @JavascriptInterface
        fun saveBackup(fileName: String, json: String) {
            runOnUiThread {
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                            put(MediaStore.Downloads.MIME_TYPE, "application/json")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                        contentResolver.openOutputStream(uri)!!.use { it.write(json.toByteArray()) }
                        Toast.makeText(this@MainActivity, "Backup saved to Downloads", Toast.LENGTH_LONG).show()
                    } else {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, fileName)
                            putExtra(Intent.EXTRA_TEXT, json)
                        }
                        startActivity(Intent.createChooser(share, "Save backup"))
                    }
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Couldn't save backup: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        /**
         * Async Health Connect call. The answer comes back through
         * window.__healthResult(callId, ok, jsonString).
         */
        @JavascriptInterface
        fun health(callId: String, action: String, argsJson: String) {
            lifecycleScope.launch {
                val (ok, payload) = try {
                    true to health.handle(action, JSONObject(argsJson.ifBlank { "{}" }))
                } catch (e: Exception) {
                    false to JSONObject().put("error", e.message ?: e.toString()).toString()
                }
                val js = "window.__healthResult(${JSONObject.quote(callId)}, $ok, ${JSONObject.quote(payload)})"
                web.evaluateJavascript(js, null)
            }
        }
    }
}
