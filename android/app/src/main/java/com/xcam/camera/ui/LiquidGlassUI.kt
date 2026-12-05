package com.xcam.camera.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

val GlassRimTop = Color(0x66FFFFFF)
val GlassRimBottom = Color(0x18A8C8FF)
val GlassBodyTop = Color(0x301B2028)
val GlassBodyBottom = Color(0x520B0D12)
val XcamAmber = Color(0xFFF5A623)
val XcamRecordRed = Color(0xFFFF3B30)
val XcamCyan = Color(0xFF4CD4E8)

/**
 * Depth-aware Liquid Glass container with layered specular rim gradient.
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    highlighted: Boolean = false,
    accentColor: Color = XcamAmber,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    content: @Composable BoxScope.() -> Unit
) {
    val borderBrush = if (highlighted) {
        Brush.linearGradient(listOf(accentColor.copy(alpha = 0.85f), GlassRimTop, accentColor.copy(alpha = 0.35f)))
    } else {
        Brush.linearGradient(listOf(GlassRimTop, Color(0x1EFFFFFF), GlassRimBottom))
    }
    val fillBrush = Brush.verticalGradient(
        listOf(
            if (highlighted) accentColor.copy(alpha = 0.22f) else GlassBodyTop,
            GlassBodyBottom
        )
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(fillBrush)
            .border(width = 0.9.dp, brush = borderBrush, shape = shape)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    active: Boolean = false,
    activeColor: Color = XcamAmber,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "glassBtnScale"
    )
    LiquidGlassSurface(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        shape = CircleShape,
        highlighted = active,
        accentColor = activeColor,
        contentPadding = PaddingValues(0.dp),
        content = content
    )
}

@Composable
fun LiquidGlassShutterButton(
    isVideo: Boolean,
    isRecording: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val outerScale by animateFloatAsState(if (pressed) 0.93f else 1f, label = "shutterScale")
    val innerSize by animateDpAsState(if (isRecording) 30.dp else 60.dp, label = "shutterInnerSize")
    val innerCorner by animateDpAsState(if (isRecording) 8.dp else 30.dp, label = "shutterCorner")
    val innerColor by animateColorAsState(
        targetValue = when {
            isRecording -> XcamRecordRed
            isVideo -> XcamRecordRed.copy(alpha = 0.92f)
            else -> Color(0xFFF4F6FA)
        },
        label = "shutterColor"
    )

    Box(
        modifier = modifier
            .size(78.dp)
            .scale(outerScale)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color(0x38FFFFFF), Color(0x660A0C10))))
            .border(
                width = 2.5.dp,
                brush = Brush.sweepGradient(
                    listOf(Color(0xCCFFFFFF), Color(0x448AB4F8), Color(0xCCFFFFFF), Color(0x33FFFFFF), Color(0xCCFFFFFF))
                ),
                shape = CircleShape
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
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
 * Compact 32-bin real-time luminance histogram inside a Liquid Glass card.
 */
@Composable
fun LiveHistogramView(
    bins: FloatArray,
    modifier: Modifier = Modifier
) {
    LiquidGlassSurface(
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(4.dp)
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            if (bins.isEmpty()) return@Canvas
            val barW = size.width / bins.size
            for (i in bins.indices) {
                val h = bins[i].coerceIn(0f, 1f) * size.height
                val color = when {
                    i >= bins.size - 2 && bins[i] > 0.35f -> XcamRecordRed.copy(alpha = 0.85f)
                    else -> Color.White.copy(alpha = 0.78f)
                }
                drawLine(
                    color = color,
                    start = Offset(i * barW + barW * 0.5f, size.height),
                    end = Offset(i * barW + barW * 0.5f, size.height - h),
                    strokeWidth = (barW * 0.78f).coerceAtLeast(1f)
                )
            }
        }
    }
}

/**
 * Real-time artificial horizon reticle drawn over preview when Horizon Lock 360° is active.
 */
@Composable
fun HorizonLevelReticle(
    deviceRollDeg: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(160.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rad = Math.toRadians(deviceRollDeg.toDouble())
        val dx = (cos(rad) * 58.dp.toPx()).toFloat()
        val dy = (sin(rad) * 58.dp.toPx()).toFloat()

        // Outer reference ring
        drawCircle(
            color = Color.White.copy(alpha = 0.18f),
            radius = 66.dp.toPx(),
            style = Stroke(width = 1.dp.toPx())
        )
        // Fixed level ticks
        drawLine(
            color = XcamCyan,
            start = Offset(cx - 72.dp.toPx(), cy),
            end = Offset(cx - 58.dp.toPx(), cy),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = XcamCyan,
            start = Offset(cx + 58.dp.toPx(), cy),
            end = Offset(cx + 72.dp.toPx(), cy),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
        // Rotating physical phone angle line
        drawLine(
            color = XcamAmber.copy(alpha = 0.85f),
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun GlassTelemetryChip(
    label: String,
    value: String,
    accent: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = label.uppercase(), fontSize = 8.sp, color = Color.White.copy(alpha = 0.55f), letterSpacing = 0.6.sp)
        Text(text = value, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent)
    }
}
