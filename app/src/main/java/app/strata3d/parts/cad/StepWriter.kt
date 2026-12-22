package app.strata3d.parts.cad

import app.strata3d.diagnostics.LongIntMap
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.sqrt

/**
 * Writes a mesh as STEP (AP214, ISO 10303-21), in millimetres. Every triangle becomes a flat face, and neighbours share
 * their edges, so a closed mesh opens in CAD programs as a solid body and an open one as a surface body. The faces stay
 * triangles: STEP makes the scan usable next to exact geometry, it doesn't turn it into drawn features.
 */
internal object StepWriter {

    fun write(mesh: SolidMesh, name: String, out: OutputStream, now: Date = Date(), checkpoint: () -> Unit = {}) {
        val t = TextOut(out)
        val label = string(name)
        val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(now)
        t.text("ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION(('Strata:3D scan'),'2;1');\n")
        t.text("FILE_NAME($label,'$stamp',(''),(''),'Strata:3D','Strata:3D','');\n")
        t.text("FILE_SCHEMA(('AUTOMOTIVE_DESIGN { 1 0 10303 214 1 1 1 1 }'));\nENDSEC;\nDATA;\n")
        t.text("#1=APPLICATION_CONTEXT('core data for automotive mechanical design processes');\n")
        t.text("#2=APPLICATION_PROTOCOL_DEFINITION('international standard','automotive_design',2000,#1);\n")
        t.text("#3=PRODUCT_CONTEXT('',#1,'mechanical');\n#4=PRODUCT($label,$label,'',(#3));\n")
        t.text("#5=PRODUCT_RELATED_PRODUCT_CATEGORY('part',\$,(#4));\n#6=PRODUCT_DEFINITION_FORMATION('','',#4);\n")
        t.text("#7=PRODUCT_DEFINITION_CONTEXT('part definition',#1,'design');\n#8=PRODUCT_DEFINITION('design','',#6,#7);\n")
        t.text("#9=PRODUCT_DEFINITION_SHAPE('','',#8);\n#10=(LENGTH_UNIT()NAMED_UNIT(*)SI_UNIT(.MILLI.,.METRE.));\n")
        t.text("#11=(NAMED_UNIT(*)PLANE_ANGLE_UNIT()SI_UNIT(\$,.RADIAN.));\n#12=(NAMED_UNIT(*)SI_UNIT(\$,.STERADIAN.)SOLID_ANGLE_UNIT());\n")
        t.text("#13=UNCERTAINTY_MEASURE_WITH_UNIT(LENGTH_MEASURE(1.E-4),#10,'distance_accuracy_value','');\n")
        t.text("#14=(GEOMETRIC_REPRESENTATION_CONTEXT(3)GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT((#13))GLOBAL_UNIT_ASSIGNED_CONTEXT((#10,#11,#12))REPRESENTATION_CONTEXT('',''));\n")
        t.text("#15=CARTESIAN_POINT('',(0.,0.,0.));\n#16=DIRECTION('',(0.,0.,1.));\n#17=DIRECTION('',(1.,0.,0.));\n#18=AXIS2_PLACEMENT_3D('',#15,#16,#17);\n")
        Body(mesh, t, checkpoint).write()
        t.text("ENDSEC;\nEND-ISO-10303-21;\n")
        t.flush()
    }

    private class Body(private val mesh: SolidMesh, private val t: TextOut, private val checkpoint: () -> Unit) {
        private var next = 19
        private val firstVertex = next
        private val normal = DoubleArray(3)

        private fun entity(): Int { val id = next++; t.text("#").int(id).text("="); return id }
        private fun ref(id: Int) = t.text("#").int(id)
        private fun triple(x: Double, y: Double, z: Double, decimals: Int) =
            t.text("(").real(x, decimals).text(",").real(y, decimals).text(",").real(z, decimals).text(")")

        fun write() {
            val p = mesh.points
            for (i in 0 until mesh.pointCount) {
                if (i and 0x3FFF == 0) checkpoint()
                val point = entity(); t.text("CARTESIAN_POINT('',"); triple(p[i * 3], p[i * 3 + 1], p[i * 3 + 2], 5).text(");\n")
                entity(); t.text("VERTEX_POINT('',"); ref(point).text(");\n")
            }

            // An edge runs from its lower to its higher corner; a face that needs it the other way round says so.
            val edges = LongIntMap(mesh.faceCount * 2)
            val edgeEntity = IntArray(mesh.faces.size)
            val uses = IntArray(mesh.faces.size)       // per edge: faces that use it
            val balance = IntArray(mesh.faces.size)    // per edge: uses along it minus uses against it
            val faceEntity = IntArray(mesh.faceCount) { -1 }
            val shells = Shells(mesh.faceCount)
            val firstFace = IntArray(mesh.faces.size)
            val loop = IntArray(3)
            for (f in 0 until mesh.faceCount) {
                if (f and 0x3FFF == 0) checkpoint()
                if (!mesh.normal(f, normal)) continue
                for (k in 0 until 3) {
                    val a = mesh.faces[f * 3 + k]; val b = mesh.faces[f * 3 + (k + 1) % 3]
                    val lo = minOf(a, b); val hi = maxOf(a, b)
                    val known = edges.size
                    val e = edges.getOrAdd((lo.toLong() shl 32) or hi.toLong())
                    if (e == known) {
                        firstFace[e] = f
                        edgeEntity[e] = edge(firstVertex + 2 * lo, firstVertex + 2 * hi, lo, hi)
                    } else {
                        shells.join(firstFace[e], f)
                    }
                    uses[e]++
                    balance[e] += if (a < b) 1 else -1
                    loop[k] = entity()
                    t.text("ORIENTED_EDGE('',*,*,"); ref(edgeEntity[e]).text(if (a < b) ",.T.);\n" else ",.F.);\n")
                }
                faceEntity[f] = face(f, loop)
            }
            shapes(faceEntity, shells, closed = { f ->
                (0 until 3).all { k ->
                    val a = mesh.faces[f * 3 + k]; val b = mesh.faces[f * 3 + (k + 1) % 3]
                    val e = edges.getOrAdd((minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong())
                    uses[e] == 2 && balance[e] == 0
                }
            })
        }

        private fun edge(loVertex: Int, hiVertex: Int, lo: Int, hi: Int): Int {
            val p = mesh.points
            val dx = p[hi * 3] - p[lo * 3]; val dy = p[hi * 3 + 1] - p[lo * 3 + 1]; val dz = p[hi * 3 + 2] - p[lo * 3 + 2]
            val length = sqrt(dx * dx + dy * dy + dz * dz)
            val direction = entity(); t.text("DIRECTION('',"); triple(dx / length, dy / length, dz / length, 9).text(");\n")
            val vector = entity(); t.text("VECTOR('',"); ref(direction).text(",1.);\n")
            val line = entity(); t.text("LINE('',"); ref(loVertex).text(","); ref(vector).text(");\n")
            val curve = entity()
            t.text("EDGE_CURVE('',"); ref(loVertex + 1).text(","); ref(hiVertex + 1).text(","); ref(line).text(",.T.);\n")
            return curve
        }

        private fun face(f: Int, loop: IntArray): Int {
            val p = mesh.points
            val a = mesh.faces[f * 3]; val b = mesh.faces[f * 3 + 1]
            val dx = p[b * 3] - p[a * 3]; val dy = p[b * 3 + 1] - p[a * 3 + 1]; val dz = p[b * 3 + 2] - p[a * 3 + 2]
            val length = sqrt(dx * dx + dy * dy + dz * dz)
            val edgeLoop = entity(); t.text("EDGE_LOOP('',("); ref(loop[0]).text(","); ref(loop[1]).text(","); ref(loop[2]).text("));\n")
            val bound = entity(); t.text("FACE_OUTER_BOUND('',"); ref(edgeLoop).text(",.T.);\n")
            val up = entity(); t.text("DIRECTION('',"); triple(normal[0], normal[1], normal[2], 9).text(");\n")
            val along = entity(); t.text("DIRECTION('',"); triple(dx / length, dy / length, dz / length, 9).text(");\n")
            val place = entity(); t.text("AXIS2_PLACEMENT_3D('',"); ref(firstVertex + 2 * a).text(","); ref(up).text(","); ref(along).text(");\n")
            val plane = entity(); t.text("PLANE('',"); ref(place).text(");\n")
            val face = entity(); t.text("ADVANCED_FACE('',("); ref(bound).text("),"); ref(plane).text(",.T.);\n")
            return face
        }

        /** One body per connected piece. Only when every piece is closed and the right way out are they solids. */
        private fun shapes(faceEntity: IntArray, shells: Shells, closed: (Int) -> Boolean) {
            val pieces = LinkedHashMap<Int, MutableList<Int>>()
            for (f in faceEntity.indices) if (faceEntity[f] >= 0) pieces.getOrPut(shells.find(f)) { ArrayList() } += f
            val solid = pieces.values.map { faces -> faces.all(closed) && volume(faces) > 0 }
            val allSolid = solid.all { it }
            val bodies = pieces.values.map { faces ->
                checkpoint()
                val shell = entity()
                t.text(if (allSolid) "CLOSED_SHELL('',(" else "OPEN_SHELL('',(")
                faces.forEachIndexed { i, f -> if (i > 0) t.text(","); ref(faceEntity[f]) }
                t.text("));\n")
                val body = entity()
                if (allSolid) { t.text("MANIFOLD_SOLID_BREP('',"); ref(shell).text(");\n") }
                else { t.text("SHELL_BASED_SURFACE_MODEL('',("); ref(shell).text("));\n") }
                body
            }
            val shape = entity()
            t.text(if (allSolid) "ADVANCED_BREP_SHAPE_REPRESENTATION('',(#18" else "MANIFOLD_SURFACE_SHAPE_REPRESENTATION('',(#18")
            for (b in bodies) { t.text(","); ref(b) }
            t.text("),#14);\n")
            entity(); t.text("SHAPE_DEFINITION_REPRESENTATION(#9,"); ref(shape).text(");\n")
        }

        private fun volume(faces: List<Int>): Double =
            SolidMesh(mesh.points, IntArray(faces.size * 3) { mesh.faces[faces[it / 3] * 3 + it % 3] }).signedVolume6()
    }

    /** Faces joined into connected pieces. */
    private class Shells(count: Int) {
        private val parent = IntArray(count) { it }

        fun find(i: Int): Int {
            var root = i
            while (parent[root] != root) root = parent[root]
            var at = i
            while (parent[at] != root) { val up = parent[at]; parent[at] = root; at = up }
            return root
        }

        fun join(a: Int, b: Int) { parent[find(b)] = find(a) }
    }

    /** A STEP string: quotes doubled, everything beyond ASCII as \X2\…\X0\. */
    internal fun string(s: String): String = buildString {
        append('\'')
        for (c in s) when {
            c == '\'' -> append("''")
            c == '\\' -> append("\\\\")
            c.code in 32..126 -> append(c)
            else -> append("\\X2\\").append("%04X".format(Locale.ROOT, c.code)).append("\\X0\\")
        }
        append('\'')
    }
}
