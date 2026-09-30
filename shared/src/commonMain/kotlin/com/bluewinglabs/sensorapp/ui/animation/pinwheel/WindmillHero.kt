package com.bluewinglabs.sensorapp.ui.animation.pinwheel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Dashboard hero: the live [Pinwheel], scaled up to fill its box (less of the
 * animation's built-in padding) with its bottom faded to transparent so it
 * dissolves into whatever background sits behind it. Shared by both platforms so
 * the treatment stays identical.
 *
 * @param scale how much to enlarge the pinwheel past the box — the excess (stem)
 *   overflows the bottom and is hidden by the fade.
 * @param fadeStart fraction of the height at which the bottom fade begins.
 */
@Composable
fun WindmillHero(
    modifier: Modifier = Modifier,
    breath: Float = 22f,
    scale: Float = 1.35f,
    fadeStart: Float = 0.72f,
) {
    Box(
        modifier = modifier
            // Offscreen layer so the DstIn fade masks the pinwheel's own pixels
            // (not the background), and clip the scaled overflow to the box.
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                clip = true
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            fadeStart to Color.Black,
                            1f to Color.Transparent,
                        ),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Pinwheel(
            breath = breath,
            endTrigger = 0,
            modifier = Modifier.fillMaxSize().scale(scale),
        )
    }
}
