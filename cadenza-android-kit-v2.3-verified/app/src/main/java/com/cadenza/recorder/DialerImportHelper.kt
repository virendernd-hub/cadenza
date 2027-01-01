package com.cadenza.recorder

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File

/**
 * 100% free, zero-API-key importer for built-in phone dialer call recordings.
 * Supports:
 * 1) Direct "Share -> Cadenza" from ODialer (bypasses Android 13-15 Scoped Storage locks).
 * 2) User-selected SAF folder picker.
 * 3) Standard OEM call recording directories.
 */
object DialerImportHelper {
    private const val PREFS_IMPORT = "cadenza_import_prefs"
    private const val KEY_TREE_URI = "dialer_folder_tree_uri"
    private const val KEY_IMPORTED_IDS = "imported_file_keys"

    private val AUDIO_EXTS = setOf("m4a", "mp3", "amr", "wav", "3gp", "aac", "ogg", "opus", "awb")

    private val OEM_RELATIVE_FOLDERS = listOf(
        "Recordings/Call",
        "Recordings/Call Recordings",
        "Recordings/CallRecordings",
        "Music/Recordings/Call Recordings",
        "Music/Recordings/Call",
        "MIUI/sound_recorder/call_rec",
        "Record/Call",
        "Sounds/CallRecord",
        "Sounds/Call",
        "CallRecordings",
        "Call",
        "PhoneRecord"
    )

    fun saveFolderTreeUri(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS_IMPORT, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TREE_URI, uri.toString())
            .apply()
    }

    fun getSavedFolderTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_IMPORT, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null) ?: return null
        return try {
            Uri.parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun getRecordingsDir(context: Context): File {
        return File(
            context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
            "CadenzaRecordings"
        ).apply { mkdirs() }
    }

    /**
     * Imports a single audio file shared directly via Android's Share menu
     * (for example: ODialer -> Call History -> Share -> Cadenza).
     */
    fun importFromSharedUri(context: Context, uri: Uri): File? {
        val destDir = getRecordingsDir(context)
        var displayName = "shared_call_${System.currentTimeMillis()}.m4a"
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val candidate = c.getString(idx)
                        if (!candidate.isNullOrBlank()) {
                            displayName = candidate
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val mime = try {
            context.contentResolver.getType(uri) ?: ""
        } catch (_: Exception) {
            ""
        }
        val extFromName = displayName.substringAfterLast('.', "").lowercase()
        val ext = when {
            extFromName in AUDIO_EXTS -> extFromName
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("wav") -> "wav"
            mime.contains("ogg") -> "ogg"
            mime.contains("amr") -> "amr"
            mime.contains("3gpp") -> "3gp"
            else -> "m4a"
        }

        val safeName = buildSafeName(displayName, ext)
        val dest = uniqueDestFile(destDir, safeName)

        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            if (dest.length() < 512L) {
                dest.delete()
                null
            } else {
                dest
            }
        } catch (_: Exception) {
            dest.delete()
            null
        }
    }

    fun importNewRecordings(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_IMPORT, Context.MODE_PRIVATE)
        val importedKeys = prefs.getStringSet(KEY_IMPORTED_IDS, emptySet())?.toMutableSet()
            ?: mutableSetOf()
        val destDir = getRecordingsDir(context)
        var addedCount = 0

        val treeUri = getSavedFolderTreeUri(context)
        if (treeUri != null) {
            addedCount += importFromTreeUri(context, treeUri, destDir, importedKeys)
        }

        try {
            @Suppress("DEPRECATION")
            val extRoot = Environment.getExternalStorageDirectory()
            if (extRoot != null && extRoot.exists()) {
                for (rel in OEM_RELATIVE_FOLDERS) {
                    val folder = File(extRoot, rel)
                    if (!folder.exists() || !folder.isDirectory) continue
                    val children = folder.listFiles() ?: continue
                    for (file in children) {
                        if (!file.isFile || file.length() < 1024L) continue
                        val ext = file.extension.lowercase()
                        if (ext !in AUDIO_EXTS) continue

                        val key = "fs:${file.name}:${file.length()}"
                        if (key in importedKeys) continue

                        val safeName = buildSafeName(file.name, ext)
                        val dest = uniqueDestFile(destDir, safeName)
                        try {
                            file.inputStream().use { input ->
                                dest.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                            dest.setLastModified(file.lastModified())
                            importedKeys.add(key)
                            addedCount++
                        } catch (_: Exception) {
                            dest.delete()
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        if (addedCount > 0) {
            prefs.edit().putStringSet(KEY_IMPORTED_IDS, importedKeys).apply()
        }
        return addedCount
    }

    private fun importFromTreeUri(
        context: Context,
        treeUri: Uri,
        destDir: File,
        importedKeys: MutableSet<String>
    ): Int {
        var added = 0
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )

            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val timeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

                while (cursor.moveToNext()) {
                    val childId = if (idCol >= 0) cursor.getString(idCol) else continue
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    val modified = if (timeCol >= 0) cursor.getLong(timeCol) else System.currentTimeMillis()
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    val isAudio = ext in AUDIO_EXTS || mime.startsWith("audio/")
                    if (!isAudio || size < 1024L) continue

                    val key = "saf:$displayName:$size"
                    if (key in importedKeys) continue

                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val safeName = buildSafeName(
                        if (displayName.isNotBlank()) displayName else "call_${modified}.m4a",
                        if (ext.isNotBlank()) ext else "m4a"
                    )
                    val dest = uniqueDestFile(destDir, safeName)

                    try {
                        context.contentResolver.openInputStream(childUri)?.use { input ->
                            dest.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        } ?: continue
                        if (modified > 0L) dest.setLastModified(modified)
                        importedKeys.add(key)
                        added++
                    } catch (_: Exception) {
                        dest.delete()
                    }
                }
            }
        } catch (_: Exception) {
        }
        return added
    }

    private fun buildSafeName(raw: String, ext: String): String {
        val base = raw.substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .trim()
            .take(60)
            .ifEmpty { "dialer_call" }
        return if (base.startsWith("dialer_", ignoreCase = true)) {
            "$base.$ext"
        } else {
            "dialer_${base}.$ext"
        }
    }

    private fun uniqueDestFile(dir: File, filename: String): File {
        var candidate = File(dir, filename)
        if (!candidate.exists()) return candidate
        val stem = filename.substringBeforeLast('.')
        val ext = filename.substringAfterLast('.', "m4a")
        var idx = 2
        while (candidate.exists() && idx < 999) {
            candidate = File(dir, "${stem}_$idx.$ext")
            idx++
        }
        return candidate
    }
}
