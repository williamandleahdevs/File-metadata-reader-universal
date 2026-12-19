package dev.filemetadata.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var entriesList: LinearLayout
    private lateinit var preview: TextView
    private var archiveFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 12)
        }
        val title = TextView(this).apply {
            text = "Takeout File Reader"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        }
        status = TextView(this).apply {
            text = "Choose a Google Takeout ZIP archive. Files stay on this device."
            textSize = 14f
            setPadding(0, 8, 0, 12)
        }
        val openButton = Button(this).apply {
            text = "Open Takeout ZIP"
            setOnClickListener { chooseArchive() }
        }
        val updatesButton = Button(this).apply {
            text = "Check for app updates"
            setOnClickListener { checkForUpdates() }
        }
        entriesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        preview = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(0, 12, 0, 24)
        }

        val listScroll = ScrollView(this).apply {
            addView(entriesList)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val previewScroll = ScrollView(this).apply {
            addView(preview)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(title)
        root.addView(status)
        root.addView(openButton)
        root.addView(updatesButton)
        root.addView(listScroll)
        root.addView(previewScroll)
        setContentView(root)
    }

    @Deprecated("Use the system document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_ARCHIVE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        status.text = "Copying and indexing archive…"
        preview.text = ""
        entriesList.removeAllViews()
        Thread {
            try {
                val localArchive = copyArchiveToCache(uri)
                archiveFile?.takeIf { it != localArchive }?.delete()
                archiveFile = localArchive
                val indexed = indexArchive(localArchive)
                runOnUiThread {
                    status.text = buildString {
                        append("Found ${indexed.first.size} files in ")
                        append(localArchive.name)
                        if (indexed.second > MAX_LISTED_ENTRIES) {
                            append("; showing the first $MAX_LISTED_ENTRIES")
                        }
                    }
                    indexed.first.forEach { entry ->
                        entriesList.addView(entryButton(entry))
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Could not read archive: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }.start()
    }

    private fun chooseArchive() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
        }
        startActivityForResult(intent, REQUEST_ARCHIVE)
    }

    private fun checkForUpdates() {
        status.text = "Checking GitHub Releases…"
        Thread {
            try {
                val connection = URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection
                connection.connectTimeout = NETWORK_TIMEOUT_MS
                connection.readTimeout = NETWORK_TIMEOUT_MS
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", "FileMetadataReader-Android")
                val response = try {
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
                val release = org.json.JSONObject(response)
                val latestVersion = release.optString("tag_name")
                if (latestVersion.isBlank()) {
                    throw IllegalStateException("Latest release did not include a version tag")
                }
                val updateAvailable =
                    latestVersion.removePrefix("v") != BuildConfig.VERSION_NAME.removePrefix("v")
                runOnUiThread {
                    status.text = if (updateAvailable) {
                        "Update available: $latestVersion"
                    } else {
                        "App is up to date ($latestVersion)"
                    }
                    AlertDialog.Builder(this)
                        .setTitle(if (updateAvailable) "Update available" else "No update available")
                        .setMessage(
                            if (updateAvailable) {
                                "Open the official release page to download the signed app update. " +
                                    "Your files remain on this device."
                            } else {
                                "You have the latest published version."
                            }
                        )
                        .setPositiveButton(if (updateAvailable) "Open release page" else "View releases") { _, _ ->
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_PAGE)))
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Update check failed: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }.start()
    }

    private fun copyArchiveToCache(uri: Uri): File {
        val destination = File(cacheDir, "takeout-${System.currentTimeMillis()}.zip")
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("The selected file could not be opened")
        try {
            input.use { source ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_ARCHIVE_BYTES) {
                            throw IllegalArgumentException("Archive exceeds the 1 GiB limit")
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            return destination
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    private fun indexArchive(file: File): Pair<List<ZipEntry>, Int> {
        val visible = mutableListOf<ZipEntry>()
        var total = 0
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                total++
                if (total > MAX_ARCHIVE_ENTRIES) {
                    throw IllegalArgumentException("Archive has more than $MAX_ARCHIVE_ENTRIES files")
                }
                if (visible.size < MAX_LISTED_ENTRIES) visible.add(entry)
            }
        }
        return visible to total
    }

    private fun entryButton(entry: ZipEntry): Button =
        Button(this).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            text = "${entry.name}  ·  ${formatSize(entry.size)}"
            setOnClickListener { showEntry(entry.name) }
        }

    private fun showEntry(name: String) {
        val file = archiveFile ?: return
        status.text = "Reading $name…"
        Thread {
            try {
                ZipFile(file).use { zip ->
                    val entry = zip.getEntry(name)
                        ?: throw IllegalArgumentException("Archive entry is no longer available")
                    val bytes = readLimited(zip, entry, MAX_PREVIEW_BYTES)
                    val details = mutableListOf(
                        "File: ${entry.name}",
                        "Type: ${mimeType(entry.name)}",
                        "Uncompressed size: ${formatSize(entry.size)}",
                        "Modified: ${entry.time.takeIf { it > 0 }?.let { java.util.Date(it) } ?: "Unknown"}",
                        "CRC: ${entry.crc.takeIf { it >= 0 } ?: "Unknown"}"
                    )
                    val extension = extensionOf(entry.name)
                    if (extension in IMAGE_EXTENSIONS) {
                        details += readExif(bytes)
                    }
                    val sidecar = if (extension in IMAGE_EXTENSIONS) {
                        zip.getEntry("${entry.name}.json")
                    } else {
                        null
                    }
                    val sidecarText = sidecar?.let {
                        val sidecarBytes = readLimited(zip, it, MAX_PREVIEW_BYTES)
                        val shown = sidecarBytes.copyOf(minOf(sidecarBytes.size, MAX_TEXT_BYTES))
                        "\n\n--- Photo sidecar: ${it.name} ---\n${decodeText(shown)}" +
                            if (sidecarBytes.size > MAX_TEXT_BYTES) "\n[Sidecar preview truncated]" else ""
                    }.orEmpty()
                    val isText = extension in TEXT_EXTENSIONS
                    val body = if (isText) {
                        val shown = bytes.copyOf(minOf(bytes.size, MAX_TEXT_BYTES))
                        val text = decodeText(shown)
                        val truncation = if (bytes.size > MAX_TEXT_BYTES) "\n\n[Preview truncated]" else ""
                        if (extension == "mbox") {
                            summarizeMbox(text) + "\n\n--- Raw excerpt ---\n" + text + truncation
                        } else {
                            text + truncation
                        }
                    } else if (extension in IMAGE_EXTENSIONS) {
                        "Image pixels are not rendered in this preview."
                    } else {
                        "No built-in preview is available for this file type."
                    }
                    val truncated = bytes.size >= MAX_PREVIEW_BYTES
                    runOnUiThread {
                        status.text = name
                        preview.text = buildString {
                            append(details.joinToString("\n"))
                            append("\n\n")
                            append(body)
                            append(sidecarText)
                            if (truncated) append("\n\n[Preview limited to 16 MiB]")
                        }
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Could not read file: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }.start()
    }

    private fun readExif(bytes: ByteArray): List<String> {
        return try {
            val exif = ExifInterface(ByteArrayInputStream(bytes))
            val tags = listOf(
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_IMAGE_WIDTH,
                ExifInterface.TAG_IMAGE_LENGTH,
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_ISO_SPEED_RATINGS,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_ALTITUDE
            )
            val available = tags.mapNotNull { tag ->
                exif.getAttribute(tag)?.let { "$tag: $it" }
            }
            if (available.isEmpty()) listOf("EXIF: no supported embedded fields found")
            else listOf("EXIF:") + available
        } catch (error: Exception) {
            listOf("EXIF: unavailable (${error.message ?: error.javaClass.simpleName})")
        }
    }

    private fun summarizeMbox(text: String): String {
        var messageCount = 0
        var inHeaders = false
        var subject: String? = null
        var sender: String? = null
        var date: String? = null
        val summaries = mutableListOf<String>()

        fun saveMessage() {
            if (messageCount == 0) return
            summaries += buildString {
                append("$messageCount. ")
                append(subject ?: "(no subject)")
                sender?.let { append(" — From: $it") }
                date?.let { append(" — Date: $it") }
            }
        }

        text.lineSequence().forEach { line ->
            if (line.startsWith("From ") && (messageCount == 0 || !inHeaders)) {
                saveMessage()
                messageCount++
                subject = null
                sender = null
                date = null
                inHeaders = true
            } else if (line.isEmpty()) {
                inHeaders = false
            } else if (inHeaders) {
                val separator = line.indexOf(':')
                if (separator > 0) {
                    val value = line.substring(separator + 1).trim()
                    when (line.substring(0, separator).lowercase()) {
                        "subject" -> subject = value
                        "from" -> sender = value
                        "date" -> date = value
                    }
                }
            }
        }
        saveMessage()
        if (messageCount == 0 && text.isNotBlank()) messageCount = 1
        val shown = summaries.take(MAX_MBOX_MESSAGES).joinToString("\n")
        val more = if (messageCount > MAX_MBOX_MESSAGES) {
            "\n… and ${messageCount - MAX_MBOX_MESSAGES} more messages in the preview"
        } else {
            ""
        }
        return "MBOX messages found: $messageCount" +
            if (shown.isNotEmpty()) "\n$shown$more" else ""
    }

    private fun readLimited(zip: ZipFile, entry: ZipEntry, limit: Int): ByteArray {
        if (entry.size > limit) {
            throw IllegalArgumentException("File exceeds the ${formatSize(limit.toLong())} preview limit")
        }
        return zip.getInputStream(entry).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) {
                    throw IllegalArgumentException("Expanded file exceeds the preview limit")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase()

    private fun mimeType(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name)) ?: "Unknown"

    private fun decodeText(bytes: ByteArray): String =
        bytes.toString(Charsets.UTF_8)

    private fun formatSize(size: Long): String {
        if (size < 0) return "Unknown size"
        if (size < 1024) return "$size B"
        if (size < 1024 * 1024) return "${size / 1024} KiB"
        return "${size / (1024 * 1024)} MiB"
    }

    companion object {
        private const val REQUEST_ARCHIVE = 1001
        private const val MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024
        private const val MAX_ARCHIVE_ENTRIES = 50_000
        private const val MAX_LISTED_ENTRIES = 2_000
        private const val MAX_PREVIEW_BYTES = 16 * 1024 * 1024
        private const val MAX_TEXT_BYTES = 1024 * 1024
        private const val MAX_MBOX_MESSAGES = 50
        private const val NETWORK_TIMEOUT_MS = 10_000
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/williamandleahdevs/File-metadata-reader-universal/releases/latest"
        private const val RELEASES_PAGE =
            "https://github.com/williamandleahdevs/File-metadata-reader-universal/releases/latest"

        private val IMAGE_EXTENSIONS =
            setOf("jpg", "jpeg", "tif", "tiff", "png", "webp", "heic", "dng")
        private val TEXT_EXTENSIONS = setOf(
            "json", "csv", "html", "htm", "txt", "xml", "md", "yaml", "yml",
            "gpx", "kml", "vcf", "ics", "eml", "mbox", "srt", "vtt"
        )
    }
}
