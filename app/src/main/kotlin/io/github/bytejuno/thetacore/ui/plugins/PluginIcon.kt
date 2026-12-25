package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.loadPluginIcon
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PluginIcon(spec: PluginIconSpec) {
    val context = LocalContext.current
    var image by remember(spec) { mutableStateOf<ImageBitmap?>(null) }
    if (spec.preview != null || spec.version != null) {
        LaunchedEffect(spec) {
            image = withContext(Dispatchers.IO) {
                val apk = spec.type == MarketPluginType.CODE || spec.type == MarketPluginType.HOOK
                loadPluginIcon(context.filesDir, spec.id, spec.version, apk, spec.preview)?.asImageBitmap()
            }
        }
    }
    val bitmap = image
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = Modifier.size(28.dp))
    } else {
        val colors = MaterialTheme.colorScheme
        val drawable = spec.fallback
        val accent = when (drawable) {
            R.drawable.ic_theta_wakeup -> Color(0xFF087D69)
            R.drawable.ic_theta_hapi -> Color(0xFF6352CD)
            R.drawable.ic_theta_pcbridge -> Color(0xFF2554C7)
            R.drawable.ic_theta_themes -> Color(0xFFB86417)
            else -> null
        }
        val tint = when {
            accent == null -> colors.primary
            colors.surface.luminance() < 0.35f -> lerp(accent, Color.White, 0.48f)
            else -> accent
        }
        Icon(painterResource(drawable), contentDescription = null, modifier = Modifier.size(28.dp), tint = tint)
    }
}
