package app.strata3d.parts

import app.strata3d.model.Mesh
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.sqrt

/** Writes a mesh as a binary STL. STL has no unit; every tool reads the numbers as millimetres. */
object StlWriter {

    fun size(mesh: Mesh): Long = 84L + 50L * mesh.triangleCount

    /** [mmPerUnit] turns model units into millimetres. Streams; [isCancelled] is polled. */
    fun write(mesh: Mesh, mmPerUnit: Double, out: OutputStream, isCancelled: () -> Boolean = { false }) {
        if (!(mmPerUnit > 0) || mmPerUnit.isInfinite()) throw IOException("The model has no valid scale")
        // The header must not begin with "solid", which marks a text STL.
        val header = "Strata:3D binary STL, millimetres".toByteArray(Charsets.US_ASCII).copyOf(80)
        out.write(header)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(mesh.triangleCount).array())
        val v = mesh.vertices.duplicate().apply { position(0) }
        val p = FloatArray(9)
        val block = ByteBuffer.allocate(50 * BLOCK).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until mesh.triangleCount) {
            v.get(p)
            for (i in p.indices) p[i] = (p[i] * mmPerUnit).toFloat()
            val ux = p[3] - p[0]; val uy = p[4] - p[1]; val uz = p[5] - p[2]
            val wx = p[6] - p[0]; val wy = p[7] - p[1]; val wz = p[8] - p[2]
            val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
            val length = sqrt(nx * nx + ny * ny + nz * nz)
            val k = if (length > 0) 1 / length else 0f
            block.putFloat(nx * k).putFloat(ny * k).putFloat(nz * k)
            for (c in p) block.putFloat(c)
            block.putShort(0)
            if (!block.hasRemaining() || f == mesh.triangleCount - 1) {
                if (isCancelled()) throw CancellationException("Export cancelled")
                out.write(block.array(), 0, block.position())
                block.clear()
            }
        }
    }

    private const val BLOCK = 2000
}
