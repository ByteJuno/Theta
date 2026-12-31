package io.github.bytejuno.thetacore.ui.theme

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.ui.ThetaPairing
import io.github.bytejuno.thetacore.uiStrings

private enum class PairStep { CLOSED, CAMERA, PASTE, REVIEW }

internal object HostPairing : ThetaPairing {
    @Composable
    override fun Actions(enabled: Boolean, preview: (String) -> String?, onConfirm: (String) -> Unit) {
        val strings = uiStrings()
        // Never put codes in saved state, navigation arguments, logs or image files.
        var step by remember { mutableStateOf(PairStep.CLOSED) }
        var code by remember { mutableStateOf("") }
        var destination by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        fun clear() {
            code = ""
            destination = ""
            error = null
            step = PairStep.CLOSED
        }
        fun paste(message: String? = null) {
            clear()
            error = message
            step = PairStep.PASTE
        }
        fun review(input: String) {
            val raw = input.trim()
            val label = if (raw.length in 1..8192) runCatching { preview(raw) }.getOrNull() else null
            if (label.isNullOrBlank()) paste(strings.get(R.string.pair_invalid))
            else {
                code = raw
                destination = label
                error = null
                step = PairStep.REVIEW
            }
        }
        val unavailable = strings.get(R.string.pair_camera_unavailable)
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) step = PairStep.CAMERA else paste(unavailable)
        }
        ThetaActionGroup(Modifier.fillMaxWidth()) {
            ThetaPrimaryButton(onClick = {
                clear()
                runCatching { permission.launch(Manifest.permission.CAMERA) }.onFailure { paste(unavailable) }
            }, enabled = enabled) {
                ThetaActionLabel(strings.get(R.string.pair_scan), R.drawable.ic_chat_camera)
            }
            ThetaSecondaryButton(onClick = { paste() }, enabled = enabled) { Text(strings.get(R.string.pair_paste)) }
        }
        if (step == PairStep.CLOSED) return
        ThetaDialog(
            wide = true,
            title = strings.get(if (step == PairStep.CAMERA) R.string.pair_scan else R.string.pair_title),
            onDismissRequest = ::clear,
            dismissLabel = strings.get(R.string.cancel),
            confirmLabel = strings.get(when (step) {
                PairStep.CAMERA -> R.string.pair_paste
                PairStep.REVIEW -> R.string.pair_connect
                else -> R.string.pair_review
            }),
            confirmEnabled = enabled && (step != PairStep.PASTE || code.isNotBlank()),
            onConfirm = {
                when (step) {
                    PairStep.CAMERA -> paste()
                    PairStep.PASTE -> review(code)
                    PairStep.REVIEW -> {
                        val raw = code
                        clear()
                        if (enabled) onConfirm(raw)
                    }
                    PairStep.CLOSED -> Unit
                }
            },
        ) {
            when (step) {
                PairStep.CAMERA -> {
                    Text(strings.get(R.string.pair_hint))
                    PairCamera({ if (step == PairStep.CAMERA) review(it) },
                        { if (step == PairStep.CAMERA) paste(unavailable) })
                }
                PairStep.PASTE -> {
                    ThetaTextField(code, { code = it.take(8193); error = null }, Modifier.fillMaxWidth(),
                        label = { Text(strings.get(R.string.pair_input)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        singleLine = true)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                PairStep.REVIEW -> {
                    Text(
                        destination,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.heightIn(max = 192.dp).verticalScroll(rememberScrollState()),
                    )
                    Text(strings.get(R.string.pair_trust), style = MaterialTheme.typography.bodyMedium)
                }
                PairStep.CLOSED -> Unit
            }
        }
    }
}

@Composable
private fun PairCamera(onCode: (String) -> Unit, onError: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val code by rememberUpdatedState(onCode)
    val error by rememberUpdatedState(onError)
    val camera = remember(context) {
        BarcodeView(context).apply {
            decoderFactory = DefaultDecoderFactory(
                listOf(BarcodeFormat.QR_CODE), emptyMap<DecodeHintType, Any>(), null, Intents.Scan.MIXED_SCAN,
            )
            setUseTextureView(true)
        }
    }
    AndroidView(factory = { camera }, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
    DisposableEffect(camera, lifecycle) {
        var active = true
        camera.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() = Unit
            override fun previewStopped() = Unit
            override fun cameraClosed() = Unit
            override fun cameraError(exception: Exception) { if (active) error() }
        })
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runCatching {
                    camera.decodeSingle { if (active) code(it.text) }
                    camera.resume()
                }.onFailure { error() }
            } else if (event == Lifecycle.Event.ON_PAUSE) camera.pause()
        }
        lifecycle.addObserver(observer)
        onDispose {
            active = false
            lifecycle.removeObserver(observer)
            camera.stopDecoding()
            camera.pause()
        }
    }
}
