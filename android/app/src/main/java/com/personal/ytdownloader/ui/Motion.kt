package com.personal.ytdownloader.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The app's movement in one place, so everything slides, opens and fades at the same pace.
// All of it follows Android's own "Remove animations" setting automatically.

/** Highlights sliding from one choice to the next: quick, with a tiny overshoot. */
fun <T> slideSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 420f)

/** Boxes opening and closing: no overshoot, so text doesn't wobble. */
fun <T> sizeSpec(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f)

/** Colours and fades. */
fun <T> fadeSpec(): FiniteAnimationSpec<T> = tween(220)

/** The accent pill behind a row of [count] equally wide choices; it glides to [index]. */
@Composable
fun BoxScope.SlidingPill(count: Int, index: Int, height: Dp, inset: Dp = 0.dp) {
    val pos by animateFloatAsState(index.coerceAtLeast(0).toFloat(), slideSpec(), label = "pill")
    Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(1f / count).height(height)
        .graphicsLayer { translationX = size.width * pos }
        .padding(horizontal = inset).clip(RoundedCornerShape(50)).background(accentFill()))
}

/** [base] colour with the accent fading in over it when [on]. Put it after clip(). */
@Composable
fun Modifier.accentWhen(on: Boolean, base: Color): Modifier {
    val a by animateFloatAsState(if (on) 1f else 0f, fadeSpec(), label = "accent")
    val accent = accentFill()
    return drawBehind {
        if (a < 1f) drawRect(base)
        if (a > 0f) drawRect(accent, alpha = a.coerceIn(0f, 1f))
    }
}

/** A box that opens downwards when [visible] and closes again. */
@Composable
fun Expand(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(visible, modifier,
        enter = expandVertically(sizeSpec()) + fadeIn(fadeSpec()),
        exit = shrinkVertically(sizeSpec()) + fadeOut(tween(140))) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
