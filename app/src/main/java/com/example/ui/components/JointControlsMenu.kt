package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.i18n.StudioStrings
import com.example.model.JointAxisLock
import com.example.model.JointConstraints
import com.example.model.JointId
import com.example.model.JointLimit
import com.example.model.Vec3
import com.example.ui.theme.DangerRed
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioCyanContainer
import com.example.ui.theme.StudioSurfaceSolid
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.viewmodel.PoserUiState
import java.util.Locale
import kotlin.math.roundToInt

private enum class LimbGroup { ARMS, LEGS, TORSO }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JointControlsMenuContent(
    uiState: PoserUiState,
    strings: StudioStrings,
    onJointRotationChange: (JointId, Vec3) -> Unit,
    onResetJoint: (JointId) -> Unit,
    onResetAll: () -> Unit,
    onBeginHistory: (String) -> Unit,
    onEndHistory: () -> Unit,
    onMirrorPose: () -> Unit = {},
    onSnapToFloor: () -> Unit = {},
    onToggleConstraints: () -> Unit = {},
    onToggleJointLock: (JointId) -> Unit = {},
    onToggleJointAxisLock: (JointId, Int) -> Unit = { _, _ -> },
    onUnlockAllJoints: () -> Unit = {},
    onSetCustomJointLimit: (JointId, JointLimit) -> Unit = { _, _ -> },
    onResetCustomJointLimit: (JointId) -> Unit = {},
    onResetAllCustomJointLimits: () -> Unit = {}
) {
    val ch = uiState.selectedCharacter ?: return

    val initialGroup = when (uiState.selectedJoint) {
        JointId.L_THIGH, JointId.L_SHIN, JointId.L_FOOT,
        JointId.R_THIGH, JointId.R_SHIN, JointId.R_FOOT -> LimbGroup.LEGS
        JointId.PELVIS, JointId.SPINE, JointId.CHEST, JointId.NECK, JointId.HEAD -> LimbGroup.TORSO
        else -> LimbGroup.ARMS
    }

    var selectedGroupIdx by remember(uiState.selectedEntityId) {
        mutableIntStateOf(initialGroup.ordinal)
    }
    val activeGroup = LimbGroup.entries[selectedGroupIdx]

    val groupJoints = when (activeGroup) {
        LimbGroup.ARMS -> listOf(
            JointId.L_SHOULDER,
            JointId.L_UPPER_ARM,
            JointId.L_FOREARM,
            JointId.L_HAND,
            JointId.R_SHOULDER,
            JointId.R_UPPER_ARM,
            JointId.R_FOREARM,
            JointId.R_HAND
        )
        LimbGroup.LEGS -> listOf(
            JointId.L_THIGH,
            JointId.L_SHIN,
            JointId.L_FOOT,
            JointId.R_THIGH,
            JointId.R_SHIN,
            JointId.R_FOOT
        )
        LimbGroup.TORSO -> listOf(
            JointId.PELVIS,
            JointId.SPINE,
            JointId.CHEST,
            JointId.NECK,
            JointId.HEAD
        )
    }

    var activeJoint by remember(activeGroup, uiState.selectedEntityId) {
        val current = uiState.selectedJoint
        mutableStateOf(if (current != null && current in groupJoints) current else groupJoints.first())
    }
    var showLimitEditor by remember { mutableStateOf(false) }

    val currentEuler = ch.jointRotations[activeJoint] ?: Vec3()
    val enforce = uiState.enforceJointConstraints
    val isActiveJointLocked = activeJoint in ch.lockedJoints
    val activeAxisLock = ch.jointAxisLocks[activeJoint] ?: JointAxisLock()
    val hasCustomLimit = ch.customJointLimits.containsKey(activeJoint)
    val activeLimit = JointConstraints.limitFor(activeJoint, enforce, ch.customJointLimits)
    val anyJointLocked = ch.lockedJoints.isNotEmpty() || ch.jointAxisLocks.isNotEmpty()
    val anyCustomLimit = ch.customJointLimits.isNotEmpty()

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.verticalScroll(rememberScrollState())
    ) {
        SideMenuHeader(title = strings.joints)

        // Category Tabs: Arms / Legs / Torso
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val tabs = listOf(
                LimbGroup.ARMS to strings.arms,
                LimbGroup.LEGS to strings.legs,
                LimbGroup.TORSO to strings.torso
            )
            tabs.forEach { (grp, label) ->
                val selected = activeGroup == grp
                Button(
                    onClick = {
                        onEndHistory()
                        selectedGroupIdx = grp.ordinal
                        activeJoint = when (grp) {
                            LimbGroup.ARMS -> JointId.L_UPPER_ARM
                            LimbGroup.LEGS -> JointId.L_THIGH
                            LimbGroup.TORSO -> JointId.SPINE
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) StudioCyan else StudioSurfaceSolid,
                        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("joint_tab_${grp.name.lowercase(Locale.ROOT)}")
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }
        }

        // Joint Selector Pills with lock & custom-limit status cues
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            groupJoints.forEach { joint ->
                val isSelected = activeJoint == joint
                val isLocked = joint in ch.lockedJoints
                val isAxisLocked = ch.jointAxisLocks[joint]?.anyLocked == true
                val isCustom = joint in ch.customJointLimits
                val pillBorder = when {
                    isSelected -> StudioCyan
                    isLocked -> DangerRed
                    isAxisLocked || isCustom -> StudioAmber
                    else -> StudioBorder
                }
                val pillBg = when {
                    isSelected -> StudioCyanContainer
                    isLocked -> DangerRed.copy(alpha = 0.14f)
                    else -> StudioSurfaceSolid
                }
                Surface(
                    color = pillBg,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, pillBorder),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .testTag("joint_select_${joint.name.lowercase(Locale.ROOT)}")
                        .clickable {
                            onEndHistory()
                            activeJoint = joint
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        if (isLocked || isAxisLocked) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = if (isLocked) DangerRed else StudioAmber,
                                modifier = Modifier.size(12.dp)
                            )
                        } else if (isCustom) {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = null,
                                tint = StudioAmber,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(
                            text = joint.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                isSelected -> StudioCyan
                                isLocked -> DangerRed
                                else -> TextPrimary
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Anatomical Limits Toggle + Quick Unlock All
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            FilterChip(
                selected = enforce,
                onClick = onToggleConstraints,
                label = {
                    Text(
                        text = strings.anatomicalLimits,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (enforce) StudioCyan else TextSecondary
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = StudioCyanContainer,
                    containerColor = StudioSurfaceSolid
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = enforce,
                    borderColor = StudioBorder,
                    selectedBorderColor = StudioCyan
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("toggle_joint_constraints")
            )
            if (anyJointLocked) {
                OutlinedButton(
                    onClick = onUnlockAllJoints,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("button_unlock_all_joints")
                ) {
                    Icon(
                        imageVector = Icons.Filled.LockOpen,
                        contentDescription = null,
                        tint = DangerRed,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = strings.jointControls.unlockAllJoints,
                        style = MaterialTheme.typography.labelSmall,
                        color = DangerRed
                    )
                }
            }
        }

        // Active Joint Card: Lock toggle + X / Y / Z Sliders with per-axis lock toggles
        Surface(
            color = StudioSurfaceSolid,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, if (isActiveJointLocked) DangerRed else StudioBorder)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = activeJoint.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isActiveJointLocked) DangerRed else StudioCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isActiveJointLocked) {
                            Text(
                                text = strings.jointControls.jointLocked,
                                style = MaterialTheme.typography.labelSmall,
                                color = DangerRed
                            )
                        } else if ((enforce || hasCustomLimit) && activeLimit.isNearLimit(currentEuler)) {
                            Text(
                                text = strings.atLimit,
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber
                            )
                        }
                    }
                    IconButton(
                        onClick = { onToggleJointLock(activeJoint) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("button_toggle_joint_lock")
                    ) {
                        Icon(
                            imageVector = if (isActiveJointLocked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                            contentDescription = stringResource(
                                if (isActiveJointLocked) R.string.cd_unlock_joint else R.string.cd_lock_joint
                            ),
                            tint = if (isActiveJointLocked) DangerRed else TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                JointAngleSliderRow(
                    axis = "X",
                    valueDeg = currentEuler.x,
                    range = activeLimit.axisRange(0),
                    locked = isActiveJointLocked || activeAxisLock.x,
                    axisLocked = activeAxisLock.x,
                    isCustomRange = hasCustomLimit,
                    sliderTestTag = "slider_joint_x",
                    lockTestTag = "button_lock_axis_x",
                    onToggleAxisLock = { onToggleJointAxisLock(activeJoint, 0) },
                    onValueChange = {
                        onBeginHistory("Joint: ${activeJoint.label}")
                        onJointRotationChange(activeJoint, currentEuler.copy(x = it))
                    },
                    onValueChangeFinished = onEndHistory
                )
                JointAngleSliderRow(
                    axis = "Y",
                    valueDeg = currentEuler.y,
                    range = activeLimit.axisRange(1),
                    locked = isActiveJointLocked || activeAxisLock.y,
                    axisLocked = activeAxisLock.y,
                    isCustomRange = hasCustomLimit,
                    sliderTestTag = "slider_joint_y",
                    lockTestTag = "button_lock_axis_y",
                    onToggleAxisLock = { onToggleJointAxisLock(activeJoint, 1) },
                    onValueChange = {
                        onBeginHistory("Joint: ${activeJoint.label}")
                        onJointRotationChange(activeJoint, currentEuler.copy(y = it))
                    },
                    onValueChangeFinished = onEndHistory
                )
                JointAngleSliderRow(
                    axis = "Z",
                    valueDeg = currentEuler.z,
                    range = activeLimit.axisRange(2),
                    locked = isActiveJointLocked || activeAxisLock.z,
                    axisLocked = activeAxisLock.z,
                    isCustomRange = hasCustomLimit,
                    sliderTestTag = "slider_joint_z",
                    lockTestTag = "button_lock_axis_z",
                    onToggleAxisLock = { onToggleJointAxisLock(activeJoint, 2) },
                    onValueChange = {
                        onBeginHistory("Joint: ${activeJoint.label}")
                        onJointRotationChange(activeJoint, currentEuler.copy(z = it))
                    },
                    onValueChangeFinished = onEndHistory
                )
            }
        }

        // Expandable Custom Min/Max Rotation Limit Editor
        Surface(
            color = StudioSurfaceSolid,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, if (hasCustomLimit) StudioAmber.copy(alpha = 0.8f) else StudioBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { showLimitEditor = !showLimitEditor }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("toggle_custom_limits_section")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = stringResource(R.string.cd_rotation_limits),
                            tint = if (hasCustomLimit) StudioAmber else StudioCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = strings.jointControls.customLimitsTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary
                        )
                        if (hasCustomLimit) {
                            Text(
                                text = strings.jointControls.customLimitBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber
                            )
                        }
                    }
                    Icon(
                        imageVector = if (showLimitEditor) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                AnimatedVisibility(
                    visible = showLimitEditor,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    val editableLimit = ch.customJointLimits[activeJoint]?.normalized()
                        ?: JointConstraints.defaultLimitFor(activeJoint)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                    ) {
                        Text(
                            text = strings.jointControls.minMaxLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        JointLimitRangeRow(
                            axis = "X",
                            range = editableLimit.axisRange(0),
                            testTag = "range_limit_x",
                            onRangeChange = { lo, hi ->
                                onBeginHistory("Limit: ${activeJoint.label}")
                                onSetCustomJointLimit(activeJoint, editableLimit.withAxisRange(0, lo, hi))
                            },
                            onRangeChangeFinished = onEndHistory
                        )
                        JointLimitRangeRow(
                            axis = "Y",
                            range = editableLimit.axisRange(1),
                            testTag = "range_limit_y",
                            onRangeChange = { lo, hi ->
                                onBeginHistory("Limit: ${activeJoint.label}")
                                onSetCustomJointLimit(activeJoint, editableLimit.withAxisRange(1, lo, hi))
                            },
                            onRangeChangeFinished = onEndHistory
                        )
                        JointLimitRangeRow(
                            axis = "Z",
                            range = editableLimit.axisRange(2),
                            testTag = "range_limit_z",
                            onRangeChange = { lo, hi ->
                                onBeginHistory("Limit: ${activeJoint.label}")
                                onSetCustomJointLimit(activeJoint, editableLimit.withAxisRange(2, lo, hi))
                            },
                            onRangeChangeFinished = onEndHistory
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = { onResetCustomJointLimit(activeJoint) },
                                enabled = hasCustomLimit,
                                border = BorderStroke(1.dp, StudioBorder),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("button_reset_joint_limit")
                            ) {
                                Text(
                                    text = strings.jointControls.resetLimit,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (hasCustomLimit) TextPrimary else TextMuted,
                                    maxLines = 1
                                )
                            }
                            if (anyCustomLimit) {
                                OutlinedButton(
                                    onClick = onResetAllCustomJointLimits,
                                    border = BorderStroke(1.dp, StudioBorder),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .minimumInteractiveComponentSize()
                                        .testTag("button_reset_all_limits")
                                ) {
                                    Text(
                                        text = strings.jointControls.resetAllLimits,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pose Reset / Utility Row
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = { onResetJoint(activeJoint) },
                enabled = !isActiveJointLocked,
                border = BorderStroke(1.dp, StudioBorder),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("button_reset_joint")
            ) {
                Text(
                    strings.resetJoint,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActiveJointLocked) TextMuted else TextPrimary
                )
            }
            OutlinedButton(
                onClick = onResetAll,
                border = BorderStroke(1.dp, StudioBorder),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("button_reset_pose")
            ) {
                Text(strings.resetPose, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = onMirrorPose,
                border = BorderStroke(1.dp, StudioBorder),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("joint_mirror_pose_button")
            ) {
                Text(strings.mirrorPose, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
            }
            OutlinedButton(
                onClick = onSnapToFloor,
                border = BorderStroke(1.dp, StudioBorder),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("joint_snap_floor_button")
            ) {
                Text(strings.snapToFloor, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
            }
        }
    }
}

@Composable
private fun JointAngleSliderRow(
    axis: String,
    valueDeg: Float,
    range: ClosedFloatingPointRange<Float>,
    locked: Boolean,
    axisLocked: Boolean,
    isCustomRange: Boolean,
    sliderTestTag: String,
    lockTestTag: String,
    onToggleAxisLock: () -> Unit,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = axis,
                style = MaterialTheme.typography.bodySmall,
                color = if (locked) TextMuted else TextPrimary,
                modifier = Modifier.padding(end = 4.dp)
            )
            Slider(
                value = valueDeg.coerceIn(range.start, range.endInclusive),
                onValueChange = onValueChange,
                onValueChangeFinished = onValueChangeFinished,
                enabled = !locked,
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = if (locked) TextMuted else StudioCyan,
                    activeTrackColor = if (locked) TextMuted else StudioCyan
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag(sliderTestTag)
            )
            Text(
                text = "${valueDeg.roundToInt()}°",
                style = MaterialTheme.typography.labelSmall,
                color = if (locked) TextMuted else TextSecondary,
                modifier = Modifier.padding(start = 4.dp)
            )
            IconButton(
                onClick = onToggleAxisLock,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag(lockTestTag)
            ) {
                Icon(
                    imageVector = if (axisLocked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = "$axis lock",
                    tint = if (axisLocked) StudioAmber else TextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Text(
            text = "${range.start.roundToInt()}° .. ${range.endInclusive.roundToInt()}°",
            style = MaterialTheme.typography.labelSmall,
            color = if (isCustomRange) StudioAmber else TextMuted,
            modifier = Modifier.padding(start = 16.dp)
        )
    }
}

@Composable
private fun JointLimitRangeRow(
    axis: String,
    range: ClosedFloatingPointRange<Float>,
    testTag: String,
    onRangeChange: (Float, Float) -> Unit,
    onRangeChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = axis,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary
            )
            Text(
                text = "${range.start.roundToInt()}° .. ${range.endInclusive.roundToInt()}°",
                style = MaterialTheme.typography.labelSmall,
                color = StudioAmber
            )
        }
        RangeSlider(
            value = range.start.coerceIn(-180f, 180f)..range.endInclusive.coerceIn(-180f, 180f),
            onValueChange = { r -> onRangeChange(r.start, r.endInclusive) },
            onValueChangeFinished = onRangeChangeFinished,
            valueRange = -180f..180f,
            colors = SliderDefaults.colors(
                thumbColor = StudioAmber,
                activeTrackColor = StudioAmber
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )
    }
}
