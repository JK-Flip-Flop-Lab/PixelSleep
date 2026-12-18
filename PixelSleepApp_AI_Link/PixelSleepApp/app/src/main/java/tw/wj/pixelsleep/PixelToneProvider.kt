package tw.wj.pixelsleep

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileNotFoundException

/** Public, read-only endpoint for the bundled notification tone ONLY.
 * Stable across app updates; cannot read user files, accept arbitrary paths or write.
 */
class PixelToneProvider : ContentProvider() {
    companion object {
        fun uri(context: Context): Uri = Uri.parse("content://${context.packageName}.pixeltones/pixel.mp3")
    }

    override fun onCreate(): Boolean = true
    private fun valid(value: Uri): Boolean = context?.let { value == uri(it) } == true

    override fun getType(uri: Uri): String? = if (valid(uri)) "audio/mpeg" else null
    override fun canonicalize(uri: Uri): Uri? = if (valid(uri)) uri else null
    override fun uncanonicalize(uri: Uri): Uri? = if (valid(uri)) uri else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (!valid(uri) || mode != "r") throw FileNotFoundException("Only pixel.mp3 is readable")
        val ctx = context ?: throw FileNotFoundException("No provider context")
        // A regular seekable FD works even if APK packaging compresses raw resources.
        // Unique temp file avoids concurrent reader/update races; the opened FD remains
        // valid after unlinking the temporary path on Android/Linux.
        val tmp = File.createTempFile("pixel-tone-", ".mp3", ctx.cacheDir)
        try {
            ctx.resources.openRawResource(R.raw.voice_pixel).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            val fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            Log.i("PixelTone", "Opened bundled Pixel.mp3 for notification playback")
            return fd
        } finally { tmp.delete() }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        if (!valid(uri)) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val length = context?.resources?.openRawResource(R.raw.voice_pixel)?.use { it.readBytes().size.toLong() }
        return MatrixCursor(cols).apply {
            addRow(cols.map { when (it) {
                OpenableColumns.DISPLAY_NAME -> "Pixel.mp3"
                OpenableColumns.SIZE -> length
                else -> null
            } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read only")
}
