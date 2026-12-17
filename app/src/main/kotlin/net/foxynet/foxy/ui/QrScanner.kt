package net.foxynet.foxy.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import net.foxynet.foxy.ui.theme.Foxy
import java.util.concurrent.Executors

/**
 * Add › Scan a QR code: the camera (CameraX) with ZXing decoding on device ("Scanned on this device only"); no
 * Play Services. The camera runs only while this step is on screen (it is bound to the lifecycle and unbound
 * when the step goes away), and frames are dropped while one is being decoded (battery). While not [active] the
 * camera keeps running but nothing is decoded.
 */
@Composable
fun QrScanner(onText: (String) -> Unit, active: Boolean = true, toPaste: (() -> Unit)? = null) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    Column {
        if (granted) {
            val owner = LocalLifecycleOwner.current
            val executor = remember { Executors.newSingleThreadExecutor() }
            var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
            val decoding by rememberUpdatedState(active) // the analyzer below is set up once
            DisposableEffect(Unit) { onDispose { provider?.unbindAll(); executor.shutdown() } }
            AndroidView(
                factory = { context ->
                    val view = PreviewView(context)
                    val future = ProcessCameraProvider.getInstance(context)
                    future.addListener({
                        val p = future.get()
                        provider = p
                        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                        val reader = QRCodeReader()
                        val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
                        var done = false
                        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                        analysis.setAnalyzer(executor) { img ->
                            img.use {
                                if (done || !decoding) return@use
                                val y = it.planes[0]
                                val bytes = ByteArray(y.buffer.remaining()).also { b -> y.buffer.get(b) }
                                val src = PlanarYUVLuminanceSource(bytes, y.rowStride, it.height, 0, 0, it.width, it.height, false)
                                runCatching { reader.decode(BinaryBitmap(HybridBinarizer(src)), hints).text }.getOrNull()?.let { text ->
                                    done = true
                                    ContextCompat.getMainExecutor(context).execute { p.unbindAll(); onText(text) }
                                }
                            }
                        }
                        p.unbindAll()
                        p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }, ContextCompat.getMainExecutor(context))
                    view
                },
                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).border(1.dp, c.border, RoundedCornerShape(16.dp)),
            )
            FText(s.t("ui-qr-hint-camera"), 13.sp, color = c.muted, modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite })
            FText(s.t("ui-qr-local"), 11.sp, color = c.muted, modifier = Modifier.padding(top = 4.dp))
        } else {
            FText(s.t("ui-qr-hint-camera"), 13.sp, color = c.muted)
        }
        if (toPaste != null) TextLink(s.t("ui-qr-paste-instead"), onClick = toPaste)
    }
}
