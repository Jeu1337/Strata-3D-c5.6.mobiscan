package app.strata3d.parts

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import app.strata3d.diagnostics.MeshFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Keeps the dimensions of each model in the app's private storage, one small JSON file per geometry. The key is the
 * geometry rather than the file name, so they are found again wherever the model is opened from.
 */
class PartStore(context: Context) {

    private val dir = File(context.applicationContext.filesDir, "parts")
    private val mutex = Mutex()

    suspend fun load(model: MeshFingerprint): PartModel? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = AtomicFile(file(model))
            if (!file.baseFile.exists()) return@withLock null
            try {
                PartCodec.decode(String(file.readFully(), Charsets.UTF_8))
            } catch (e: IOException) {
                Log.w(TAG, "could not read the dimensions", e)
                null
            }
        }
    }

    suspend fun save(model: MeshFingerprint, part: PartModel) = withContext(Dispatchers.IO) {
        mutex.withLock {
            dir.mkdirs()
            val file = AtomicFile(file(model))
            try {
                val out = file.startWrite()
                try {
                    out.write(PartCodec.encode(part).toByteArray(Charsets.UTF_8))
                    file.finishWrite(out)
                } catch (e: IOException) {
                    file.failWrite(out)
                    throw e
                }
            } catch (e: IOException) {
                Log.w(TAG, "could not store the dimensions", e)
            }
            Unit
        }
    }

    private fun file(model: MeshFingerprint) = File(dir, "${model.triangleCount}-${java.lang.Long.toHexString(model.hash)}.json")

    private companion object {
        const val TAG = "PartStore"
    }
}
