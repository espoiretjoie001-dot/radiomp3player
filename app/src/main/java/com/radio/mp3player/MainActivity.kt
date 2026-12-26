
package com.radio.mp3player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    companion object {
        private const val FILE_REQUEST = 1001
        private const val FOLDER_REQUEST = 1002
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true
        webView.settings.mediaPlaybackRequiresUserGesture = false

        webView.addJavascriptInterface(FolderBridge(), "AndroidFolderPicker")

        webView.webViewClient = WebViewClient()

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }

                startActivityForResult(intent, FILE_REQUEST)
                return true
            }
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/www/index.html")
    }

    inner class FolderBridge {
        @JavascriptInterface
        fun pickFolder() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(intent, FOLDER_REQUEST)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == FILE_REQUEST) {
            val uris = if (resultCode == Activity.RESULT_OK && data != null) {
                val clip = data.clipData
                if (clip != null) {
                    Array(clip.itemCount) { clip.getItemAt(it).uri }
                } else {
                    data.data?.let { arrayOf(it) }
                }
            } else null

            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }

        if (requestCode == FOLDER_REQUEST &&
            resultCode == Activity.RESULT_OK &&
            data?.data != null
        ) {
            val treeUri = data.data!!

            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )

            val folder = DocumentFile.fromTreeUri(this, treeUri)

            val files = folder?.listFiles()
                ?.filter {
                    it.isFile && (
                        it.type?.startsWith("audio/") == true ||
                        it.name?.substringAfterLast(".", "")?.lowercase() in
                        listOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus")
                    )
                }
                ?: emptyList()

            val json = org.json.JSONArray()

            for (file in files) {
                val item = org.json.JSONObject()
                item.put("uri", file.uri.toString())
                item.put("name", file.name ?: "Audio")
                json.put(item)
            }

            val result = json.toString()
            webView.evaluateJavascript(
                "if(window.receiveAndroidFolderFiles) window.receiveAndroidFolderFiles($result);",
                null
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }
}
