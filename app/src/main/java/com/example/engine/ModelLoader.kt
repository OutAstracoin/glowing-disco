package com.example.engine

import android.content.Context
import android.net.Uri
import android.opengl.Matrix
import android.provider.OpenableColumns
import android.util.Base64
import com.example.model.Vec3
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class ModelFormat(val extension: String, val badge: String) {
    GLB("glb", "GLB"),
    FBX("fbx", "FBX")
}

data class ImportedMeshAsset(
    val id: String,
    val name: String,
    val format: ModelFormat,
    val meshData: MeshData,
    val halfExtents: Vec3,
    val restingY: Float,
    val vertexCount: Int,
    val triangleCount: Int,
    val sourceSizeBytes: Long,
    val isBundled: Boolean = false,
    val assetPath: String? = null
)

data class PreparedModelsLoadResult(
    val assets: List<ImportedMeshAsset>,
    val errors: List<String>
)

object ModelLoader {

    private val FBX_BINARY_HEADER = byteArrayOf(
        0x4B, 0x61, 0x79, 0x64, 0x61, 0x72, 0x61, 0x20, // "Kaydara "
        0x46, 0x42, 0x58, 0x20, 0x42, 0x69, 0x6E, 0x61, // "FBX Bina"
        0x72, 0x79, 0x20, 0x20, 0x00                    // "ry  \0"
    )

    private const val GLB_MAGIC = 0x46546C67 // "glTF" LE
    private const val GLB_CHUNK_JSON = 0x4E4F534A // "JSON" LE
    private const val GLB_CHUNK_BIN = 0x004E4942 // "BIN\0" LE

    private const val MAX_IMPORT_BYTES = 48L * 1024L * 1024L

    fun loadFromUri(context: Context, uri: Uri): Result<ImportedMeshAsset> = runCatching {
        val resolver = context.contentResolver
        val rawName = queryDisplayName(context, uri) ?: "Imported_Model"
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_IMPORT_BYTES) {
                    throw IllegalArgumentException("File exceeds 48 MB limit.")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("Unable to open selected file.")

        if (bytes.isEmpty()) {
            throw IllegalArgumentException("Selected file is empty.")
        }
        parseBytes(bytes, rawName)
    }

    fun loadFromAssetsFolder(
        context: Context,
        rootFolder: String = "models"
    ): PreparedModelsLoadResult {
        val loaded = ArrayList<ImportedMeshAsset>()
        val errors = ArrayList<String>()
        val assetManager = context.assets

        fun scan(dirPath: String) {
            val entries = try {
                assetManager.list(dirPath)?.sorted() ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            for (entry in entries) {
                val childPath = if (dirPath.isEmpty()) entry else "$dirPath/$entry"
                val ext = entry.substringAfterLast('.', "").lowercase()
                val subEntries = try {
                    assetManager.list(childPath)
                } catch (_: Exception) {
                    null
                }
                if (subEntries != null && subEntries.isNotEmpty()) {
                    scan(childPath)
                } else if (ext == "glb" || ext == "fbx") {
                    runCatching {
                        assetManager.open(childPath).use { input ->
                            val out = ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_IMPORT_BYTES) {
                                    throw IllegalArgumentException("\"$entry\" exceeds 48 MB limit.")
                                }
                                out.write(buf, 0, read)
                            }
                            out.toByteArray()
                        }
                    }.mapCatching { bytes ->
                        if (bytes.isEmpty()) {
                            throw IllegalArgumentException("Prepared file \"$entry\" is empty.")
                        }
                        parseBytes(
                            bytes = bytes,
                            fileName = entry,
                            isBundled = true,
                            assetPath = childPath,
                            stableId = "prepared_$childPath"
                        )
                    }.fold(
                        onSuccess = { loaded.add(it) },
                        onFailure = { err ->
                            errors.add("$entry: ${err.message ?: "Failed to load model"}")
                        }
                    )
                }
            }
        }

        scan(rootFolder)
        return PreparedModelsLoadResult(assets = loaded, errors = errors)
    }

    fun parseBytes(
        bytes: ByteArray,
        fileName: String,
        isBundled: Boolean = false,
        assetPath: String? = null,
        stableId: String? = null
    ): ImportedMeshAsset {
        val cleanName = fileName.substringBeforeLast('.').ifBlank { fileName }
        val ext = fileName.substringAfterLast('.', "").lowercase()

        val format: ModelFormat
        val built: RawMeshBuilder = when {
            isGlb(bytes) -> {
                format = ModelFormat.GLB
                parseGlb(bytes)
            }
            isBinaryFbx(bytes) -> {
                format = ModelFormat.FBX
                parseBinaryFbx(bytes)
            }
            looksLikeAsciiJsonGltf(bytes) -> {
                throw IllegalArgumentException("ASCII .gltf files with external .bin buffers are not supported. Please export as binary .glb or .fbx.")
            }
            ext == "fbx" || looksLikeAsciiFbx(bytes) -> {
                format = ModelFormat.FBX
                parseAsciiFbx(bytes)
            }
            ext == "glb" -> {
                throw IllegalArgumentException("Invalid GLB header. Ensure the file is a valid glTF 2.0 binary (.glb).")
            }
            else -> {
                throw IllegalArgumentException("Unsupported format. Select a .glb or .fbx 3D model file.")
            }
        }

        if (built.vertexCount == 0 || built.indexCount < 3) {
            throw IllegalArgumentException("No triangle mesh geometry found in \"$fileName\".")
        }

        return finalizeAsset(
            name = cleanName,
            format = format,
            builder = built,
            sourceSizeBytes = bytes.size.toLong(),
            isBundled = isBundled,
            assetPath = assetPath,
            stableId = stableId
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun isGlb(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val bb = ByteBuffer.wrap(bytes, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        return bb.int == GLB_MAGIC
    }

    private fun isBinaryFbx(bytes: ByteArray): Boolean {
        if (bytes.size < 27) return false
        for (i in FBX_BINARY_HEADER.indices) {
            if (bytes[i] != FBX_BINARY_HEADER[i]) return false
        }
        return true
    }

    private fun looksLikeAsciiJsonGltf(bytes: ByteArray): Boolean {
        val sampleLen = min(bytes.size, 512)
        val head = String(bytes, 0, sampleLen, Charsets.UTF_8).trimStart()
        return head.startsWith("{") && head.contains("\"asset\"")
    }

    private fun looksLikeAsciiFbx(bytes: ByteArray): Boolean {
        val sampleLen = min(bytes.size, 2048)
        val head = String(bytes, 0, sampleLen, Charsets.UTF_8)
        return head.contains("FBXHeaderExtension") || head.contains("Geometry:") || head.contains("Vertices:")
    }

    // -------------------------------------------------------------------------
    // GLB (glTF 2.0 Binary) Parser
    // -------------------------------------------------------------------------

    private fun parseGlb(bytes: ByteArray): RawMeshBuilder {
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = header.int
        val version = header.int
        val totalLen = header.int
        if (magic != GLB_MAGIC || version != 2) {
            throw IllegalArgumentException("Only glTF 2.0 binary (.glb) is supported (found version $version).")
        }

        var jsonBytes: ByteArray? = null
        var binChunk: ByteArray? = null
        var pos = 12
        val limit = min(bytes.size, totalLen.coerceAtLeast(bytes.size))
        while (pos + 8 <= limit) {
            val chunkLen = header.getInt(pos)
            val chunkType = header.getInt(pos + 4)
            pos += 8
            if (chunkLen < 0 || pos + chunkLen > bytes.size) break
            when (chunkType) {
                GLB_CHUNK_JSON -> if (jsonBytes == null) {
                    jsonBytes = bytes.copyOfRange(pos, pos + chunkLen)
                }
                GLB_CHUNK_BIN -> if (binChunk == null) {
                    binChunk = bytes.copyOfRange(pos, pos + chunkLen)
                }
            }
            pos += chunkLen
        }

        val jsonStr = jsonBytes?.toString(Charsets.UTF_8)
            ?: throw IllegalArgumentException("GLB missing JSON chunk.")
        val root = JSONObject(jsonStr)
        val meshesArr = root.optJSONArray("meshes")
            ?: throw IllegalArgumentException("GLB contains no meshes.")

        // Resolve buffer 0 (either BIN chunk or embedded base64 data URI)
        val buffers = resolveGltfBuffers(root.optJSONArray("buffers"), binChunk)
        val bufferViews = root.optJSONArray("bufferViews")
        val accessors = root.optJSONArray("accessors")
            ?: throw IllegalArgumentException("GLB contains no geometry accessors.")

        val builder = RawMeshBuilder()
        val nodes = root.optJSONArray("nodes")

        if (nodes != null && nodes.length() > 0) {
            val sceneIdx = root.optInt("scene", 0)
            val scenes = root.optJSONArray("scenes")
            val rootNodes = scenes?.optJSONObject(sceneIdx)?.optJSONArray("nodes")
            val visited = BooleanArray(nodes.length())

            fun traverseNode(nodeIdx: Int, parentMat: FloatArray) {
                if (nodeIdx !in 0 until nodes.length() || visited[nodeIdx]) return
                visited[nodeIdx] = true
                val node = nodes.getJSONObject(nodeIdx)
                val localMat = gltfNodeMatrix(node)
                val worldMat = FloatArray(16)
                Matrix.multiplyMM(worldMat, 0, parentMat, 0, localMat, 0)

                if (node.has("mesh")) {
                    val meshIdx = node.getInt("mesh")
                    if (meshIdx in 0 until meshesArr.length()) {
                        appendGltfMesh(
                            mesh = meshesArr.getJSONObject(meshIdx),
                            worldMat = worldMat,
                            accessors = accessors,
                            bufferViews = bufferViews,
                            buffers = buffers,
                            out = builder
                        )
                    }
                }
                val children = node.optJSONArray("children")
                if (children != null) {
                    for (c in 0 until children.length()) {
                        traverseNode(children.getInt(c), worldMat)
                    }
                }
            }

            val identity = Math3D.identity()
            if (rootNodes != null && rootNodes.length() > 0) {
                for (i in 0 until rootNodes.length()) {
                    traverseNode(rootNodes.getInt(i), identity)
                }
            } else {
                // Find root nodes (not referenced as children)
                val isChild = BooleanArray(nodes.length())
                for (i in 0 until nodes.length()) {
                    val children = nodes.getJSONObject(i).optJSONArray("children") ?: continue
                    for (c in 0 until children.length()) {
                        val cid = children.getInt(c)
                        if (cid in isChild.indices) isChild[cid] = true
                    }
                }
                for (i in 0 until nodes.length()) {
                    if (!isChild[i]) traverseNode(i, identity)
                }
            }
        }

        // Fallback if nodes yielded nothing
        if (builder.vertexCount == 0) {
            val identity = Math3D.identity()
            for (m in 0 until meshesArr.length()) {
                appendGltfMesh(
                    mesh = meshesArr.getJSONObject(m),
                    worldMat = identity,
                    accessors = accessors,
                    bufferViews = bufferViews,
                    buffers = buffers,
                    out = builder
                )
            }
        }

        return builder
    }

    private fun resolveGltfBuffers(buffersArr: JSONArray?, binChunk: ByteArray?): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        if (buffersArr == null || buffersArr.length() == 0) {
            if (binChunk != null) result.add(binChunk)
            return result
        }
        for (i in 0 until buffersArr.length()) {
            val obj = buffersArr.getJSONObject(i)
            val uri = obj.optString("uri", "")
            val bytes = when {
                uri.isEmpty() && i == 0 && binChunk != null -> binChunk
                uri.startsWith("data:") && uri.contains(";base64,") -> {
                    val b64 = uri.substringAfter(";base64,")
                    Base64.decode(b64, Base64.DEFAULT)
                }
                else -> binChunk ?: ByteArray(0)
            }
            result.add(bytes)
        }
        return result
    }

    private fun gltfNodeMatrix(node: JSONObject): FloatArray {
        val matArr = node.optJSONArray("matrix")
        if (matArr != null && matArr.length() == 16) {
            return FloatArray(16) { idx -> matArr.getDouble(idx).toFloat() }
        }
        val t = node.optJSONArray("translation")
        val r = node.optJSONArray("rotation")
        val s = node.optJSONArray("scale")

        val tx = t?.optDouble(0, 0.0)?.toFloat() ?: 0f
        val ty = t?.optDouble(1, 0.0)?.toFloat() ?: 0f
        val tz = t?.optDouble(2, 0.0)?.toFloat() ?: 0f

        val qx = r?.optDouble(0, 0.0)?.toFloat() ?: 0f
        val qy = r?.optDouble(1, 0.0)?.toFloat() ?: 0f
        val qz = r?.optDouble(2, 0.0)?.toFloat() ?: 0f
        val qw = r?.optDouble(3, 1.0)?.toFloat() ?: 1f

        val sx = s?.optDouble(0, 1.0)?.toFloat() ?: 1f
        val sy = s?.optDouble(1, 1.0)?.toFloat() ?: 1f
        val sz = s?.optDouble(2, 1.0)?.toFloat() ?: 1f

        // Column-major TRS matrix: T * R(quat) * S
        val qLen = sqrt(qx * qx + qy * qy + qz * qz + qw * qw).coerceAtLeast(1e-6f)
        val x = qx / qLen
        val y = qy / qLen
        val z = qz / qLen
        val w = qw / qLen

        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z

        val m = FloatArray(16)
        m[0] = (1f - 2f * (yy + zz)) * sx
        m[1] = (2f * (xy + wz)) * sx
        m[2] = (2f * (xz - wy)) * sx
        m[3] = 0f

        m[4] = (2f * (xy - wz)) * sy
        m[5] = (1f - 2f * (xx + zz)) * sy
        m[6] = (2f * (yz + wx)) * sy
        m[7] = 0f

        m[8] = (2f * (xz + wy)) * sz
        m[9] = (2f * (yz - wx)) * sz
        m[10] = (1f - 2f * (xx + yy)) * sz
        m[11] = 0f

        m[12] = tx
        m[13] = ty
        m[14] = tz
        m[15] = 1f
        return m
    }

    private fun appendGltfMesh(
        mesh: JSONObject,
        worldMat: FloatArray,
        accessors: JSONArray,
        bufferViews: JSONArray?,
        buffers: List<ByteArray>,
        out: RawMeshBuilder
    ) {
        val primitives = mesh.optJSONArray("primitives") ?: return
        val normalMat = FloatArray(16)
        val invMat = FloatArray(16)
        val hasNormalMat = Matrix.invertM(invMat, 0, worldMat, 0)
        if (hasNormalMat) {
            Matrix.transposeM(normalMat, 0, invMat, 0)
        } else {
            System.arraycopy(Math3D.identity(), 0, normalMat, 0, 16)
        }

        for (p in 0 until primitives.length()) {
            val prim = primitives.getJSONObject(p)
            val extensions = prim.optJSONObject("extensions")
            if (extensions != null && extensions.has("KHR_draco_mesh_compression")) {
                throw IllegalArgumentException("Draco-compressed GLB meshes are not supported. Export without Draco compression.")
            }

            val mode = prim.optInt("mode", 4) // 4 = TRIANGLES
            if (mode !in 4..6) continue // skip points/lines primitives

            val attrs = prim.optJSONObject("attributes") ?: continue
            if (!attrs.has("POSITION")) continue

            val posAccessorIdx = attrs.getInt("POSITION")
            val positions = readGltfVec3Accessor(posAccessorIdx, accessors, bufferViews, buffers) ?: continue
            val vertCount = positions.size / 3
            if (vertCount == 0) continue

            val normals = if (attrs.has("NORMAL")) {
                readGltfVec3Accessor(attrs.getInt("NORMAL"), accessors, bufferViews, buffers)
            } else null

            val rawIndices: IntArray = if (prim.has("indices")) {
                readGltfIndicesAccessor(prim.getInt("indices"), accessors, bufferViews, buffers) ?: continue
            } else {
                IntArray(vertCount) { it }
            }

            val triIndices = convertGltfPrimitiveToTriangles(rawIndices, mode)
            if (triIndices.size < 3) continue

            // Transform vertices into world space
            val worldPos = FloatArray(positions.size)
            for (v in 0 until vertCount) {
                val i3 = v * 3
                val px = positions[i3]
                val py = positions[i3 + 1]
                val pz = positions[i3 + 2]
                worldPos[i3] = worldMat[0] * px + worldMat[4] * py + worldMat[8] * pz + worldMat[12]
                worldPos[i3 + 1] = worldMat[1] * px + worldMat[5] * py + worldMat[9] * pz + worldMat[13]
                worldPos[i3 + 2] = worldMat[2] * px + worldMat[6] * py + worldMat[10] * pz + worldMat[14]
            }

            val worldNorm = if (normals != null && normals.size >= positions.size) {
                FloatArray(positions.size).also { outN ->
                    for (v in 0 until vertCount) {
                        val i3 = v * 3
                        val nx = normals[i3]
                        val ny = normals[i3 + 1]
                        val nz = normals[i3 + 2]
                        val tx = normalMat[0] * nx + normalMat[4] * ny + normalMat[8] * nz
                        val ty = normalMat[1] * nx + normalMat[5] * ny + normalMat[9] * nz
                        val tz = normalMat[2] * nx + normalMat[6] * ny + normalMat[10] * nz
                        val l = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-6f)
                        outN[i3] = tx / l
                        outN[i3 + 1] = ty / l
                        outN[i3 + 2] = tz / l
                    }
                }
            } else {
                computeSmoothNormals(worldPos, triIndices)
            }

            val baseVertex = out.vertexCount
            for (v in 0 until vertCount) {
                val i3 = v * 3
                out.addVertex(
                    worldPos[i3], worldPos[i3 + 1], worldPos[i3 + 2],
                    worldNorm[i3], worldNorm[i3 + 1], worldNorm[i3 + 2]
                )
            }
            var t = 0
            while (t + 2 < triIndices.size) {
                val a = triIndices[t]
                val b = triIndices[t + 1]
                val c = triIndices[t + 2]
                if (a in 0 until vertCount && b in 0 until vertCount && c in 0 until vertCount) {
                    out.addTriangle(baseVertex + a, baseVertex + b, baseVertex + c)
                }
                t += 3
            }
        }
    }

    private fun readGltfVec3Accessor(
        accessorIdx: Int,
        accessors: JSONArray,
        bufferViews: JSONArray?,
        buffers: List<ByteArray>
    ): FloatArray? {
        if (accessorIdx !in 0 until accessors.length() || bufferViews == null) return null
        val acc = accessors.getJSONObject(accessorIdx)
        val bvIdx = acc.optInt("bufferView", -1)
        if (bvIdx !in 0 until bufferViews.length()) return null
        val bv = bufferViews.getJSONObject(bvIdx)
        val bufIdx = bv.optInt("buffer", 0)
        val buf = buffers.getOrNull(bufIdx) ?: return null

        val count = acc.optInt("count", 0)
        val compType = acc.optInt("componentType", 5126)
        val accOffset = acc.optInt("byteOffset", 0)
        val bvOffset = bv.optInt("byteOffset", 0)
        val compSize = gltfComponentSize(compType)
        val stride = bv.optInt("byteStride", 0).let { if (it > 0) it else compSize * 3 }
        val normalized = acc.optBoolean("normalized", false)

        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(count * 3)
        val base = bvOffset + accOffset
        for (i in 0 until count) {
            val off = base + i * stride
            if (off + compSize * 3 > buf.size) break
            out[i * 3] = readGltfScalar(bb, off, compType, normalized)
            out[i * 3 + 1] = readGltfScalar(bb, off + compSize, compType, normalized)
            out[i * 3 + 2] = readGltfScalar(bb, off + compSize * 2, compType, normalized)
        }
        return out
    }

    private fun readGltfIndicesAccessor(
        accessorIdx: Int,
        accessors: JSONArray,
        bufferViews: JSONArray?,
        buffers: List<ByteArray>
    ): IntArray? {
        if (accessorIdx !in 0 until accessors.length() || bufferViews == null) return null
        val acc = accessors.getJSONObject(accessorIdx)
        val bvIdx = acc.optInt("bufferView", -1)
        if (bvIdx !in 0 until bufferViews.length()) return null
        val bv = bufferViews.getJSONObject(bvIdx)
        val bufIdx = bv.optInt("buffer", 0)
        val buf = buffers.getOrNull(bufIdx) ?: return null

        val count = acc.optInt("count", 0)
        val compType = acc.optInt("componentType", 5123)
        val accOffset = acc.optInt("byteOffset", 0)
        val bvOffset = bv.optInt("byteOffset", 0)
        val compSize = gltfComponentSize(compType)
        val stride = bv.optInt("byteStride", 0).let { if (it > 0) it else compSize }

        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val out = IntArray(count)
        val base = bvOffset + accOffset
        for (i in 0 until count) {
            val off = base + i * stride
            if (off + compSize > buf.size) break
            out[i] = when (compType) {
                5121 -> bb.get(off).toInt() and 0xFF
                5123 -> bb.getShort(off).toInt() and 0xFFFF
                5125 -> bb.getInt(off)
                5122 -> bb.getShort(off).toInt()
                5120 -> bb.get(off).toInt()
                else -> 0
            }
        }
        return out
    }

    private fun gltfComponentSize(compType: Int): Int = when (compType) {
        5120, 5121 -> 1
        5122, 5123 -> 2
        5125, 5126 -> 4
        else -> 4
    }

    private fun readGltfScalar(bb: ByteBuffer, offset: Int, compType: Int, normalized: Boolean): Float = when (compType) {
        5126 -> bb.getFloat(offset)
        5122 -> {
            val v = bb.getShort(offset).toFloat()
            if (normalized) max(v / 32767f, -1f) else v
        }
        5123 -> {
            val v = (bb.getShort(offset).toInt() and 0xFFFF).toFloat()
            if (normalized) v / 65535f else v
        }
        5120 -> {
            val v = bb.get(offset).toFloat()
            if (normalized) max(v / 127f, -1f) else v
        }
        5121 -> {
            val v = (bb.get(offset).toInt() and 0xFF).toFloat()
            if (normalized) v / 255f else v
        }
        else -> 0f
    }

    private fun convertGltfPrimitiveToTriangles(indices: IntArray, mode: Int): IntArray = when (mode) {
        4 -> indices
        5 -> { // TRIANGLE_STRIP
            val tris = IntList()
            for (i in 0 until indices.size - 2) {
                val a = indices[i]
                val b = indices[i + 1]
                val c = indices[i + 2]
                if (a == b || b == c || a == c) continue
                if (i % 2 == 0) {
                    tris.add(a); tris.add(b); tris.add(c)
                } else {
                    tris.add(a); tris.add(c); tris.add(b)
                }
            }
            tris.toIntArray()
        }
        6 -> { // TRIANGLE_FAN
            val tris = IntList()
            if (indices.isNotEmpty()) {
                val root = indices[0]
                for (i in 1 until indices.size - 1) {
                    tris.add(root); tris.add(indices[i]); tris.add(indices[i + 1])
                }
            }
            tris.toIntArray()
        }
        else -> IntArray(0)
    }

    // -------------------------------------------------------------------------
    // Binary FBX (7.x) Parser
    // -------------------------------------------------------------------------

    private data class FbxNode(
        val name: String,
        val properties: List<Any>,
        val children: List<FbxNode>
    ) {
        fun child(name: String): FbxNode? = children.firstOrNull { it.name == name }
    }

    private class FbxBinaryReader(bytes: ByteArray) {
        private val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        private val size = bytes.size
        private val version: Int
        private val is64Bit: Boolean

        init {
            bb.position(23) // skip 21-byte magic + 2 unknown bytes
            version = bb.int
            is64Bit = version >= 7500
        }

        fun readRootNodes(): List<FbxNode> {
            val roots = ArrayList<FbxNode>()
            while (bb.position() < size) {
                val node = readNode() ?: break
                roots.add(node)
            }
            return roots
        }

        private fun readOffset(): Long = if (is64Bit) bb.long else (bb.int.toLong() and 0xFFFFFFFFL)

        private fun readNode(): FbxNode? {
            val headerSize = if (is64Bit) 25 else 13
            if (bb.position() + headerSize > size) return null

            val endOffset = readOffset()
            val numProperties = readOffset().toInt()
            val propListLen = readOffset()
            val nameLen = bb.get().toInt() and 0xFF

            if (endOffset == 0L && numProperties == 0 && propListLen == 0L && nameLen == 0) {
                return null
            }

            val nameBytes = ByteArray(nameLen)
            bb.get(nameBytes)
            val name = String(nameBytes, Charsets.UTF_8)

            val props = ArrayList<Any>(numProperties.coerceAtLeast(0))
            val propEnd = (bb.position() + propListLen).toInt().coerceAtMost(size)
            for (i in 0 until numProperties) {
                if (bb.position() >= propEnd) break
                props.add(readProperty())
            }
            bb.position(propEnd)

            val children = ArrayList<FbxNode>()
            val endPos = endOffset.toInt().coerceAtMost(size)
            val sentinelSize = if (is64Bit) 25 else 13
            while (bb.position() + sentinelSize <= endPos) {
                val child = readNode() ?: break
                children.add(child)
            }
            if (endPos > bb.position()) {
                bb.position(endPos)
            }
            return FbxNode(name, props, children)
        }

        private fun readProperty(): Any {
            val type = bb.get().toInt().toChar()
            return when (type) {
                'Y' -> bb.short.toInt()
                'C' -> bb.get() != 0.toByte()
                'I' -> bb.int
                'F' -> bb.float
                'D' -> bb.double
                'L' -> bb.long
                'S', 'R' -> {
                    val len = bb.int.coerceAtLeast(0).coerceAtMost(size - bb.position())
                    val arr = ByteArray(len)
                    bb.get(arr)
                    if (type == 'S') String(arr, Charsets.UTF_8) else arr
                }
                'f', 'd', 'i', 'l', 'b' -> readArrayProperty(type)
                else -> Unit
            }
        }

        private fun readArrayProperty(elemType: Char): Any {
            val arrayLen = bb.int.coerceAtLeast(0)
            val encoding = bb.int
            val compressedLen = bb.int.coerceAtLeast(0).coerceAtMost(size - bb.position())
            val elemSize = when (elemType) {
                'd', 'l' -> 8
                'f', 'i' -> 4
                'b' -> 1
                else -> 4
            }
            val rawBytes: ByteArray = if (encoding == 1) {
                val comp = ByteArray(compressedLen)
                bb.get(comp)
                inflateZlib(comp, arrayLen * elemSize)
            } else {
                val expected = (arrayLen * elemSize).coerceAtMost(size - bb.position())
                ByteArray(expected).also { bb.get(it) }
            }
            val dataBb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
            return when (elemType) {
                'd' -> DoubleArray(min(arrayLen, rawBytes.size / 8)) { dataBb.double }
                'f' -> FloatArray(min(arrayLen, rawBytes.size / 4)) { dataBb.float }
                'i' -> IntArray(min(arrayLen, rawBytes.size / 4)) { dataBb.int }
                'l' -> LongArray(min(arrayLen, rawBytes.size / 8)) { dataBb.long }
                'b' -> rawBytes
                else -> Unit
            }
        }

        private fun inflateZlib(compressed: ByteArray, expectedBytes: Int): ByteArray {
            val inflater = Inflater()
            return try {
                inflater.setInput(compressed)
                val out = ByteArrayOutputStream(expectedBytes.coerceIn(64, 8 * 1024 * 1024))
                val buf = ByteArray(16 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buf)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    } else {
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray()
            } finally {
                inflater.end()
            }
        }
    }

    private data class FbxGeometryData(
        val id: Long,
        val vertices: FloatArray,
        val polyIndices: IntArray,
        val normals: FloatArray?,
        val normalIndices: IntArray?,
        val normalMapping: String,
        val normalRef: String
    )

    private fun parseBinaryFbx(bytes: ByteArray): RawMeshBuilder {
        val reader = FbxBinaryReader(bytes)
        val roots = reader.readRootNodes()
        val objectsNode = roots.firstOrNull { it.name == "Objects" }
            ?: throw IllegalArgumentException("FBX file contains no Objects block.")

        val geometries = HashMap<Long, FbxGeometryData>()
        val modelTransforms = HashMap<Long, FloatArray>()
        val geomToModel = HashMap<Long, Long>()
        val modelToParent = HashMap<Long, Long>()

        for (child in objectsNode.children) {
            when (child.name) {
                "Geometry" -> {
                    val subType = child.properties.getOrNull(2) as? String ?: ""
                    if (subType != "Mesh") continue
                    val id = (child.properties.getOrNull(0) as? Number)?.toLong() ?: continue
                    val verts = extractFbxFloatArray(child.child("Vertices")) ?: continue
                    val polyIdx = extractFbxIntArray(child.child("PolygonVertexIndex")) ?: continue

                    val layerNormal = child.child("LayerElementNormal")
                    val mapping = (layerNormal?.child("MappingInformationType")?.properties?.firstOrNull() as? String)
                        ?: "ByPolygonVertex"
                    val refType = (layerNormal?.child("ReferenceInformationType")?.properties?.firstOrNull() as? String)
                        ?: "Direct"
                    val normals = extractFbxFloatArray(layerNormal?.child("Normals"))
                    val normalIndices = extractFbxIntArray(layerNormal?.child("NormalsIndex"))

                    geometries[id] = FbxGeometryData(
                        id = id,
                        vertices = verts,
                        polyIndices = polyIdx,
                        normals = normals,
                        normalIndices = normalIndices,
                        normalMapping = mapping,
                        normalRef = refType
                    )
                }
                "Model" -> {
                    val id = (child.properties.getOrNull(0) as? Number)?.toLong() ?: continue
                    modelTransforms[id] = parseFbxModelTransform(child)
                }
            }
        }

        val connectionsNode = roots.firstOrNull { it.name == "Connections" }
        if (connectionsNode != null) {
            for (c in connectionsNode.children) {
                if (c.name != "C") continue
                val kind = c.properties.getOrNull(0) as? String ?: continue
                if (kind != "OO") continue
                val childId = (c.properties.getOrNull(1) as? Number)?.toLong() ?: continue
                val parentId = (c.properties.getOrNull(2) as? Number)?.toLong() ?: continue
                if (geometries.containsKey(childId) && modelTransforms.containsKey(parentId)) {
                    geomToModel[childId] = parentId
                } else if (modelTransforms.containsKey(childId) && modelTransforms.containsKey(parentId)) {
                    modelToParent[childId] = parentId
                }
            }
        }

        // Convert FBX coordinate system if GlobalSettings UpAxis != Y or ScaleFactor exists
        val upAxis = extractFbxIntSetting(roots, "UpAxis", 1)
        val rootAxisFix = if (upAxis == 2) {
            // Z-up (e.g. Blender/3dsMax FBX) -> Y-up
            Math3D.rotateEulerDeg(Math3D.identity(), -90f, 0f, 0f)
        } else {
            Math3D.identity()
        }

        fun resolveModelWorldMatrix(modelId: Long?, depth: Int = 0): FloatArray {
            if (modelId == null || depth > 32) return rootAxisFix
            val local = modelTransforms[modelId] ?: Math3D.identity()
            val parentWorld = resolveModelWorldMatrix(modelToParent[modelId], depth + 1)
            val out = FloatArray(16)
            Matrix.multiplyMM(out, 0, parentWorld, 0, local, 0)
            return out
        }

        val builder = RawMeshBuilder()
        for ((geomId, geom) in geometries) {
            val worldMat = resolveModelWorldMatrix(geomToModel[geomId])
            appendFbxMesh(
                positions = geom.vertices,
                polyIndices = geom.polyIndices,
                normals = geom.normals,
                normalIndices = geom.normalIndices,
                normalMapping = geom.normalMapping,
                normalRef = geom.normalRef,
                worldMat = worldMat,
                out = builder
            )
        }
        return builder
    }

    private fun extractFbxIntSetting(roots: List<FbxNode>, propName: String, defaultVal: Int): Int {
        val gs = roots.firstOrNull { it.name == "GlobalSettings" } ?: return defaultVal
        val props = gs.child("Properties70") ?: return defaultVal
        for (p in props.children) {
            if (p.name == "P" && p.properties.getOrNull(0) == propName) {
                return (p.properties.getOrNull(4) as? Number)?.toInt() ?: defaultVal
            }
        }
        return defaultVal
    }

    private fun parseFbxModelTransform(modelNode: FbxNode): FloatArray {
        val props = modelNode.child("Properties70") ?: return Math3D.identity()
        var tx = 0f; var ty = 0f; var tz = 0f
        var rx = 0f; var ry = 0f; var rz = 0f
        var sx = 1f; var sy = 1f; var sz = 1f
        for (p in props.children) {
            if (p.name != "P") continue
            val key = p.properties.getOrNull(0) as? String ?: continue
            val x = (p.properties.getOrNull(4) as? Number)?.toFloat() ?: continue
            val y = (p.properties.getOrNull(5) as? Number)?.toFloat() ?: continue
            val z = (p.properties.getOrNull(6) as? Number)?.toFloat() ?: continue
            when (key) {
                "Lcl Translation" -> { tx = x; ty = y; tz = z }
                "Lcl Rotation" -> { rx = x; ry = y; rz = z }
                "Lcl Scaling" -> { sx = x; sy = y; sz = z }
            }
        }
        var m = Math3D.identity()
        m = Math3D.translate(m, tx, ty, tz)
        m = Math3D.rotateEulerDeg(m, rx, ry, rz)
        m = Math3D.scale(m, sx, sy, sz)
        return m
    }

    private fun extractFbxFloatArray(node: FbxNode?): FloatArray? {
        val prop = node?.properties?.firstOrNull() ?: return null
        return when (prop) {
            is FloatArray -> prop
            is DoubleArray -> FloatArray(prop.size) { prop[it].toFloat() }
            else -> null
        }
    }

    private fun extractFbxIntArray(node: FbxNode?): IntArray? {
        val prop = node?.properties?.firstOrNull() ?: return null
        return prop as? IntArray
    }

    // -------------------------------------------------------------------------
    // ASCII FBX Parser
    // -------------------------------------------------------------------------

    private fun parseAsciiFbx(bytes: ByteArray): RawMeshBuilder {
        val text = String(bytes, Charsets.UTF_8)
        val builder = RawMeshBuilder()
        val geomHeaderRegex = Regex("""Geometry:\s*\d+\s*,\s*"[^"]*"\s*,\s*"Mesh"\s*\{""")
        val matches = geomHeaderRegex.findAll(text).toList()

        if (matches.isEmpty()) {
            // Fallback single block scan
            val verts = extractAsciiNumberList(text, "Vertices:")?.toFloatArray()
            val polyIdx = extractAsciiIntList(text, "PolygonVertexIndex:")
            val norms = extractAsciiNumberList(text, "Normals:")?.toFloatArray()
            if (verts != null && polyIdx != null) {
                appendFbxMesh(
                    positions = verts,
                    polyIndices = polyIdx,
                    normals = norms,
                    normalIndices = extractAsciiIntList(text, "NormalsIndex:"),
                    normalMapping = "ByPolygonVertex",
                    normalRef = "Direct",
                    worldMat = Math3D.identity(),
                    out = builder
                )
            }
            return builder
        }

        for (m in matches) {
            val blockStart = m.range.last + 1
            val blockEnd = findMatchingBrace(text, m.range.last) ?: continue
            val block = text.substring(blockStart, blockEnd)
            val verts = extractAsciiNumberList(block, "Vertices:")?.toFloatArray() ?: continue
            val polyIdx = extractAsciiIntList(block, "PolygonVertexIndex:") ?: continue
            val norms = extractAsciiNumberList(block, "Normals:")?.toFloatArray()
            val normIdx = extractAsciiIntList(block, "NormalsIndex:")
            val mapping = if (block.contains("ByVertice")) "ByVertice" else "ByPolygonVertex"
            val refType = if (normIdx != null) "IndexToDirect" else "Direct"

            appendFbxMesh(
                positions = verts,
                polyIndices = polyIdx,
                normals = norms,
                normalIndices = normIdx,
                normalMapping = mapping,
                normalRef = refType,
                worldMat = Math3D.identity(),
                out = builder
            )
        }
        return builder
    }

    private fun findMatchingBrace(text: String, openBraceIdx: Int): Int? {
        var depth = 0
        for (i in openBraceIdx until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return null
    }

    private fun extractAsciiNumberList(block: String, key: String): FloatList? {
        val keyIdx = block.indexOf(key)
        if (keyIdx < 0) return null
        val aIdx = block.indexOf("a:", keyIdx)
        val braceEnd = block.indexOf('}', keyIdx)
        if (aIdx < 0 || braceEnd < 0 || aIdx > braceEnd) return null

        val out = FloatList()
        var i = aIdx + 2
        while (i < braceEnd) {
            while (i < braceEnd && (block[i].isWhitespace() || block[i] == ',')) i++
            if (i >= braceEnd) break
            val start = i
            while (i < braceEnd && !block[i].isWhitespace() && block[i] != ',') i++
            val token = block.substring(start, i)
            val f = token.toFloatOrNull()
            if (f != null) out.add(f)
        }
        return out
    }

    private fun extractAsciiIntList(block: String, key: String): IntArray? {
        val keyIdx = block.indexOf(key)
        if (keyIdx < 0) return null
        val aIdx = block.indexOf("a:", keyIdx)
        val braceEnd = block.indexOf('}', keyIdx)
        if (aIdx < 0 || braceEnd < 0 || aIdx > braceEnd) return null

        val out = IntList()
        var i = aIdx + 2
        while (i < braceEnd) {
            while (i < braceEnd && (block[i].isWhitespace() || block[i] == ',')) i++
            if (i >= braceEnd) break
            val start = i
            while (i < braceEnd && !block[i].isWhitespace() && block[i] != ',') i++
            val token = block.substring(start, i)
            val v = token.toIntOrNull()
            if (v != null) out.add(v)
        }
        return out.toIntArray()
    }

    // -------------------------------------------------------------------------
    // FBX Polygon Triangulation & Normal Resolution
    // -------------------------------------------------------------------------

    private fun appendFbxMesh(
        positions: FloatArray,
        polyIndices: IntArray,
        normals: FloatArray?,
        normalIndices: IntArray?,
        normalMapping: String,
        normalRef: String,
        worldMat: FloatArray,
        out: RawMeshBuilder
    ) {
        val vertCount = positions.size / 3
        if (vertCount == 0 || polyIndices.isEmpty()) return

        val normalMat = FloatArray(16)
        val invMat = FloatArray(16)
        if (Matrix.invertM(invMat, 0, worldMat, 0)) {
            Matrix.transposeM(normalMat, 0, invMat, 0)
        } else {
            System.arraycopy(Math3D.identity(), 0, normalMat, 0, 16)
        }

        fun transformPoint(idx: Int): Vec3 {
            val i3 = idx * 3
            val x = positions[i3]
            val y = positions[i3 + 1]
            val z = positions[i3 + 2]
            return Vec3(
                worldMat[0] * x + worldMat[4] * y + worldMat[8] * z + worldMat[12],
                worldMat[1] * x + worldMat[5] * y + worldMat[9] * z + worldMat[13],
                worldMat[2] * x + worldMat[6] * y + worldMat[10] * z + worldMat[14]
            )
        }

        fun resolveFbxNormal(polyVertSlot: Int, vertIdx: Int): Vec3? {
            if (normals == null) return null
            val lookupSlot = when {
                normalMapping.contains("ByVertice", ignoreCase = true) -> vertIdx
                normalMapping.contains("ByPolygonVertex", ignoreCase = true) -> polyVertSlot
                else -> polyVertSlot
            }
            val nIdx = if (normalRef.contains("Index", ignoreCase = true) && normalIndices != null) {
                normalIndices.getOrNull(lookupSlot) ?: return null
            } else {
                lookupSlot
            }
            val i3 = nIdx * 3
            if (i3 < 0 || i3 + 2 >= normals.size) return null
            val nx = normals[i3]
            val ny = normals[i3 + 1]
            val nz = normals[i3 + 2]
            val tx = normalMat[0] * nx + normalMat[4] * ny + normalMat[8] * nz
            val ty = normalMat[1] * nx + normalMat[5] * ny + normalMat[9] * nz
            val tz = normalMat[2] * nx + normalMat[6] * ny + normalMat[10] * nz
            val len = sqrt(tx * tx + ty * ty + tz * tz)
            return if (len > 1e-6f) Vec3(tx / len, ty / len, tz / len) else null
        }

        val ringVerts = IntList()
        val ringSlots = IntList()

        for (slot in polyIndices.indices) {
            val rawIdx = polyIndices[slot]
            val isEnd = rawIdx < 0
            val vIdx = if (isEnd) rawIdx.inv() else rawIdx
            ringVerts.add(vIdx)
            ringSlots.add(slot)

            if (isEnd) {
                val count = ringVerts.size
                if (count >= 3) {
                    val v0 = ringVerts[0]
                    val s0 = ringSlots[0]
                    for (i in 1 until count - 1) {
                        val v1 = ringVerts[i]
                        val s1 = ringSlots[i]
                        val v2 = ringVerts[i + 1]
                        val s2 = ringSlots[i + 1]
                        if (v0 !in 0 until vertCount || v1 !in 0 until vertCount || v2 !in 0 until vertCount) continue

                        val p0 = transformPoint(v0)
                        val p1 = transformPoint(v1)
                        val p2 = transformPoint(v2)

                        val e1 = p1 - p0
                        val e2 = p2 - p0
                        val faceN = e1.cross(e2).normalized()

                        val n0 = resolveFbxNormal(s0, v0) ?: faceN
                        val n1 = resolveFbxNormal(s1, v1) ?: faceN
                        val n2 = resolveFbxNormal(s2, v2) ?: faceN

                        val a = out.addVertex(p0.x, p0.y, p0.z, n0.x, n0.y, n0.z)
                        val b = out.addVertex(p1.x, p1.y, p1.z, n1.x, n1.y, n1.z)
                        val c = out.addVertex(p2.x, p2.y, p2.z, n2.x, n2.y, n2.z)
                        out.addTriangle(a, b, c)
                    }
                }
                ringVerts.clear()
                ringSlots.clear()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Geometry Normalization & Primitive Helpers
    // -------------------------------------------------------------------------

    private fun computeSmoothNormals(positions: FloatArray, triIndices: IntArray): FloatArray {
        val vertCount = positions.size / 3
        val normals = FloatArray(positions.size)
        var t = 0
        while (t + 2 < triIndices.size) {
            val ia = triIndices[t]
            val ib = triIndices[t + 1]
            val ic = triIndices[t + 2]
            t += 3
            if (ia !in 0 until vertCount || ib !in 0 until vertCount || ic !in 0 until vertCount) continue
            val ax = positions[ia * 3]; val ay = positions[ia * 3 + 1]; val az = positions[ia * 3 + 2]
            val bx = positions[ib * 3]; val by = positions[ib * 3 + 1]; val bz = positions[ib * 3 + 2]
            val cx = positions[ic * 3]; val cy = positions[ic * 3 + 1]; val cz = positions[ic * 3 + 2]
            val ux = bx - ax; val uy = by - ay; val uz = bz - az
            val vx = cx - ax; val vy = cy - ay; val vz = cz - az
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            normals[ia * 3] += nx; normals[ia * 3 + 1] += ny; normals[ia * 3 + 2] += nz
            normals[ib * 3] += nx; normals[ib * 3 + 1] += ny; normals[ib * 3 + 2] += nz
            normals[ic * 3] += nx; normals[ic * 3 + 1] += ny; normals[ic * 3 + 2] += nz
        }
        for (v in 0 until vertCount) {
            val i3 = v * 3
            val l = sqrt(
                normals[i3] * normals[i3] +
                    normals[i3 + 1] * normals[i3 + 1] +
                    normals[i3 + 2] * normals[i3 + 2]
            )
            if (l > 1e-6f) {
                normals[i3] /= l; normals[i3 + 1] /= l; normals[i3 + 2] /= l
            } else {
                normals[i3] = 0f; normals[i3 + 1] = 1f; normals[i3 + 2] = 0f
            }
        }
        return normals
    }

    private fun finalizeAsset(
        name: String,
        format: ModelFormat,
        builder: RawMeshBuilder,
        sourceSizeBytes: Long,
        isBundled: Boolean = false,
        assetPath: String? = null,
        stableId: String? = null
    ): ImportedMeshAsset {
        val verts = builder.toVertexFloatArray()
        val idx = builder.toIndexIntArray()
        val vertCount = verts.size / 6

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY

        for (v in 0 until vertCount) {
            val o = v * 6
            val x = if (verts[o].isFinite()) verts[o] else 0f
            val y = if (verts[o + 1].isFinite()) verts[o + 1] else 0f
            val z = if (verts[o + 2].isFinite()) verts[o + 2] else 0f
            verts[o] = x; verts[o + 1] = y; verts[o + 2] = z
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (z < minZ) minZ = z
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            if (z > maxZ) maxZ = z
        }

        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        val spanX = (maxX - minX).coerceAtLeast(1e-4f)
        val spanY = (maxY - minY).coerceAtLeast(1e-4f)
        val spanZ = (maxZ - minZ).coerceAtLeast(1e-4f)
        val maxSpan = max(spanX, max(spanY, spanZ))
        val targetMaxSize = 1.35f
        val normScale = targetMaxSize / maxSpan

        for (v in 0 until vertCount) {
            val o = v * 6
            verts[o] = (verts[o] - cx) * normScale
            verts[o + 1] = (verts[o + 1] - cy) * normScale
            verts[o + 2] = (verts[o + 2] - cz) * normScale

            val nx = if (verts[o + 3].isFinite()) verts[o + 3] else 0f
            val ny = if (verts[o + 4].isFinite()) verts[o + 4] else 1f
            val nz = if (verts[o + 5].isFinite()) verts[o + 5] else 0f
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            verts[o + 3] = nx / nLen
            verts[o + 4] = ny / nLen
            verts[o + 5] = nz / nLen
        }

        val hx = (spanX * 0.5f * normScale).coerceAtLeast(0.08f)
        val hy = (spanY * 0.5f * normScale).coerceAtLeast(0.08f)
        val hz = (spanZ * 0.5f * normScale).coerceAtLeast(0.08f)

        val meshData = MeshData(
            vertices = verts,
            indices = ShortArray(0),
            isLines = false,
            intIndices = idx
        )

        return ImportedMeshAsset(
            id = stableId ?: "mesh_${UUID.randomUUID().toString().take(8)}",
            name = name,
            format = format,
            meshData = meshData,
            halfExtents = Vec3(hx, hy, hz),
            restingY = hy,
            vertexCount = vertCount,
            triangleCount = idx.size / 3,
            sourceSizeBytes = sourceSizeBytes,
            isBundled = isBundled,
            assetPath = assetPath
        )
    }

    private class RawMeshBuilder {
        private val verts = FloatList(2048)
        private val indices = IntList(2048)

        val vertexCount: Int
            get() = verts.size / 6

        val indexCount: Int
            get() = indices.size

        fun addVertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float): Int {
            val idx = verts.size / 6
            verts.add(x); verts.add(y); verts.add(z)
            verts.add(nx); verts.add(ny); verts.add(nz)
            return idx
        }

        fun addTriangle(a: Int, b: Int, c: Int) {
            indices.add(a); indices.add(b); indices.add(c)
        }

        fun toVertexFloatArray(): FloatArray = verts.toFloatArray()
        fun toIndexIntArray(): IntArray = indices.toIntArray()
    }

    private class FloatList(initialCapacity: Int = 256) {
        private var data = FloatArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }

    private class IntList(initialCapacity: Int = 256) {
        private var data = IntArray(initialCapacity)
        var size: Int = 0
            private set

        fun add(value: Int) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        operator fun get(index: Int): Int = data[index]

        fun clear() {
            size = 0
        }

        fun toIntArray(): IntArray = data.copyOf(size)
    }
}
