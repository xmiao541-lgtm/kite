package com.kite.proxy.ui.profiles

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Reader
import com.google.zxing.common.HybridBinarizer
import com.kite.proxy.util.FileLogger
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 二维码扫码导入（§5.5）：CameraX Preview + ImageAnalysis + ZXing（纯 Java，无 GMS）。
 * 同时支持相册选图解码。扫到任意文本后交给 SubscriptionParser.sniff 同一入口。
 */
@Composable
fun QrScanScreen(onResult: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        if (!granted) FileLogger.w("ui", "相机权限被拒绝，可使用相册选图")
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bmp = BitmapFactory.decodeStream(input) ?: return@use null
                val w = bmp.width
                val h = bmp.height
                val pixels = IntArray(w * h)
                bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                decodeBitmap(pixels, w, h)
            }
        }.getOrNull()
        if (!text.isNullOrBlank()) onResult(text)
    }

    val handled = remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { executor.shutdownNow() }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("返回") }
            Text("扫码导入", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (hasCamera) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val pv = PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }
                        val providerFuture = ProcessCameraProvider.getInstance(ctx)
                        providerFuture.addListener({
                            val provider = providerFuture.get()
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                            val analyzer = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also { analysis ->
                                    analysis.setAnalyzer(executor) { proxy ->
                                        if (!handled.value) {
                                            val text = decodeImageProxy(proxy)
                                            if (!text.isNullOrBlank() && !handled.value) {
                                                handled.value = true
                                                FileLogger.i("ui", "二维码识别成功")
                                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                    onResult(text)
                                                }
                                            }
                                        }
                                        proxy.close()
                                    }
                                }
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analyzer)
                            }.onFailure { FileLogger.w("ui", "相机启动失败：${it.message}") }
                        }, ContextCompat.getMainExecutor(ctx))
                        pv
                    },
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("需要相机权限才能扫码", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) }) { Text("授予相机权限") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { galleryLauncher.launch("image/*") },
                modifier = Modifier.weight(1f),
            ) { Text("从相册识别") }
            if (hasCamera) {
                OutlinedButton(
                    onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.weight(1f),
                ) { Text("重新授权相机") }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "支持订阅链接、单条节点 URI 或整段 Clash YAML 二维码",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val QR_READER: Reader = MultiFormatReader().apply {
    setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(com.google.zxing.BarcodeFormat.QR_CODE)))
}

private fun decodeBitmap(pixels: IntArray, width: Int, height: Int): String? = runCatching {
    val source = RGBLuminanceSource(width, height, pixels)
    QR_READER.decode(BinaryBitmap(HybridBinarizer(source))).text
}.getOrNull()

private fun decodeImageProxy(proxy: ImageProxy): String? {
    val plane = proxy.planes.firstOrNull() ?: return null
    val w = proxy.width
    val h = proxy.height
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixels = IntArray(w * h)
    for (row in 0 until h) {
        val start = row * rowStride
        for (col in 0 until w) {
            val v = if (start + col < buffer.limit()) buffer.get(start + col).toInt() and 0xFF else 0
            pixels[row * w + col] = (0xFF000000.toInt()) or (v shl 16) or (v shl 8) or v
        }
    }
    return decodeBitmap(pixels, w, h)
}
