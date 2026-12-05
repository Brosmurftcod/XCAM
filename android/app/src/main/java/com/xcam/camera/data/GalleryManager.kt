package com.xcam.camera.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface

data class GalleryItem(
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val sizeBytes: Long
)

data class ExifMetadata(
    val model: String = "—",
    val focalLength: String = "—",
    val aperture: String = "—",
    val iso: String = "—",
    val exposureTime: String = "—",
    val resolution: String = "—",
    val dateTime: String = "—"
)

class GalleryManager(private val context: Context) {

    fun loadRecentCaptures(limit: Int = 60): List<GalleryItem> {
        val items = mutableListOf<GalleryItem>()
        queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, items)
        queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, items)
        return items.sortedByDescending { it.dateAddedSec }.take(limit)
    }

    private fun queryCollection(collection: Uri, isVideo: Boolean, out: MutableList<GalleryItem>) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.SIZE
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%DCIM/XCAM%")
        runCatching {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                args,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    out += GalleryItem(
                        uri = ContentUris.withAppendedId(collection, id),
                        displayName = cursor.getString(nameCol) ?: "Capture",
                        isVideo = isVideo,
                        dateAddedSec = cursor.getLong(dateCol),
                        sizeBytes = cursor.getLong(sizeCol)
                    )
                }
            }
        }
    }

    fun readExif(uri: Uri): ExifMetadata {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                ExifMetadata(
                    model = exif.getAttribute(ExifInterface.TAG_MODEL) ?: "—",
                    focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { "$it mm" } ?: "—",
                    aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" } ?: "—",
                    iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY) ?: "—",
                    exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "${it}s" } ?: "—",
                    resolution = "${exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)}×${exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)}",
                    dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: "—"
                )
            } ?: ExifMetadata()
        }.getOrDefault(ExifMetadata())
    }
}
