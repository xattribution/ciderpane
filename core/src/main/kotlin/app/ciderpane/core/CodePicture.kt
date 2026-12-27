package app.ciderpane.core

import com.google.zxing.Binarizer
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/** QR codes: made for a screen, and read from a camera. */
object CodePicture {
    /** Rows of dark (true) and light squares, without the light edge that has to be around them. */
    fun of(text: String): List<BooleanArray> {
        val matrix = Encoder.encode(text, ErrorCorrectionLevel.M).matrix
        return List(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y).toInt() == 1 } }
    }

    /** What the code in a gray picture says, or null when there is none. The picture may be turned any way. */
    fun read(gray: ByteArray, width: Int, height: Int, rowBytes: Int = width): String? {
        // The last row of a camera's picture can be cut short.
        val rows = if (gray.size >= rowBytes * height) height else gray.size / rowBytes
        val whole = PlanarYUVLuminanceSource(gray, rowBytes, rows, 0, 0, width, rows, false)
        // Each of these reads codes that the others miss: in uneven light, on a dark screen, and from close by.
        return find(HybridBinarizer(whole)) ?: find(GlobalHistogramBinarizer(whole)) ?: find(HybridBinarizer(half(gray, width, rows, rowBytes)))
    }

    private fun find(picture: Binarizer): String? = try {
        QRCodeReader().decode(BinaryBitmap(picture), mapOf(DecodeHintType.TRY_HARDER to true)).text
    } catch (_: ReaderException) {
        null
    }

    /** At half the size, with each four points as one. It evens out the pattern of a screen's own pixels. */
    private fun half(gray: ByteArray, width: Int, height: Int, rowBytes: Int): PlanarYUVLuminanceSource {
        val across = width / 2
        val down = height / 2
        val small = ByteArray(across * down) { at ->
            val from = at / across * 2 * rowBytes + at % across * 2
            ((gray[from].toUByte() + gray[from + 1].toUByte() + gray[from + rowBytes].toUByte() + gray[from + rowBytes + 1].toUByte()) / 4u).toByte()
        }
        return PlanarYUVLuminanceSource(small, across, down, 0, 0, across, down, false)
    }
}
