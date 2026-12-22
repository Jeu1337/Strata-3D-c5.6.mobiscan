package app.strata3d.parts.cad

import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.roundToLong

/** Writes ASCII text quickly: the text formats are millions of short numbers, too many for String.format. */
internal class TextOut(private val out: OutputStream) {
    private val buffer = ByteArray(1 shl 16)
    private var used = 0

    fun text(s: String): TextOut {
        for (c in s) byte(c.code)
        return this
    }

    fun int(value: Int): TextOut {
        digits(abs(value.toLong()), value < 0, 0)
        return this
    }

    /** [value] with a point and up to [decimals] digits after it: "12.5", "-0.25", "3." */
    fun real(value: Double, decimals: Int = 5): TextOut {
        val scaled = (abs(value) * POWERS[decimals]).roundToLong()
        digits(scaled / POWERS[decimals].toLong(), value < 0 && scaled != 0L, 0)
        byte('.'.code)
        var rest = scaled % POWERS[decimals].toLong()
        var places = decimals
        while (places > 0 && rest % 10 == 0L) { rest /= 10; places-- }
        if (places > 0) digits(rest, false, places)
        return this
    }

    private fun digits(value: Long, negative: Boolean, width: Int) {
        if (negative) byte('-'.code)
        var n = value
        var count = 0
        do { small[count++] = ('0'.code + (n % 10).toInt()).toByte(); n /= 10 } while (n > 0)
        while (count < width) small[count++] = '0'.code.toByte()
        while (count > 0) byte(small[--count].toInt())
    }

    private val small = ByteArray(24)

    private fun byte(b: Int) {
        if (used == buffer.size) flush()
        buffer[used++] = b.toByte()
    }

    fun flush() {
        out.write(buffer, 0, used)
        used = 0
    }

    private companion object {
        val POWERS = DoubleArray(13).also { p -> p[0] = 1.0; for (i in 1 until p.size) p[i] = p[i - 1] * 10 }
    }
}
