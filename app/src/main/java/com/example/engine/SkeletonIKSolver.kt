package com.example.engine

import com.example.model.CharacterEntity
import com.example.model.JointId
import com.example.model.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object SkeletonIKSolver {

    fun solveDrag(
        ch: CharacterEntity,
        built: BuiltCharacterScene,
        draggedJoint: JointId,
        targetWorldPos: Vec3,
        prevWorldPos: Vec3
    ): CharacterEntity {
        if (ch.locked) return ch

        return when (draggedJoint) {
            JointId.PELVIS -> {
                val delta = targetWorldPos - prevWorldPos
                val nextPelvisY = (ch.pelvisOffsetY + delta.y / ch.scale.coerceAtLeast(0.2f))
                    .coerceIn(-0.55f, 0.72f)
                val nextPos = Vec3(
                    (ch.position.x + delta.x).coerceIn(-6f, 6f),
                    ch.position.y,
                    (ch.position.z + delta.z).coerceIn(-6f, 6f)
                )
                ch.copy(position = nextPos, pelvisOffsetY = nextPelvisY)
            }

            JointId.L_HAND -> solveTwoBoneLimb(ch, built, isArm = true, isLeft = true, targetWorld = targetWorldPos)
            JointId.R_HAND -> solveTwoBoneLimb(ch, built, isArm = true, isLeft = false, targetWorld = targetWorldPos)
            JointId.L_FOOT -> solveTwoBoneLimb(ch, built, isArm = false, isLeft = true, targetWorld = targetWorldPos)
            JointId.R_FOOT -> solveTwoBoneLimb(ch, built, isArm = false, isLeft = false, targetWorld = targetWorldPos)

            JointId.L_FOREARM -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.L_UPPER_ARM,
                parentJoint = JointId.L_SHOULDER,
                effectorJoint = JointId.L_FOREARM,
                targetWorld = targetWorldPos,
                minLimit = Vec3(-170f, -135f, -165f),
                maxLimit = Vec3(120f, 135f, 80f)
            )
            JointId.R_FOREARM -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.R_UPPER_ARM,
                parentJoint = JointId.R_SHOULDER,
                effectorJoint = JointId.R_FOREARM,
                targetWorld = targetWorldPos,
                minLimit = Vec3(-170f, -135f, -80f),
                maxLimit = Vec3(120f, 135f, 165f)
            )

            JointId.L_SHIN -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.L_THIGH,
                parentJoint = JointId.PELVIS,
                effectorJoint = JointId.L_SHIN,
                targetWorld = targetWorldPos,
                minLimit = Vec3(-140f, -65f, -85f),
                maxLimit = Vec3(85f, 65f, 35f)
            )
            JointId.R_SHIN -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.R_THIGH,
                parentJoint = JointId.PELVIS,
                effectorJoint = JointId.R_SHIN,
                targetWorld = targetWorldPos,
                minLimit = Vec3(-140f, -65f, -35f),
                maxLimit = Vec3(85f, 65f, 85f)
            )

            JointId.HEAD -> solveHeadChain(ch, built, targetWorldPos)
            JointId.CHEST -> solveTorsoChain(ch, built, targetWorldPos, isChest = true)
            JointId.SPINE -> solveTorsoChain(ch, built, targetWorldPos, isChest = false)

            JointId.L_SHOULDER -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.L_SHOULDER,
                parentJoint = JointId.CHEST,
                effectorJoint = JointId.L_FOREARM,
                targetWorld = targetWorldPos,
                damping = 0.55f,
                minLimit = Vec3(-30f, -35f, -45f),
                maxLimit = Vec3(30f, 35f, 35f)
            )
            JointId.R_SHOULDER -> solveSingleBoneAim(
                ch = ch,
                built = built,
                drivenJoint = JointId.R_SHOULDER,
                parentJoint = JointId.CHEST,
                effectorJoint = JointId.R_FOREARM,
                targetWorld = targetWorldPos,
                damping = 0.55f,
                minLimit = Vec3(-30f, -35f, -35f),
                maxLimit = Vec3(30f, 35f, 45f)
            )

            else -> ch
        }
    }

    private fun solveTwoBoneLimb(
        ch: CharacterEntity,
        built: BuiltCharacterScene,
        isArm: Boolean,
        isLeft: Boolean,
        targetWorld: Vec3
    ): CharacterEntity {
        val side = if (isLeft) -1f else 1f
        val parentJoint = if (isArm) {
            if (isLeft) JointId.L_SHOULDER else JointId.R_SHOULDER
        } else {
            JointId.PELVIS
        }
        val upperId = if (isArm) {
            if (isLeft) JointId.L_UPPER_ARM else JointId.R_UPPER_ARM
        } else {
            if (isLeft) JointId.L_THIGH else JointId.R_THIGH
        }
        val midId = if (isArm) {
            if (isLeft) JointId.L_FOREARM else JointId.R_FOREARM
        } else {
            if (isLeft) JointId.L_SHIN else JointId.R_SHIN
        }
        val endId = if (isArm) {
            if (isLeft) JointId.L_HAND else JointId.R_HAND
        } else {
            if (isLeft) JointId.L_FOOT else JointId.R_FOOT
        }

        val parentMat = built.jointTransforms[parentJoint] ?: return ch
        val upperMat = built.jointTransforms[upperId] ?: return ch
        val midMat = built.jointTransforms[midId] ?: return ch
        val endMat = built.jointTransforms[endId] ?: return ch

        val s = Math3D.transformPoint(upperMat, Vec3())
        val eCur = Math3D.transformPoint(midMat, Vec3())
        val wCur = Math3D.transformPoint(endMat, Vec3())

        val l1 = (eCur - s).length().coerceAtLeast(0.05f)
        val l2 = (wCur - eCur).length().coerceAtLeast(0.05f)

        val toTarget = targetWorld - s
        val rawDist = toTarget.length()
        if (rawDist < 1e-4f) return ch
        val dir = toTarget * (1f / rawDist)

        val d = rawDist.coerceIn(abs(l1 - l2) + 0.02f, l1 + l2 - 0.002f)
        val cosGamma = ((l1 * l1 + l2 * l2 - d * d) / (2f * l1 * l2)).coerceIn(-1f, 1f)
        val gammaDeg = acos(cosGamma) * 180f / PI.toFloat()
        val flexDeg = (180f - gammaDeg).coerceIn(2f, 152f)
        val flexRad = flexDeg * PI.toFloat() / 180f

        val uRest = (built.restBoneDirs[upperId] ?: Vec3(0f, -1f, 0f)).normalized()
        val fRest = (built.restBoneDirs[midId] ?: Vec3(0f, -1f, 0f)).normalized()
        val desiredBendEnd = if (isArm) Vec3(0f, 0f, 1f) else Vec3(0f, 0f, -1f)
        var hingeLocal = fRest.cross(desiredBendEnd)
        if (hingeLocal.length() < 1e-3f) {
            hingeLocal = Vec3(if (isArm) -1f else 1f, 0f, 0f)
        } else {
            hingeLocal = hingeLocal.normalized()
        }

        val midRotMat = Mat3.fromAxisAngle(hingeLocal, flexRad)
        val midEuler = midRotMat.toEulerYXZDeg()
        val fBent = midRotMat * fRest
        val wLocal = (uRest * l1 + fBent * l2).normalized()

        // Preserve existing hinge axis gently blended with natural anatomical pole
        var localH = hingeLocal - wLocal * hingeLocal.dot(wLocal)
        if (localH.length() < 1e-4f) {
            val fallback = if (abs(wLocal.y) < 0.9f) Vec3(0f, 1f, 0f) else Vec3(1f, 0f, 0f)
            localH = fallback.cross(wLocal)
        }
        localH = localH.normalized()
        val localPerp = localH.cross(wLocal).normalized()

        val curH = (Mat3.fromGlMatrix4(upperMat) * localH).normalized()
        val bodyRefMat = built.jointTransforms[if (isArm) JointId.CHEST else JointId.PELVIS] ?: parentMat
        val bodyFwd = Math3D.transformDir(bodyRefMat, Vec3(0f, 0f, 1f))
        val bodySide = Math3D.transformDir(bodyRefMat, Vec3(side, 0f, 0f))

        val hintH = if (isArm) {
            val elbowBack = (bodyFwd * -0.85f + bodySide * 0.28f).normalized()
            elbowBack.cross(dir)
        } else {
            val kneeFwd = (bodyFwd * 0.90f + bodySide * 0.14f).normalized()
            kneeFwd.cross(dir)
        }

        val hintHNorm = if (hintH.length() > 0.04f) hintH.normalized() else curH
        val rawWorldH = if (curH.dot(hintHNorm) > -0.25f) {
            curH * 0.78f + hintHNorm * 0.22f
        } else {
            curH
        }

        var worldH = rawWorldH - dir * rawWorldH.dot(dir)
        if (worldH.length() < 1e-4f) {
            worldH = hintHNorm - dir * hintHNorm.dot(dir)
        }
        if (worldH.length() < 1e-4f) {
            val fallback = if (abs(dir.y) < 0.9f) Vec3(0f, 1f, 0f) else Vec3(1f, 0f, 0f)
            worldH = fallback.cross(dir)
        }
        worldH = worldH.normalized()
        val worldPerp = worldH.cross(dir).normalized()

        val bWorld = Mat3.fromColumns(worldH, dir, worldPerp)
        val bLocal = Mat3.fromColumns(localH, wLocal, localPerp)
        val worldRot = bWorld * bLocal.transposed()

        val parentRot = Mat3.fromGlMatrix4(parentMat)
        val localRot = parentRot.transposed() * worldRot
        val upperEuler = localRot.toEulerYXZDeg()

        val updated = ch.jointRotations.toMutableMap().apply {
            put(upperId, upperEuler)
            put(midId, midEuler)
        }
        return ch.copy(jointRotations = updated)
    }

    private fun solveSingleBoneAim(
        ch: CharacterEntity,
        built: BuiltCharacterScene,
        drivenJoint: JointId,
        parentJoint: JointId,
        effectorJoint: JointId,
        targetWorld: Vec3,
        damping: Float = 1.0f,
        minLimit: Vec3? = null,
        maxLimit: Vec3? = null
    ): CharacterEntity {
        val parentMat = built.jointTransforms[parentJoint] ?: return ch
        val jointMat = built.jointTransforms[drivenJoint] ?: return ch
        val effectorMat = built.jointTransforms[effectorJoint] ?: return ch

        val jPos = Math3D.transformPoint(jointMat, Vec3())
        val ePos = Math3D.transformPoint(effectorMat, Vec3())

        val nextEuler = computeAimEuler(
            parentMat = parentMat,
            jointMat = jointMat,
            jointPos = jPos,
            effectorPos = ePos,
            targetWorld = targetWorld,
            damping = damping,
            minLimit = minLimit,
            maxLimit = maxLimit
        ) ?: return ch

        val updated = ch.jointRotations.toMutableMap().apply {
            put(drivenJoint, nextEuler)
        }
        return ch.copy(jointRotations = updated)
    }

    private fun solveHeadChain(
        ch: CharacterEntity,
        built: BuiltCharacterScene,
        targetWorld: Vec3
    ): CharacterEntity {
        val chestMat = built.jointTransforms[JointId.CHEST] ?: return ch
        val neckMat = built.jointTransforms[JointId.NECK] ?: return ch
        val headMat = built.jointTransforms[JointId.HEAD] ?: return ch
        val spineMat = built.jointTransforms[JointId.SPINE] ?: return ch

        val headTip = built.headCenter
        val updated = ch.jointRotations.toMutableMap()

        // Slight chest follow for deep reaches
        computeAimEuler(
            parentMat = spineMat,
            jointMat = chestMat,
            jointPos = Math3D.transformPoint(chestMat, Vec3()),
            effectorPos = headTip,
            targetWorld = targetWorld,
            damping = 0.22f,
            minLimit = Vec3(-40f, -45f, -35f),
            maxLimit = Vec3(45f, 45f, 35f)
        )?.let { updated[JointId.CHEST] = it }

        // Neck & head tilt/turn toward target
        computeAimEuler(
            parentMat = chestMat,
            jointMat = neckMat,
            jointPos = Math3D.transformPoint(neckMat, Vec3()),
            effectorPos = headTip,
            targetWorld = targetWorld,
            damping = 0.45f,
            minLimit = Vec3(-35f, -45f, -30f),
            maxLimit = Vec3(35f, 45f, 30f)
        )?.let { updated[JointId.NECK] = it }

        computeAimEuler(
            parentMat = neckMat,
            jointMat = headMat,
            jointPos = Math3D.transformPoint(headMat, Vec3()),
            effectorPos = headTip,
            targetWorld = targetWorld,
            damping = 0.65f,
            minLimit = Vec3(-45f, -55f, -35f),
            maxLimit = Vec3(45f, 55f, 35f)
        )?.let { updated[JointId.HEAD] = it }

        return ch.copy(jointRotations = updated)
    }

    private fun solveTorsoChain(
        ch: CharacterEntity,
        built: BuiltCharacterScene,
        targetWorld: Vec3,
        isChest: Boolean
    ): CharacterEntity {
        val pelvisMat = built.jointTransforms[JointId.PELVIS] ?: return ch
        val spineMat = built.jointTransforms[JointId.SPINE] ?: return ch
        val chestMat = built.jointTransforms[JointId.CHEST] ?: return ch
        val neckMat = built.jointTransforms[JointId.NECK] ?: return ch

        val chestTop = Math3D.transformPoint(neckMat, Vec3())
        val chestMid = Math3D.transformPoint(chestMat, Vec3())
        val updated = ch.jointRotations.toMutableMap()

        if (isChest) {
            computeAimEuler(
                parentMat = pelvisMat,
                jointMat = spineMat,
                jointPos = Math3D.transformPoint(spineMat, Vec3()),
                effectorPos = chestTop,
                targetWorld = targetWorld,
                damping = 0.58f,
                minLimit = Vec3(-45f, -45f, -38f),
                maxLimit = Vec3(55f, 45f, 38f)
            )?.let { updated[JointId.SPINE] = it }

            computeAimEuler(
                parentMat = spineMat,
                jointMat = chestMat,
                jointPos = chestMid,
                effectorPos = chestTop,
                targetWorld = targetWorld,
                damping = 0.48f,
                minLimit = Vec3(-40f, -45f, -35f),
                maxLimit = Vec3(50f, 45f, 35f)
            )?.let { updated[JointId.CHEST] = it }
        } else {
            computeAimEuler(
                parentMat = pelvisMat,
                jointMat = spineMat,
                jointPos = Math3D.transformPoint(spineMat, Vec3()),
                effectorPos = chestMid,
                targetWorld = targetWorld,
                damping = 0.72f,
                minLimit = Vec3(-45f, -45f, -38f),
                maxLimit = Vec3(55f, 45f, 38f)
            )?.let { updated[JointId.SPINE] = it }
        }

        return ch.copy(jointRotations = updated)
    }

    private fun computeAimEuler(
        parentMat: FloatArray,
        jointMat: FloatArray,
        jointPos: Vec3,
        effectorPos: Vec3,
        targetWorld: Vec3,
        damping: Float,
        minLimit: Vec3? = null,
        maxLimit: Vec3? = null
    ): Vec3? {
        val u = effectorPos - jointPos
        val v = targetWorld - jointPos
        if (u.length() < 0.02f || v.length() < 0.02f) return null

        val uNorm = u.normalized()
        val vNorm = v.normalized()
        val dot = uNorm.dot(vNorm).coerceIn(-1f, 1f)
        val angleRad = acos(dot) * damping
        if (angleRad < 1e-4f) return null

        val axis = uNorm.cross(vNorm)
        if (axis.length() < 1e-5f) return null

        val deltaWorld = Mat3.fromAxisAngle(axis.normalized(), angleRad)
        val curWorld = Mat3.fromGlMatrix4(jointMat)
        val parentRot = Mat3.fromGlMatrix4(parentMat)
        val nextLocal = parentRot.transposed() * (deltaWorld * curWorld)
        val euler = nextLocal.toEulerYXZDeg()

        return if (minLimit != null && maxLimit != null) {
            Vec3(
                euler.x.coerceIn(minLimit.x, maxLimit.x),
                euler.y.coerceIn(minLimit.y, maxLimit.y),
                euler.z.coerceIn(minLimit.z, maxLimit.z)
            )
        } else {
            euler
        }
    }

    private class Mat3(
        val m00: Float, val m01: Float, val m02: Float,
        val m10: Float, val m11: Float, val m12: Float,
        val m20: Float, val m21: Float, val m22: Float
    ) {
        operator fun times(o: Mat3): Mat3 = Mat3(
            m00 * o.m00 + m01 * o.m10 + m02 * o.m20,
            m00 * o.m01 + m01 * o.m11 + m02 * o.m21,
            m00 * o.m02 + m01 * o.m12 + m02 * o.m22,

            m10 * o.m00 + m11 * o.m10 + m12 * o.m20,
            m10 * o.m01 + m11 * o.m11 + m12 * o.m21,
            m10 * o.m02 + m11 * o.m12 + m12 * o.m22,

            m20 * o.m00 + m21 * o.m10 + m22 * o.m20,
            m20 * o.m01 + m21 * o.m11 + m22 * o.m21,
            m20 * o.m02 + m21 * o.m12 + m22 * o.m22
        )

        operator fun times(v: Vec3): Vec3 = Vec3(
            m00 * v.x + m01 * v.y + m02 * v.z,
            m10 * v.x + m11 * v.y + m12 * v.z,
            m20 * v.x + m21 * v.y + m22 * v.z
        )

        fun transposed(): Mat3 = Mat3(
            m00, m10, m20,
            m01, m11, m21,
            m02, m12, m22
        )

        fun toEulerYXZDeg(): Vec3 {
            val sinX = (-m12).coerceIn(-1f, 1f)
            val rx = kotlin.math.asin(sinX)
            val cosX = cos(rx)
            val ry: Float
            val rz: Float
            if (abs(cosX) > 1e-4f) {
                ry = atan2(m02, m22)
                rz = atan2(m10, m11)
            } else {
                ry = atan2(-m20, m00)
                rz = 0f
            }
            val rad2Deg = 180f / PI.toFloat()
            return Vec3(rx * rad2Deg, ry * rad2Deg, rz * rad2Deg)
        }

        companion object {
            fun fromColumns(c0: Vec3, c1: Vec3, c2: Vec3): Mat3 = Mat3(
                c0.x, c1.x, c2.x,
                c0.y, c1.y, c2.y,
                c0.z, c1.z, c2.z
            )

            fun fromGlMatrix4(m: FloatArray): Mat3 {
                val c0 = normalizeCol(m[0], m[1], m[2])
                val c1 = normalizeCol(m[4], m[5], m[6])
                val c2 = normalizeCol(m[8], m[9], m[10])
                return fromColumns(c0, c1, c2)
            }

            fun fromAxisAngle(axis: Vec3, angleRad: Float): Mat3 {
                val c = cos(angleRad)
                val s = sin(angleRad)
                val t = 1f - c
                val x = axis.x
                val y = axis.y
                val z = axis.z
                return Mat3(
                    t * x * x + c, t * x * y - s * z, t * x * z + s * y,
                    t * x * y + s * z, t * y * y + c, t * y * z - s * x,
                    t * x * z - s * y, t * y * z + s * x, t * z * z + c
                )
            }

            private fun normalizeCol(x: Float, y: Float, z: Float): Vec3 {
                val len = sqrt(x * x + y * y + z * z)
                return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else Vec3(0f, 1f, 0f)
            }
        }
    }
}
