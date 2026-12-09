package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun LlmBrandBadge(brand: LlmBrand, modifier: Modifier = Modifier, size: Dp = 28.dp, framed: Boolean = true) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    if (brand.fullColor) {
        Image(
            painter = painterResource(brand.iconRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape)
                .border(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.35f else 0.22f), CircleShape),
        )
        return
    }
    val tint = if (isDark) brand.darkAccent else brand.lightAccent
    if (!framed) {
        Icon(painterResource(brand.iconRes), contentDescription = null, modifier = modifier.size(size), tint = tint)
        return
    }
    val bg = tint.copy(alpha = if (isDark) 0.18f else 0.12f)
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(modifier.size(size).squircleSurface(color = bg, cornerRadius = size * 0.3f), contentAlignment = Alignment.Center) {
                Icon(painterResource(brand.iconRes), contentDescription = null, modifier = Modifier.size(size * 0.6f), tint = tint)
            }
        }
    } else {
        Surface(modifier = modifier.size(size), shape = CircleShape, color = bg) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(brand.iconRes), contentDescription = null, modifier = Modifier.size(size * 0.6f), tint = tint)
            }
        }
    }
}
