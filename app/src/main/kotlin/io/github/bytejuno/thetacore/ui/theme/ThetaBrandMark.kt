package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.R

/** Renders the Theta brand mark with guaranteed 25% rounded corners matching its 18/72 vector radius. */
@Composable
internal fun ThetaBrandMark(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.ic_theta_mark),
        contentDescription = null,
        modifier = modifier.clip(RoundedCornerShape(percent = 25)),
    )
}

internal fun thetaMascotResource(dark: Boolean) =
    if (dark) R.drawable.theta_mascot_pearl else R.drawable.theta_mascot_blue

@Composable
internal fun ThetaMascot(modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Image(painterResource(thetaMascotResource(dark)), contentDescription = null, modifier = modifier)
}
