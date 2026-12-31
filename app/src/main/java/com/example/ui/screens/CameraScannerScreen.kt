package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.data.CropQuad
import com.example.engine.DocumentCornerDetector
import com.example.ui.CameraMode
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@Composable
fun CameraScannerScreen(
    mode: CameraMode,
    createTempFile: () -> File,
    onCapturedFilesConfirmed: (List<Pair<String, CropQuad?>>) -> Unit,
    onAnalyzeWithAi: (String) -> Unit,
    onGalleryUrisPicked: (List<Uri>) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    val isSingleShot = mode is CameraMode.RetakePage

    val singleGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) onGalleryUrisPicked(listOf(uri))
    }

    val multiGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 30),
    ) { uris ->
        if (uris.isNotEmpty()) onGalleryUrisPicked(uris)
    }

    val capturedItems = remember { mutableStateListOf<Pair<String, CropQuad?>>() }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var autoDetectEnabled by remember { mutableStateOf(true) }
    var detectedQuad by remember { mutableStateOf<CropQuad?>(null) }
    var analysisAspect by remember { mutableStateOf(3f / 4f) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val lastAnalysisTs = remember { AtomicLong(0L) }

    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdownNow() }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(flashMode)
            .build()
    }

    LaunchedEffect(flashMode) {
        imageCapture.flashMode = flashMode
    }

    LaunchedEffect(autoDetectEnabled) {
        if (!autoDetectEnabled) {
            detectedQuad = null
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    BackHandler(onBack = onCancel)

    val modeLabel = when (mode) {
        is CameraMode.CreateNewDocument -> "Scan Document"
        is CameraMode.InsertPages -> "Insert Page"
        is CameraMode.RetakePage -> "Retake Page ${mode.pageIndex + 1}"
    }

    val accentColor = MaterialTheme.colorScheme.primary
    val detectedGreen = Color(0xFF22C55E)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCameraPermission && cameraError == null) {
            var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

            DisposableEffect(lifecycleOwner, previewViewRef, autoDetectEnabled) {
                val view = previewViewRef ?: return@DisposableEffect onDispose {}
                val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                val mainExecutor = ContextCompat.getMainExecutor(context)
                cameraProviderFuture.addListener(
                    {
                        runCatching {
                            val provider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = view.surfaceProvider
                            }
                            provider.unbindAll()

                            if (autoDetectEnabled) {
                                val analyzer = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                    try {
                                        val now = System.currentTimeMillis()
                                        if (now - lastAnalysisTs.get() >= 100L) {
                                            lastAnalysisTs.set(now)
                                            val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
                                            val uprightW = if (rot == 90 || rot == 270) imageProxy.height else imageProxy.width
                                            val uprightH = if (rot == 90 || rot == 270) imageProxy.width else imageProxy.height
                                            val aspect = if (uprightH > 0) uprightW.toFloat() / uprightH.toFloat() else 0.75f
                                            val rawQuad = DocumentCornerDetector.detectFromImageProxy(imageProxy)
                                            mainExecutor.execute {
                                                analysisAspect = aspect
                                                detectedQuad = if (rawQuad != null) {
                                                    DocumentCornerDetector.smoothQuad(detectedQuad, rawQuad, alpha = 0.36f)
                                                } else {
                                                    null
                                                }
                                            }
                                        }
                                    } finally {
                                        imageProxy.close()
                                    }
                                }
                                provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageCapture,
                                    analyzer,
                                )
                            } else {
                                provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageCapture,
                                )
                            }
                        }.onFailure { err ->
                            cameraError = err.message ?: "Camera unavailable on this device"
                        }
                    },
                    mainExecutor,
                )
                onDispose {
                    runCatching { cameraProviderFuture.get().unbindAll() }
                }
            }

            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Live Auto-Detected Document Polygon OR Manual Reticle Guides
            Canvas(modifier = Modifier.fillMaxSize()) {
                val activeQuad = if (autoDetectEnabled) detectedQuad else null
                if (activeQuad != null) {
                    val viewAspect = if (size.height > 0f) size.width / size.height else 0.56f
                    val (drawW, drawH) = if (analysisAspect > viewAspect) {
                        (size.height * analysisAspect) to size.height
                    } else {
                        size.width to (size.width / analysisAspect)
                    }
                    val offsetX = (size.width - drawW) / 2f
                    val offsetY = (size.height - drawH) / 2f
                    val pts = activeQuad.asPoints().map {
                        Offset(offsetX + it.x * drawW, offsetY + it.y * drawH)
                    }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    drawPath(path, color = detectedGreen.copy(alpha = 0.22f))
                    drawPath(
                        path = path,
                        color = detectedGreen,
                        style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    pts.forEach { pt ->
                        drawCircle(Color.White, radius = 9.dp.toPx(), center = pt)
                        drawCircle(detectedGreen, radius = 6.dp.toPx(), center = pt)
                    }
                } else {
                    val marginX = size.width * 0.08f
                    val marginYTop = size.height * 0.18f
                    val marginYBottom = size.height * 0.24f
                    val left = marginX
                    val right = size.width - marginX
                    val top = marginYTop
                    val bottom = size.height - marginYBottom
                    val cornerLen = 36.dp.toPx()
                    val strokeW = 3.dp.toPx()
                    val guideColor = Color.White.copy(alpha = if (autoDetectEnabled) 0.55f else 0.88f)

                    drawRect(
                        color = Color.Black.copy(alpha = 0.20f),
                        topLeft = Offset.Zero,
                        size = Size(size.width, top),
                    )
                    drawRect(
                        color = Color.Black.copy(alpha = 0.20f),
                        topLeft = Offset(0f, bottom),
                        size = Size(size.width, size.height - bottom),
                    )

                    drawLine(guideColor, Offset(left, top), Offset(left + cornerLen, top), strokeW, StrokeCap.Round)
                    drawLine(guideColor, Offset(left, top), Offset(left, top + cornerLen), strokeW, StrokeCap.Round)

                    drawLine(guideColor, Offset(right, top), Offset(right - cornerLen, top), strokeW, StrokeCap.Round)
                    drawLine(guideColor, Offset(right, top), Offset(right, top + cornerLen), strokeW, StrokeCap.Round)

                    drawLine(guideColor, Offset(left, bottom), Offset(left + cornerLen, bottom), strokeW, StrokeCap.Round)
                    drawLine(guideColor, Offset(left, bottom), Offset(left, bottom - cornerLen), strokeW, StrokeCap.Round)

                    drawLine(guideColor, Offset(right, bottom), Offset(right - cornerLen, bottom), strokeW, StrokeCap.Round)
                    drawLine(guideColor, Offset(right, bottom), Offset(right, bottom - cornerLen), strokeW, StrokeCap.Round)
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(72.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = cameraError ?: stringResource(R.string.camera_permission_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.camera_permission_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(24.dp))
                if (!hasCameraPermission) {
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.camera_grant_permission))
                    }
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedButton(
                    onClick = {
                        val req = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        if (isSingleShot) singleGalleryLauncher.launch(req) else multiGalleryLauncher.launch(req)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_pick_gallery))
                }
            }
        }

        // Top Bar Controls + Auto/Manual Corner Detection Toggle
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.48f),
                ) {
                    IconButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("camera_back_btn"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = Color.White,
                        )
                    }
                }

                // Auto / Manual Corner Detect Toggle Pill
                if (hasCameraPermission && cameraError == null) {
                    val pillColor by animateColorAsState(
                        targetValue = if (autoDetectEnabled) accentColor else Color.Black.copy(alpha = 0.56f),
                        label = "detect_pill_color",
                    )
                    Surface(
                        onClick = { autoDetectEnabled = !autoDetectEnabled },
                        shape = RoundedCornerShape(22.dp),
                        color = pillColor,
                        border = BorderStroke(
                            1.dp,
                            Color.White.copy(alpha = if (autoDetectEnabled) 0.4f else 0.25f),
                        ),
                        modifier = Modifier.testTag("camera_auto_detect_toggle"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (autoDetectEnabled) Icons.Outlined.AutoFixHigh else Icons.Outlined.CropFree,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (autoDetectEnabled) "Auto Corners: ON" else "Manual Mode",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White,
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Black.copy(alpha = 0.45f),
                    ) {
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.48f),
                ) {
                    IconButton(
                        onClick = {
                            flashMode = when (flashMode) {
                                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                                else -> ImageCapture.FLASH_MODE_AUTO
                            }
                        },
                        modifier = Modifier.testTag("camera_flash_btn"),
                    ) {
                        Icon(
                            imageVector = when (flashMode) {
                                ImageCapture.FLASH_MODE_ON -> Icons.Outlined.FlashOn
                                ImageCapture.FLASH_MODE_OFF -> Icons.Outlined.FlashOff
                                else -> Icons.Outlined.FlashAuto
                            },
                            contentDescription = stringResource(R.string.cd_flash_toggle),
                            tint = Color.White,
                        )
                    }
                }
            }

            if (hasCameraPermission && cameraError == null) {
                Spacer(Modifier.height(8.dp))
                val statusText = when {
                    !autoDetectEnabled -> "Manual mode · adjust corners later in Resize"
                    detectedQuad != null -> "Page corners locked"
                    else -> "Point camera at a document page"
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (autoDetectEnabled && detectedQuad != null) {
                        detectedGreen.copy(alpha = 0.85f)
                    } else {
                        Color.Black.copy(alpha = 0.48f)
                    },
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }

        // Bottom Controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.48f))
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                onClick = {
                    val req = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (isSingleShot) singleGalleryLauncher.launch(req) else multiGalleryLauncher.launch(req)
                },
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.16f),
                modifier = Modifier
                    .size(54.dp)
                    .testTag("camera_gallery_btn"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.PhotoLibrary,
                        contentDescription = stringResource(R.string.cd_gallery_pick),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            val shutterScale by animateFloatAsState(
                targetValue = if (isCapturing) 0.88f else 1f,
                animationSpec = spring(dampingRatio = 0.55f),
                label = "shutter_scale",
            )
            Surface(
                onClick = {
                    if (isCapturing || !hasCameraPermission || cameraError != null) return@Surface
                    isCapturing = true
                    val capturedQuad = if (autoDetectEnabled) detectedQuad else null
                    val outFile = createTempFile()
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
                    imageCapture.takePicture(
                        outputOptions,
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                isCapturing = false
                                val entry = outFile.absolutePath to capturedQuad
                                if (isSingleShot) {
                                    onCapturedFilesConfirmed(listOf(entry))
                                } else {
                                    capturedItems.add(entry)
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                isCapturing = false
                                outFile.delete()
                            }
                        },
                    )
                },
                shape = CircleShape,
                color = Color.Transparent,
                border = BorderStroke(
                    4.dp,
                    if (autoDetectEnabled && detectedQuad != null) detectedGreen else Color.White,
                ),
                modifier = Modifier
                    .size(76.dp)
                    .scale(shutterScale)
                    .testTag("camera_shutter_btn"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                )
            }

            if (!isSingleShot && capturedItems.isNotEmpty()) {
                Surface(
                    onClick = { onCapturedFilesConfirmed(capturedItems.toList()) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("camera_done_btn"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = File(capturedItems.last().first),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${capturedItems.size}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = stringResource(R.string.action_done),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                Surface(
                    onClick = {
                        if (isCapturing || !hasCameraPermission || cameraError != null) return@Surface
                        isCapturing = true
                        val outFile = createTempFile()
                        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
                        imageCapture.takePicture(
                            outputOptions,
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    isCapturing = false
                                    onAnalyzeWithAi(outFile.absolutePath)
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    isCapturing = false
                                    outFile.delete()
                                }
                            },
                        )
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .height(54.dp)
                        .testTag("camera_ai_snap_btn"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.AutoFixHigh,
                            contentDescription = "AI Smart Scan",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "AI",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
    }
}
