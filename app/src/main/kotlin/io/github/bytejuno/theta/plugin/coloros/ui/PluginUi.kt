package io.github.bytejuno.theta.plugin.coloros.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.sdk.ui.ThetaUi

// Keep a single back handler and scroll owner. An outgoing form must not handle taps.
@Composable
internal fun <T> PluginPage(route: T, content: @Composable (T) -> Unit) {
    val hyper = ThetaUi.tokens.isHyper
    val progress = remember { Animatable(1f) }
    val previous = remember { androidx.compose.runtime.mutableStateOf(route) }
    LaunchedEffect(route) {
        if (previous.value != route) {
            previous.value = route
            progress.snapTo(0f)
            progress.animateTo(1f, tween(if (hyper) 180 else 160))
        }
    }
    key(route) {
        Box(Modifier.graphicsLayer {
            alpha = 0.65f + 0.35f * progress.value
            translationY = 6.dp.toPx() * (1f - progress.value)
        }) {
            content(route)
        }
    }
}

@Composable
internal fun PluginActions(content: @Composable FlowRowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (maxWidth >= 288.dp * LocalDensity.current.fontScale) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

internal enum class ModuleIcon(val path: String) {
    WAKE("M13 2 L5 14 H11 L10 22 L19 10 H13 Z"),
    DISPLAY("M4 4 H20 Q22 4 22 6 V15 Q22 17 20 17 H4 Q2 17 2 15 V6 Q2 4 4 4 Z M12 17 V21 M8 21 H16"),
    MEMORY("M6 3 H17 Q20 3 20 6 V18 Q20 21 17 21 H6 Q4 21 4 19 V5 Q4 3 6 3 Z M8 3 V21 M12 8 H16 M12 12 H15"),
    STATUS("M2 12 H7 L10 4 L14 20 L17 12 H22"),
    NEXT("M9 5 L16 12 L9 19"),
}

@Composable
internal fun PluginGlyph(icon: ModuleIcon, tint: Color = ThetaUi.tokens.primary, size: Dp = 22.dp) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
