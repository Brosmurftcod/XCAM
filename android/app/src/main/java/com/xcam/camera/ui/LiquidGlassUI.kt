package com.xcam.camera.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Refined flagship AMOLED dark palette
val SurfaceBlack = Color(0xFF000000)
val SurfaceElevated = Color(0xFF111216)
val SurfaceSheet = Color(0xEB121318)
val HairlineLight = Color(0x26FFFFFF)
val HairlineSubtle = Color(0x14FFFFFF)
val GlassFillTop = Color(0xA61A1C22)
val GlassFillBottom = Color(0xBF0E1014)
val TextPrimary = Color(0xFFF7F8FA)
val TextSecondary = Color(0x99FFFFFF)
val TextMuted = Color(0x66FFFFFF)

// Precision camera accents
val XcamAmber = Color(0xFFFFCA57)      // Warm tungsten gold (active controls / zoom)
val XcamRecordRed = Color(0xFFFF3B30)  // Cinema record indicator
val XcamCyan = Color(0xFF7CE8FF)       // Horizon Lock active accent
val XcamGreen = Color(0xFF34D399)      // Ready / nominal status

/**
 * Refined smoked-glass surface with subtle 0.6dp top-lit hairline rim.
 * Designed to float cleanly over live camera imagery without distracting borders.
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    highlighted: Boolean = false,
    accentColor: Color = XcamAmber,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable BoxScope.() -> Unit
) {
    val borderBrush = if (highlighted) {
        Brush.verticalGradient(
            listOf(accentColor.copy(alpha = 0.65f), accentColor.copy(alpha = 0.22f))
        )
    } else {
        Brush.verticalGradient(
            listOf(HairlineLight, HairlineSubtle)
        )
    }
    val fillBrush = Brush.verticalGradient(
        listOf(
            if (highlighted) accentColor.copy(alpha = 0.16f) else GlassFillTop,
            if (highlighted) accentColor.copy(alpha = 0.08f) else GlassFillBottom
        )
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(fillBrush)
            .border(width = 0.65.dp, brush = borderBrush, shape = shape)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
        content = content
    )
}

/**
 * Minimal icon button with smooth spring press compression and optional subtle haptic feedback.
 */
@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    active: Boolean = false,
    activeColor: Color = XcamAmber,
    subtle: Boolean = false,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "iconBtnScale"
    )

    if (subtle && !active) {
        Box(
            modifier = modifier
                .size(size)
                .scale(scale)
                .clip(CircleShape)
                .background(if (pressed) Color(0x22FFFFFF) else Color.Transparent)
                .clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = null
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            contentAlignment = Alignment.Center,
            content = content
        )
    } else {
        LiquidGlassSurface(
            modifier = modifier
                .size(size)
                .scale(scale)
                .clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = null
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            shape = CircleShape,
            highlighted = active,
            accentColor = activeColor,
            contentPadding = PaddingValues(0.dp),
            content = content
        )
    }
}

/**
 * Flagship precision shutter button with spring actuation, haptic snap,
 * smooth Photo/Video/Recording morph, and gentle recording pulse ring.
 */
@Composable
fun LiquidGlassShutterButton(
    isVideo: Boolean,
    isRecording: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val outerScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "shutterOuterScale"
    )
    val innerSize by animateDpAsState(
        targetValue = when {
            isRecording -> 28.dp
            pressed && !isVideo -> 54.dp
            isVideo -> 58.dp
            else -> 60.dp
        },
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
        label = "shutterInnerSize"
    )
    val innerCorner by animateDpAsState(
        targetValue = if (isRecording) 8.dp else 30.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "shutterInnerCorner"
    )
    val innerColor by animateColorAsState(
        targetValue = when {
            isRecording -> XcamRecordRed
            isVideo -> XcamRecordRed
            else -> Color.White
        },
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "shutterInnerColor"
    )
    val ringColor by animateColorAsState(
        targetValue = if (isRecording) XcamRecordRed.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.92f),
        animationSpec = tween(220),
        label = "shutterRingColor"
    )

    val pulseAlpha = if (isRecording) {
        val transition = rememberInfiniteTransition(label = "recPulse")
        val a by transition.animateFloat(
            initialValue = 0.15f,
            targetValue = 0.45f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "recPulseAlpha"
        )
        a
    } else 0f

    Box(
        modifier = modifier
            .size(76.dp)
            .scale(outerScale)
            .clip(CircleShape)
            .background(if (isRecording) XcamRecordRed.copy(alpha = pulseAlpha * 0.4f) else Color(0x14FFFFFF))
            .border(width = 3.dp, color = ringColor, shape = CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerCorner))
                .background(innerColor)
        )
    }
}

/**
 * Razor-thin Leica/iPhone-style artificial horizon level bar.
 * Stays unobtrusive over the subject and locks clean cyan/white when level.
 */
@Composable
fun HorizonLevelReticle(
    deviceRollDeg: Float,
    modifier: Modifier = Modifier
) {
    val isNearlyLevel = abs(deviceRollDeg) < 1.8f
    Canvas(modifier = modifier.width(124.dp).height(24.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rad = Math.toRadians(deviceRollDeg.toDouble())
        val halfBar = 28.dp.toPx()
        val dx = (cos(rad) * halfBar).toFloat()
        val dy = (sin(rad) * halfBar).toFloat()

        val fixedColor = if (isNearlyLevel) XcamCyan else Color.White.copy(alpha = 0.38f)
        // Outer reference ticks
        drawLine(
            color = fixedColor,
            start = Offset(cx - 54.dp.toPx(), cy),
            end = Offset(cx - 38.dp.toPx(), cy),
            strokeWidth = 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = fixedColor,
            start = Offset(cx + 38.dp.toPx(), cy),
            end = Offset(cx + 54.dp.toPx(), cy),
            strokeWidth = 1.4.dp.toPx(),
            cap = StrokeCap.Round
        )
        // Subtle rotating horizon bar reflecting physical device angle
        drawLine(
            color = if (isNearlyLevel) XcamCyan else XcamAmber.copy(alpha = 0.88f),
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

/**
 * Ultra-subtle rule-of-thirds viewfinder composition grid.
 */
@Composable
fun RuleOfThirdsGrid(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val color = Color.White.copy(alpha = 0.14f)
        val stroke = 0.6.dp.toPx()
        val thirdW = size.width / 3f
        val thirdH = size.height / 3f
        drawLine(color, Offset(thirdW, 0f), Offset(thirdW, size.height), stroke)
        drawLine(color, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), stroke)
        drawLine(color, Offset(0f, thirdH), Offset(size.width, thirdH), stroke)
        drawLine(color, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), stroke)
    }
}

/**
 * Precision tap-to-focus ring with delicate corner ticks.
 */
@Composable
fun FocusReticle(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(64.dp)) {
        val stroke = 1.4.dp.toPx()
        val r = size.minDimension * 0.44f
        val cx = size.width / 2f
        val cy = size.height / 2f
        drawCircle(
            color = XcamAmber.copy(alpha = 0.92f),
            radius = r,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
        )
        val tick = 5.dp.toPx()
        drawLine(XcamAmber, Offset(cx, cy - r), Offset(cx, cy - r + tick), stroke)
        drawLine(XcamAmber, Offset(cx, cy + r - tick), Offset(cx, cy + r), stroke)
        drawLine(XcamAmber, Offset(cx - r, cy), Offset(cx - r + tick, cy), stroke)
        drawLine(XcamAmber, Offset(cx + r - tick, cy), Offset(cx + r, cy), stroke)
    }
}

/**
 * Compact metric readout used on Diagnostics & Performance cards.
 */
@Composable
fun GlassTelemetryChip(
    label: String,
    value: String,
    accent: Color = TextPrimary,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label.uppercase(),
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            color = TextMuted,
            letterSpacing = 0.8.sp
        )
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = accent
        )
    }
}

/**
 * Compact segmented mode pill (PHOTO | VIDEO) with smooth spring highlight.
 */
@Composable
fun ModernModePill(
    labels: List<String>,
    selectedIndex: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFF14151A))
            .border(0.6.dp, HairlineSubtle, CircleShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        labels.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) Color(0xFF262830) else Color.Transparent,
                animationSpec = tween(180),
                label = "modePillBg"
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) XcamAmber else TextSecondary,
                animationSpec = tween(180),
                label = "modePillTxt"
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(bg)
                    .clickable(enabled = enabled && !selected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(idx)
                    }
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    letterSpacing = 1.1.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = textColor
                )
            }
        }
    }
}
