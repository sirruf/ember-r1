package io.github.sirruf.ember.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** QR from a grayscale frame (the Y plane of a camera image). Pure JVM: ZXing, no Google services. */
class QrDecoder {
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    /** [luma]: width×height bytes, rows [rowStride] apart. Null when there is no QR in the frame. */
    fun decode(luma: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
        val src = PlanarYUVLuminanceSource(luma, rowStride, height, 0, 0, width, height, false)
        for (bitmap in listOf(BinaryBitmap(HybridBinarizer(src)), BinaryBitmap(HybridBinarizer(src.invert())))) {
            try {
                return reader.decode(bitmap, hints).text
            } catch (_: NotFoundException) {
            } catch (_: ReaderException) {
            } finally {
                reader.reset()
            }
        }
        return null
    }

    /** A QR in a photo file: tried at ~2000 and ~1000 px, whole and the middle half, two binarizers (a fixed-focus shot is soft). */
    fun decodeFile(path: String): String? {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(path, o)
        android.util.Log.i("R1Qr", "photo ${o.outWidth}x${o.outHeight}")
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1600) sample *= 2
        val bmp = android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        try {
            val tries = buildList {
                // The middle of the photo at full size first: a card held at arm's length is small there but sharp.
                runCatching {
                    @Suppress("DEPRECATION") val rd = android.graphics.BitmapRegionDecoder.newInstance(path, false)!!
                    val r = android.graphics.Rect(o.outWidth / 4, o.outHeight / 4, o.outWidth * 3 / 4, o.outHeight * 3 / 4)
                    rd.decodeRegion(r, null)?.let { add(it) }; rd.recycle()
                }
                add(bmp)
                add(android.graphics.Bitmap.createBitmap(bmp, bmp.width / 4, bmp.height / 4, bmp.width / 2, bmp.height / 2))
                add(android.graphics.Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true))
            }
            for ((i, b) in tries.withIndex()) {
                val w = b.width; val h = b.height
                val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
                val luma = ByteArray(w * h) { k -> val c = px[k]; (((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8).toByte() }
                val src = PlanarYUVLuminanceSource(luma, w, h, 0, 0, w, h, false)
                for (bin in listOf(HybridBinarizer(src), com.google.zxing.common.GlobalHistogramBinarizer(src))) {
                    try { return reader.decode(BinaryBitmap(bin), hints).text.also { android.util.Log.i("R1Qr", "found in the photo (try $i)") } }
                    catch (_: ReaderException) {} finally { reader.reset() }
                }
            }
            android.util.Log.i("R1Qr", "no QR in the photo")
            return null
        } finally { bmp.recycle() }
    }
}
