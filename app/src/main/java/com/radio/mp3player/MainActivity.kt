package com.radio.mp3player
import androidx.documentfile.provider.DocumentFile
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.allowUniversalAccessFromFileURLs = true
            // مهم عشان يشغل content://
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(FolderPickerBridge(), "AndroidFolderPicker")
        webView.webViewClient = WebViewClient()

        webView.webChromeClient = object : WebChromeClient() {
            // لاختيار ملفات متعددة - شغال عندك أصلاً
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }

                return try {
                    startActivityForResult(intent, FILE_REQUEST)
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "File chooser failed", e)
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                    false
                }
            }
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/www/index.html")
    }

    // للتواصل من الجافاسكريبت
    inner class FolderPickerBridge {
        @JavascriptInterface
        fun chooseFolder() {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        )
                    }
                    startActivityForResult(intent, FOLDER_REQUEST)
                } catch (e: Exception) {
                    Log.e(TAG, "Folder picker failed", e)
                    sendFolderResult(JSONArray().toString(), "فشل فتح نافذة اختيار المجلد")
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        when (requestCode) {
            FILE_REQUEST -> handleFileResult(resultCode, data)
            FOLDER_REQUEST -> handleFolderResult(resultCode, data)
        }
    }

    private fun handleFileResult(resultCode: Int, data: Intent?) {
        val results = if (resultCode == Activity.RESULT_OK && data != null) {
            data.clipData?.let { clip ->
                Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
            } ?: data.data?.let { arrayOf(it) }
        } else null

        pendingFileCallback?.onReceiveValue(results)
        pendingFileCallback = null
    }

    private fun handleFolderResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            sendFolderResult(JSONArray().toString(), "لم يتم اختيار مجلد")
            return
        }

        val treeUri = data.data!!
        Log.d(TAG, "Selected folder: $treeUri")

        // 1. احفظ الصلاحية بشكل دائم
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(treeUri, flags)
            Log.d(TAG, "Persistable permission granted")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist permission, continuing anyway: $e")
        }

        // 2. اقرأ الملفات في Thread منفصل عشان ما يجمد الواجهة
        Thread {
            val result = readFolderRecursive(treeUri)
            val errorMsg = if (result.length() == 0) "لا توجد ملفات صوتية في هذا المجلد" else null

            runOnUiThread {
                sendFolderResult(result.toString(), errorMsg)
            }
        }.start()
    }

    // الدالة الجديدة: تستخدم DocumentFile بدل DocumentsContract
    private fun readFolderRecursive(treeUri: Uri): JSONArray {
        val output = JSONArray()
        val visitedUris = mutableSetOf<Uri>()
        readFolderContents(treeUri, output, visitedUris, 0)
        Log.d(TAG, "Total audio files found: ${output.length()}")
        return output
    }

    private fun readFolderContents(
        treeUri: Uri,
        output: JSONArray,
        visitedUris: MutableSet<Uri>,
        depth: Int
    ) {
        // منع التكرار اللانهائي لو في رابط دائري
        if (!visitedUris.add(treeUri) || depth > 5) return

        try {
            val documentFile = DocumentFile.fromTreeUri(this, treeUri)
            if (documentFile == null || !documentFile.isDirectory) {
                Log.w(TAG, "Invalid directory: $treeUri")
                return
            }

            val files = documentFile.listFiles()
            Log.d(TAG, "Scanning ${documentFile.name}: ${files.size} items")

            for (file in files) {
                try {
                    when {
                        file.isDirectory -> {
                            // ادخل المجلدات الفرعية
                            readFolderContents(file.uri, output, visitedUris, depth + 1)
                        }
                        file.isFile && isAudioFile(file.name, file.type) -> {
                            val item = JSONObject().apply {
                                put("name", file.name)
                                put("type", file.type ?: "audio/*")
                                put("lastModified", file.lastModified())
                                put("size", file.length())
                                put("uri", file.uri.toString())
                            }
                            output.put(item)
                            Log.d(TAG, "Found audio: ${file.name}")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error reading file: ${file.name}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading folder: $treeUri", e)
        }
    }

    private fun isAudioFile(name: String?, mime: String?): Boolean {
        if (name == null) return false
        val ext = name.substringAfterLast('.', "").lowercase()
        return mime?.startsWith("audio/") == true || ext in AUDIO_EXTENSIONS
    }

    private fun sendFolderResult(json: String, error: String? = null) {
        val escapedJson = JSONObject.quote(json)
        val escapedError = if (error != null) JSONObject.quote(error) else "null"
        val js = "window.onAndroidFolderFiles($escapedJson, $escapedError)"
        Log.d(TAG, "Sending to JS: ${json.length} chars")
        webView.evaluateJavascript(js, null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    companion object {
        private const val TAG = "RadioMP3Player"
        private const val FILE_REQUEST = 1001
        private const val FOLDER_REQUEST = 1002
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "wma", "aiff", "amr")
    }
}
