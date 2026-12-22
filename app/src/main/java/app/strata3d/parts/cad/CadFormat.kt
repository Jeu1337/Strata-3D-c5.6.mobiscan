package app.strata3d.parts.cad

import java.io.OutputStream

/** The files a part can be saved as for CAD programs and slicers, always in millimetres. */
enum class CadFormat(
    val extension: String,
    val mime: String,
    /** About how many bytes one triangle takes, plain and in a .zip (measured on a scan-like plate). */
    private val bytesPerFace: Int,
    private val zippedPerFace: Int,
    /** Triangles this format is saved with unless the user chooses otherwise. CAD programs get slow with more. */
    val suggestedFaces: Int,
    val maxFaces: Int,
) {
    STEP("step", "model/step", 760, 185, 20_000, 50_000),
    THREE_MF("3mf", "model/3mf", 13, 13, Int.MAX_VALUE, Int.MAX_VALUE),
    STL("stl", "model/stl", 50, 24, Int.MAX_VALUE, Int.MAX_VALUE),
    OBJ("obj", "model/obj", 31, 10, Int.MAX_VALUE, Int.MAX_VALUE),
    PLY("ply", "model/ply", 19, 11, Int.MAX_VALUE, Int.MAX_VALUE),
    DXF("dxf", "image/vnd.dxf", 157, 25, 50_000, 200_000);

    /** 3MF files are .zip archives already. */
    val canBeZipped: Boolean get() = this != THREE_MF

    fun estimateBytes(faces: Int, zipped: Boolean): Long = faces.toLong() * if (zipped) zippedPerFace else bytesPerFace

    /** Writes [mesh] to [out] and leaves it open. [checkpoint] may throw to stop. */
    fun write(mesh: SolidMesh, name: String, out: OutputStream, checkpoint: () -> Unit = {}) = when (this) {
        STEP -> StepWriter.write(mesh, name, out, checkpoint = checkpoint)
        THREE_MF -> MeshWriters.threeMf(mesh, out, checkpoint)
        STL -> MeshWriters.stl(mesh, out, checkpoint)
        OBJ -> MeshWriters.obj(mesh, out, checkpoint)
        PLY -> MeshWriters.ply(mesh, out, checkpoint)
        DXF -> MeshWriters.dxf(mesh, out, checkpoint)
    }

    companion object {
        /** The mesh with at most [faces] triangles; unchanged when it has no more. */
        fun reduced(mesh: SolidMesh, faces: Int, checkpoint: () -> Unit = {}): SolidMesh =
            if (mesh.faceCount <= faces) mesh else MeshReducer(mesh, checkpoint).reduce(faces)
    }
}
