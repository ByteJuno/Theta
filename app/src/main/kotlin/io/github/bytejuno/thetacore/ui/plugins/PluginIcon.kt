package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.isDarkMonochromeIcon
import io.github.bytejuno.thetacore.plugin.loadPluginIcon
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun PluginIcon(spec: PluginIconSpec, framed: Boolean = false) {
    val context = LocalContext.current
    var loaded by remember(spec) { mutableStateOf<Pair<ImageBitmap, Boolean>?>(null) }
    if (spec.preview != null || spec.version != null) {
        LaunchedEffect(spec) {
            loaded = withContext(Dispatchers.IO) {
                val apk = spec.type == MarketPluginType.CODE || spec.type == MarketPluginType.HOOK
                loadPluginIcon(context.filesDir, spec.id, spec.version, apk, spec.preview)?.let { raw ->
                    raw.asImageBitmap() to isDarkMonochromeIcon(raw)
                }
            }
        }
    }
    val glyphSize = if (framed) 26.dp else 28.dp
    val glyph: @Composable () -> Unit = {
        val colors = MaterialTheme.colorScheme
        val isDarkSurface = colors.surface.luminance() < 0.5f
        val entry = loaded
        if (entry != null) {
            val (bitmap, darkMono) = entry
            val colorFilter = if (isDarkSurface && darkMono) ColorFilter.tint(colors.onSurface) else null
            Image(bitmap, contentDescription = null, modifier = Modifier.size(glyphSize), colorFilter = colorFilter)
        } else {
            val drawable = spec.fallback
            when (drawable) {
                R.drawable.ic_theta_coloros -> Image(
                    painterResource(drawable),
                    contentDescription = null,
                    modifier = Modifier.size(glyphSize),
                )
                R.drawable.ic_theta_magpie -> Icon(
                    painterResource(drawable),
                    contentDescription = null,
                    modifier = Modifier.size(glyphSize),
                    tint = colors.onSurface,
                )
                else -> {
                    val accent = when (drawable) {
                        R.drawable.ic_theta_wakeup -> Color(0xFF087D69)
                        R.drawable.ic_theta_hapi -> Color(0xFFF25562)
                        R.drawable.ic_theta_pcbridge -> Color(0xFF2554C7)
                        R.drawable.ic_theta_themes -> Color(0xFFB86417)
                        else -> null
                    }
                    val tint = when {
                        accent == null -> colors.primary
                        drawable == R.drawable.ic_theta_hapi && colors.surface.luminance() < 0.35f -> lerp(accent, Color.White, 0.22f)
                        colors.surface.luminance() < 0.35f -> lerp(accent, Color.White, 0.48f)
                        else -> accent
                    }
                    Icon(painterResource(drawable), contentDescription = null, modifier = Modifier.size(glyphSize), tint = tint)
                }
            }
        }
    }
    if (!framed) {
        glyph()
        return
    }
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val tileBg = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
    val rim = colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.18f)
    if (tokens.hyper) {
        val corner = thetaCorner(Corner.CONTROL)
        WithSafeSquircle {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .squircleSurface(color = tileBg, cornerRadius = corner)
                    .squircleBorder(0.5.dp, rim, cornerRadius = corner),
                contentAlignment = Alignment.Center,
            ) { glyph() }
        }
    } else {
        Surface(
            modifier = Modifier.size(44.dp),
            shape = thetaShape(Corner.CONTROL),
            color = tileBg,
            border = BorderStroke(0.5.dp, rim),
        ) {
            Box(contentAlignment = Alignment.Center) { glyph() }
        }
    }
}
