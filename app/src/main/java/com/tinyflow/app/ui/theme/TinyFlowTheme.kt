package com.tinyflow.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object TinyFlowColors {
    val Canvas = Color(0xFFF6F8FC)
    val MeshSkyBlue = Color(0xFFBAE6FD)
    val MeshSoftTeal = Color(0xFF99F6E4)
    val MeshSoftLavender = Color(0xFFE0E7FF)
    val AccentSky = Color(0xFF0284C7)
    val InkPrimary = Color(0xFF0F172A)
    val InkSecondary = Color(0xFF475569)
}

private val LightColorScheme = lightColorScheme(
    primary = TinyFlowColors.AccentSky,
    onPrimary = Color.White,
    background = TinyFlowColors.Canvas,
    onBackground = TinyFlowColors.InkPrimary,
    surface = Color.White.copy(alpha = 0.82f),
    onSurface = TinyFlowColors.InkPrimary,
    surfaceVariant = Color.White.copy(alpha = 0.65f),
    onSurfaceVariant = TinyFlowColors.InkSecondary,
)

@Composable
fun TinyFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColorScheme,
        content = content,
    )
}

@Composable
fun PastelMeshBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(TinyFlowColors.Canvas)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            TinyFlowColors.MeshSkyBlue.copy(alpha = 0.72f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.14f, size.height * 0.12f),
                        radius = size.maxDimension * 0.52f,
                    ),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            TinyFlowColors.MeshSoftTeal.copy(alpha = 0.56f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.86f, size.height * 0.18f),
                        radius = size.maxDimension * 0.48f,
                    ),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            TinyFlowColors.MeshSoftLavender.copy(alpha = 0.78f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.76f, size.height * 0.84f),
                        radius = size.maxDimension * 0.54f,
                    ),
                )
            },
        content = content,
    )
}

@Composable
fun FrostedGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .shadow(
                elevation = 10.dp,
                shape = shape,
                ambientColor = Color(0xFF0F172A).copy(alpha = 0.08f),
                spotColor = Color(0xFF0EA5E9).copy(alpha = 0.08f),
            )
            .background(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.86f),
                        Color.White.copy(alpha = 0.66f),
                    ),
                ),
                shape = shape,
            )
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.90f),
                shape = shape,
            ),
        content = content,
    )
}
