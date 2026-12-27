package com.radio.mp3player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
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
        }

        webView.addJavascriptInterface(FolderPickerBridge(), "AndroidFolderPicker")
        webView.webViewClient = WebViewClient()

        webView.webChromeClient = object : WebChromeClient() {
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
                    sendFolderResult(JSONArray().toString(), "Failed to open folder picker")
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
            sendFolderResult(JSONArray().toString(), "No folder selected")
            return
        }

        val treeUri = data.data!!

        // مهم جداً: احفظ الصلاحية بشكل دائم
        try {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist permission: $e")
            // نكمل عادي، الصلاحية المؤقتة تكفي للجلسة الحالية
        }

        Thread {
            val files = JSONArray()
            var errorMsg: String? = null

            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
                val count = readFolder(treeUri, rootUri, files, mutableSetOf())
                
                if (count == 0) {
                    errorMsg = "No audio files found in this folder"
                }

            } catch (e: Exception) {
                Log.e(TAG, "Error reading folder", e)
                errorMsg = "Error: ${e.localizedMessage}"
            }

            runOnUiThread {
                sendFolderResult(files.toString(), errorMsg)
            }
        }.start()
    }

    private fun readFolder(
        treeUri: Uri,
        folderUri: Uri,
        output: JSONArray,
        visited: MutableSet<String>
    ): Int {
        val parentId = DocumentsContract.getDocumentId(folderUri)
        if (!visited.add(parentId)) return 0

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )

        var fileCount = 0

        contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            val idColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val dateColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val sizeColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

            while (c.moveToNext()) {
                try {
                    val id = c.getString(idColumn)
                    val name = c.getString(nameColumn) ?: continue
                    val mime = c.getString(mimeColumn) ?: ""

                    val modified = if (dateColumn >= 0 && !c.isNull(dateColumn)) {
                        c.getLong(dateColumn)
                    } else System.currentTimeMillis()

                    val size = if (sizeColumn >= 0 && !c.isNull(sizeColumn)) {
                        c.getLong(sizeColumn)
                    } else 0L

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        fileCount += readFolder(treeUri, childUri, output, visited)
                    } else if (isAudioFile(name, mime)) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        
                        // نرسل الـ Uri فقط - بدون قراءة المحتوى
                        val item = JSONObject().apply {
                            put("name", name)
                            put("type", audioMime(name, mime))
                            put("lastModified", modified)
                            put("size", size)
                            put("uri", fileUri.toString())
                        }
                        output.put(item)
                        fileCount++
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping file due to error: $e")
                }
            }
        }
        return fileCount
    }

    private fun isAudioFile(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS
    }

    private fun audioMime(name: String, original: String): String {
        if (original.startsWith("audio/")) return original
        return when (name.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wma" -> "audio/x-ms-wma"
            else -> "audio/*"
        }
    }

    private fun sendFolderResult(json: String, error: String? = null) {
        val escapedJson = JSONObject.quote(json)
        val escapedError = if (error != null) JSONObject.quote(error) else "null"
        webView.evaluateJavascript(
            "window.onAndroidFolderFiles($escapedJson, $escapedError)",
            null
        )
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
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "wma")
    }
}
