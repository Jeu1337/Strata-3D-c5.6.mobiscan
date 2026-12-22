package app.strata3d.ar

import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Draws the camera's picture over the whole view. GL thread only. */
internal class CameraPicture {
    val texture: Int
    private val program: Int
    private val corners = buffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val places = buffer(FloatArray(8))

    init {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        for (wrap in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, wrap, GLES20.GL_CLAMP_TO_EDGE)
        }
        for (filter in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) {
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, filter, GLES20.GL_LINEAR)
        }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetProgramInfoLog(program) }
    }

    fun draw(frame: Frame) {
        // Before the first picture there is nothing to show.
        if (frame.timestamp == 0L) return
        corners.rewind(); places.rewind()
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, corners, Coordinates2d.TEXTURE_NORMALIZED, places)
        corners.rewind(); places.rewind()
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        val position = GLES20.glGetAttribLocation(program, "position"); val place = GLES20.glGetAttribLocation(program, "place")
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glVertexAttribPointer(place, 2, GLES20.GL_FLOAT, false, 0, places)
        GLES20.glEnableVertexAttribArray(position); GLES20.glEnableVertexAttribArray(place)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position); GLES20.glDisableVertexAttribArray(place)
    }

    private fun shader(type: Int, code: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, code)
        GLES20.glCompileShader(id)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetShaderInfoLog(id) }
        return id
    }

    private fun buffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(values).also { it.rewind() }

    private companion object {
        const val VERTEX = "attribute vec2 position; attribute vec2 place; varying vec2 at; void main() { gl_Position = vec4(position, 0.0, 1.0); at = place; }"
        const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 at; uniform samplerExternalOES picture; void main() { gl_FragColor = texture2D(picture, at); }"
    }
}
