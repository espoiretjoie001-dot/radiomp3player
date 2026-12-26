
package com.radio.mp3player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.Base64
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

        webView = WebView(this)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true

        webView.addJavascriptInterface(
            FolderPickerBridge(),
            "AndroidFolderPicker"
        )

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
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
                        FOLDER_REQUEST
                    )
                } catch (e: Exception) {
                    sendFolderResult(JSONArray().toString())
                }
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
            val results =
                if (resultCode == Activity.RESULT_OK && data != null) {
                    val clip = data.clipData

                    if (clip != null) {
                        Array(clip.itemCount) { i ->
                            clip.getItemAt(i).uri
                        }
                    } else {
                        data.data?.let { arrayOf(it) }
                    }
                } else {
                    null
                }

            pendingFileCallback?.onReceiveValue(results)
            pendingFileCallback = null
        }

        if (requestCode == FOLDER_REQUEST) {

            if (resultCode != Activity.RESULT_OK || data?.data == null) {
                sendFolderResult(JSONArray().toString())
                return
            }

            val treeUri = data.data!!

            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }

            Thread {
                val files = JSONArray()

                try {
                    val rootId =
                        DocumentsContract.getTreeDocumentId(treeUri)

                    val rootUri =
                        DocumentsContract.buildDocumentUriUsingTree(
                            treeUri,
                            rootId
                        )

                    readFolder(
                        treeUri,
                        rootUri,
                        files,
                        mutableSetOf()
                    )

                } catch (_: Exception) {
                }

                runOnUiThread {
                    sendFolderResult(files.toString())
                }
            }.start()
        }
    }

    private fun readFolder(
        treeUri: Uri,
        folderUri: Uri,
        output: JSONArray,
        visited: MutableSet<String>
    ) {
        val parentId = DocumentsContract.getDocumentId(folderUri)

        if (!visited.add(parentId)) return

        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                parentId
            )

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        val cursor: Cursor? = contentResolver.query(
            childrenUri,
            projection,
            null,
            null,
            null
        )

        cursor?.use { c ->

            val idColumn = c.getColumnIndex(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID
            )

            val nameColumn = c.getColumnIndex(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )

            val mimeColumn = c.getColumnIndex(
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )

            val dateColumn = c.getColumnIndex(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )

            while (c.moveToNext()) {

                val id = c.getString(idColumn)
                val name = c.getString(nameColumn)

                if (name != null) {

                    val mime = c.getString(mimeColumn) ?: ""

                    val modified =
                        if (dateColumn >= 0 && !c.isNull(dateColumn)) {
                            c.getLong(dateColumn)
                        } else {
                            System.currentTimeMillis()
                        }

                    if (mime ==
                        DocumentsContract.Document.MIME_TYPE_DIR
                    ) {

                        val childUri =
                            DocumentsContract.buildDocumentUriUsingTree(
                                treeUri,
                                id
                            )

                        readFolder(
                            treeUri,
                            childUri,
                            output,
                            visited
                        )

                    } else if (isAudioFile(name, mime)) {

                        val fileUri =
                            DocumentsContract.buildDocumentUriUsingTree(
                                treeUri,
                                id
                            )

                        try {
                            val stream =
                                contentResolver.openInputStream(fileUri)

                            if (stream != null) {

                                val bytes = stream.use { input ->
                                    input.readBytes()
                                }

                                val encoded = Base64.encodeToString(
                                    bytes,
                                    Base64.NO_WRAP
                                )

                                val item = JSONObject().apply {
                                    put("name", name)
                                    put("type", audioMime(name, mime))
                                    put("lastModified", modified)
                                    put("data", encoded)
                                }

                                output.put(item)
                            }

                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    private fun isAudioFile(
        name: String,
        mime: String
    ): Boolean {

        val ext = name.substringAfterLast('.', "").lowercase()

        return mime.startsWith("audio/") ||
            ext in setOf(
                "mp3", "m4a", "aac", "wav",
                "ogg", "flac", "opus", "wma"
            )
    }

    private fun audioMime(
        name: String,
        original: String
    ): String {

        if (original.startsWith("audio/")) return original

        return when (
            name.substringAfterLast('.', "").lowercase()
        ) {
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

    private fun sendFolderResult(json: String) {
        webView.evaluateJavascript(
            "window.onAndroidFolderFiles(${JSONObject.quote(json)})",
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
        private const val FILE_REQUEST = 1001
        private const val FOLDER_REQUEST = 1002
    }
}
