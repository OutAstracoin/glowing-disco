package com.example.model

/**
 * Per-axis rotation lock flags for a single skeleton joint.
 * Locked axes remain frozen during IK solving, gizmo rotation, and manual slider adjustments.
 */
data class JointAxisLock(
    val x: Boolean = false,
    val y: Boolean = false,
    val z: Boolean = false
) {
    val allLocked: Boolean get() = x && y && z
    val anyLocked: Boolean get() = x || y || z

    fun isLocked(axis: Int): Boolean = when (axis) {
        0 -> x
        1 -> y
        else -> z
    }

    fun toggle(axis: Int): JointAxisLock = when (axis) {
        0 -> copy(x = !x)
        1 -> copy(y = !y)
        else -> copy(z = !z)
    }

    fun apply(previous: Vec3, candidate: Vec3): Vec3 = Vec3(
        if (x) previous.x else candidate.x,
        if (y) previous.y else candidate.y,
        if (z) previous.z else candidate.z
    )
}

/**
 * Anatomical Euler (YXZ degrees) rotation constraints for all 19 skeleton joints.
 * Supports both built-in human range defaults and per-character custom overrides.
 */
data class JointLimit(
    val min: Vec3,
    val max: Vec3
) {
    fun normalized(): JointLimit = JointLimit(
        min = Vec3(
            minOf(min.x, max.x).coerceIn(-180f, 180f),
            minOf(min.y, max.y).coerceIn(-180f, 180f),
            minOf(min.z, max.z).coerceIn(-180f, 180f)
        ),
        max = Vec3(
            maxOf(min.x, max.x).coerceIn(-180f, 180f),
            maxOf(min.y, max.y).coerceIn(-180f, 180f),
            maxOf(min.z, max.z).coerceIn(-180f, 180f)
        )
    )

    fun clamp(euler: Vec3): Vec3 {
        val n = normalized()
        return Vec3(
            euler.x.coerceIn(n.min.x, n.max.x),
            euler.y.coerceIn(n.min.y, n.max.y),
            euler.z.coerceIn(n.min.z, n.max.z)
        )
    }

    fun axisRange(axis: Int): ClosedFloatingPointRange<Float> {
        val n = normalized()
        return when (axis) {
            0 -> n.min.x..n.max.x
            1 -> n.min.y..n.max.y
            else -> n.min.z..n.max.z
        }
    }

    fun withAxisRange(axis: Int, minDeg: Float, maxDeg: Float): JointLimit {
        val lo = minOf(minDeg, maxDeg).coerceIn(-180f, 180f)
        val hi = maxOf(minDeg, maxDeg).coerceIn(-180f, 180f)
        return when (axis) {
            0 -> copy(min = min.copy(x = lo), max = max.copy(x = hi))
            1 -> copy(min = min.copy(y = lo), max = max.copy(y = hi))
            else -> copy(min = min.copy(z = lo), max = max.copy(z = hi))
        }
    }

    fun isNearLimit(euler: Vec3, marginDeg: Float = 1.5f): Boolean {
        val n = normalized()
        return euler.x <= n.min.x + marginDeg || euler.x >= n.max.x - marginDeg ||
            euler.y <= n.min.y + marginDeg || euler.y >= n.max.y - marginDeg ||
            euler.z <= n.min.z + marginDeg || euler.z >= n.max.z - marginDeg
    }
}

object JointConstraints {
    private val limits: Map<JointId, JointLimit> = mapOf(
        // Root / Torso
        JointId.PELVIS to JointLimit(Vec3(-75f, -180f, -50f), Vec3(75f, 180f, 50f)),
        JointId.SPINE to JointLimit(Vec3(-40f, -45f, -35f), Vec3(55f, 45f, 35f)),
        JointId.CHEST to JointLimit(Vec3(-35f, -45f, -30f), Vec3(45f, 45f, 30f)),
        JointId.NECK to JointLimit(Vec3(-35f, -45f, -30f), Vec3(35f, 45f, 30f)),
        JointId.HEAD to JointLimit(Vec3(-45f, -65f, -35f), Vec3(45f, 65f, 35f)),

        // Left Arm (mirrored Z limits vs Right Arm)
        JointId.L_SHOULDER to JointLimit(Vec3(-28f, -32f, -42f), Vec3(28f, 32f, 28f)),
        JointId.L_UPPER_ARM to JointLimit(Vec3(-170f, -110f, -165f), Vec3(95f, 110f, 65f)),
        JointId.L_FOREARM to JointLimit(Vec3(-148f, -85f, -18f), Vec3(6f, 85f, 18f)),
        JointId.L_HAND to JointLimit(Vec3(-75f, -40f, -35f), Vec3(75f, 40f, 35f)),

        // Right Arm
        JointId.R_SHOULDER to JointLimit(Vec3(-28f, -32f, -28f), Vec3(28f, 32f, 42f)),
        JointId.R_UPPER_ARM to JointLimit(Vec3(-170f, -110f, -65f), Vec3(95f, 110f, 165f)),
        JointId.R_FOREARM to JointLimit(Vec3(-148f, -85f, -18f), Vec3(6f, 85f, 18f)),
        JointId.R_HAND to JointLimit(Vec3(-75f, -40f, -35f), Vec3(75f, 40f, 35f)),

        // Left Leg
        JointId.L_THIGH to JointLimit(Vec3(-135f, -55f, -75f), Vec3(65f, 55f, 32f)),
        JointId.L_SHIN to JointLimit(Vec3(-4f, -18f, -10f), Vec3(148f, 18f, 10f)),
        JointId.L_FOOT to JointLimit(Vec3(-45f, -35f, -28f), Vec3(55f, 35f, 28f)),

        // Right Leg
        JointId.R_THIGH to JointLimit(Vec3(-135f, -55f, -32f), Vec3(65f, 55f, 75f)),
        JointId.R_SHIN to JointLimit(Vec3(-4f, -18f, -10f), Vec3(148f, 18f, 10f)),
        JointId.R_FOOT to JointLimit(Vec3(-45f, -35f, -28f), Vec3(55f, 35f, 28f))
    )

    val freeLimit = JointLimit(Vec3(-180f, -180f, -180f), Vec3(180f, 180f, 180f))

    fun defaultLimitFor(jointId: JointId): JointLimit = limits[jointId] ?: freeLimit

    fun limitFor(
        jointId: JointId,
        enforce: Boolean = true,
        customLimits: Map<JointId, JointLimit> = emptyMap()
    ): JointLimit {
        customLimits[jointId]?.let { return it.normalized() }
        return if (enforce) defaultLimitFor(jointId) else freeLimit
    }

    fun clamp(
        jointId: JointId,
        eulerDeg: Vec3,
        enforce: Boolean = true,
        customLimits: Map<JointId, JointLimit> = emptyMap()
    ): Vec3 = limitFor(jointId, enforce, customLimits).clamp(eulerDeg)

    fun applyConstraintsAndLocks(
        jointId: JointId,
        previousEulerDeg: Vec3,
        candidateEulerDeg: Vec3,
        enforce: Boolean = true,
        lockedJoints: Set<JointId> = emptySet(),
        axisLocks: Map<JointId, JointAxisLock> = emptyMap(),
        customLimits: Map<JointId, JointLimit> = emptyMap()
    ): Vec3 {
        if (jointId in lockedJoints) return previousEulerDeg
        val clamped = clamp(jointId, candidateEulerDeg, enforce, customLimits)
        val axisLock = axisLocks[jointId] ?: return clamped
        return axisLock.apply(previousEulerDeg, clamped)
    }

    fun axisRange(
        jointId: JointId,
        axis: Int,
        enforce: Boolean = true,
        customLimits: Map<JointId, JointLimit> = emptyMap()
    ): ClosedFloatingPointRange<Float> = limitFor(jointId, enforce, customLimits).axisRange(axis)
}
