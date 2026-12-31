package com.kairowan.flowdownload.sample.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kairowan.flowdownload.download.model.DownloadStatus
import com.kairowan.flowdownload.sample.statusLabel
import kotlinx.coroutines.delay

/**
 * 流体进度条：
 * - 有确定比例时使用平滑插值动画，下载中叠加流光扫过效果（shimmer sweep）
 * - 未知总大小或连接中时使用平滑往返波段动画
 */
@Composable
fun AnimatedFlowProgressBar(
    fraction: Float?,
    status: DownloadStatus,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
) {
    val accent by animateColorAsState(
        targetValue = statusAccentColor(status),
        animationSpec = tween(durationMillis = 320),
        label = "progressColor",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val targetFraction = (fraction ?: 0f).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "progressFraction",
    )

    val isActiveFlow = status is DownloadStatus.Running || status is DownloadStatus.Starting
    val infinite = rememberInfiniteTransition(label = "flowSweep")
    val sweep by infinite.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweepPos",
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(height)),
    ) {
        val corner = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, cornerRadius = corner)

        if (fraction == null && isActiveFlow) {
            val barWidth = size.width * 0.34f
            val startX = (sweep * size.width) - barWidth / 2f
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(accent.copy(alpha = 0.2f), accent, accent.copy(alpha = 0.2f)),
                    startX = startX,
                    endX = startX + barWidth,
                ),
                topLeft = Offset(startX.coerceIn(0f, size.width), 0f),
                size = Size(
                    width = (startX + barWidth).coerceIn(0f, size.width) - startX.coerceIn(0f, size.width),
                    height = size.height,
                ),
                cornerRadius = corner,
            )
        } else if (animatedFraction > 0.001f) {
            val fillWidth = (size.width * animatedFraction).coerceAtLeast(size.height)
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(accent.copy(alpha = 0.85f), accent),
                    startX = 0f,
                    endX = fillWidth,
                ),
                size = Size(fillWidth, size.height),
                cornerRadius = corner,
            )
            if (isActiveFlow && fillWidth > 16f) {
                val glowWidth = (fillWidth * 0.4f).coerceAtLeast(28f)
                val glowStart = (sweep * fillWidth) - glowWidth / 2f
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.42f),
                            Color.Transparent,
                        ),
                        startX = glowStart,
                        endX = glowStart + glowWidth,
                    ),
                    size = Size(fillWidth, size.height),
                    cornerRadius = corner,
                )
            }
        }
    }
}

/**
 * 汇总看板环形仪表盘：平滑扫角动画 + 活跃呼吸环。
 */
@Composable
fun AnimatedSummaryRing(
    progress: Float,
    activeCount: Int,
    modifier: Modifier = Modifier,
    size: Dp = 74.dp,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "summaryRing",
    )
    val infinite = rememberInfiniteTransition(label = "ringPulse")
    val pulse by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )
    val primary = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val secondary = FlowColors.CyanAccent

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokePx = 7.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            drawArc(
                color = track,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            if (activeCount > 0) {
                drawArc(
                    color = primary.copy(alpha = 0.16f * pulse),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx + 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            val sweepAngle = (animatedProgress * 360f).coerceAtLeast(if (activeCount > 0) 14f else 0f)
            if (sweepAngle > 0f) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(primary, secondary, primary)),
                    startAngle = -90f,
                    sweepAngle = sweepAngle,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${(animatedProgress * 100).toInt()}%",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (activeCount > 0) "$activeCount 活跃" else "空闲",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 实时下载吞吐波形折线图（Canvas 绘制，展示最近 24 个采样点）。
 */
@Composable
fun LiveSpeedSparkline(
    samples: List<Long>,
    modifier: Modifier = Modifier,
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val fillTop = lineColor.copy(alpha = 0.28f)
    val fillBottom = lineColor.copy(alpha = 0.02f)
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
    ) {
        val midY = size.height * 0.5f
        drawLine(
            color = gridColor,
            start = Offset(0f, midY),
            end = Offset(size.width, midY),
            strokeWidth = 1.dp.toPx(),
        )
        if (samples.size < 2) return@Canvas
        val maxVal = (samples.maxOrNull() ?: 0L).coerceAtLeast(64L * 1024L).toFloat()
        val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
        val linePath = Path()
        val fillPath = Path()

        samples.forEachIndexed { idx, value ->
            val x = idx * stepX
            val normalized = (value.toFloat() / maxVal).coerceIn(0f, 1f)
            val y = size.height - (normalized * (size.height - 6.dp.toPx())) - 3.dp.toPx()
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(listOf(fillTop, fillBottom)),
        )
        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/**
 * 状态胶囊徽章：平滑变色 + 运行/退避呼吸光点 + 完成弹性微标。
 */
@Composable
fun AnimatedStatusPill(
    status: DownloadStatus,
    modifier: Modifier = Modifier,
) {
    val accent by animateColorAsState(
        targetValue = statusAccentColor(status),
        animationSpec = tween(260),
        label = "statusPillColor",
    )
    val shouldPulse = status is DownloadStatus.Running ||
        status is DownloadStatus.Starting ||
        status is DownloadStatus.RetryWaiting

    val infinite = rememberInfiniteTransition(label = "dotPulse")
    val dotScale by infinite.animateFloat(
        initialValue = 0.65f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dotScale",
    )

    Surface(
        modifier = modifier,
        color = accent.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (status is DownloadStatus.Success) {
                AnimatedVisibility(
                    visible = true,
                    enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) + fadeIn(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                }
            } else {
                val radiusScale = if (shouldPulse) dotScale else 1f
                Box(
                    modifier = Modifier
                        .size((7f * radiusScale).dp)
                        .clip(CircleShape)
                        .background(accent),
                )
            }
            Text(
                text = statusLabel(status),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
        }
    }
}

/** 实时倒计时标签：用于展示 RetryWaiting 或定时启动任务距离下次触发的剩余秒数。 */
@Composable
fun CountdownBadge(
    prefix: String,
    targetEpochMs: Long,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember(targetEpochMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(targetEpochMs) {
        while (nowMs < targetEpochMs) {
            delay(250L)
            nowMs = System.currentTimeMillis()
        }
    }
    val remainSec = (((targetEpochMs - nowMs).coerceAtLeast(0L) + 999L) / 1000L)
    Surface(
        modifier = modifier,
        color = FlowColors.Indigo.copy(alpha = 0.12f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = if (remainSec > 0L) "$prefix · ${remainSec}s 后执行" else "$prefix · 即将触发…",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = FlowColors.Indigo,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun MetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    Surface(
        modifier = modifier,
        color = accent.copy(alpha = 0.10f),
        shape = RoundedCornerShape(10.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
        }
    }
}
