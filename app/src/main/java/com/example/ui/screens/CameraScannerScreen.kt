package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Rational
import android.view.Surface
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoAwesome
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.data.CameraScanMode
import com.example.data.CropQuad
import com.example.engine.DocumentCornerDetector
import com.example.engine.ImagePipeline
import com.example.engine.QuadMath
import com.example.ui.CameraMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    val haptics = LocalHapticFeedback.current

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

    val scope = rememberCoroutineScope()
    val capturedItems = remember { mutableStateListOf<Pair<String, CropQuad?>>() }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var scanMode by remember { mutableStateOf(CameraScanMode.AUTO_CAPTURE) }
    var detectedQuad by remember { mutableStateOf<CropQuad?>(null) }
    var detectionConfidence by remember { mutableFloatStateOf(0f) }
    var detectionSource by remember { mutableStateOf(QuadMath.DetectionSource.NONE) }
    var stabilityProgress by remember { mutableFloatStateOf(0f) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val detectEnabled = scanMode != CameraScanMode.MANUAL
    val currentScanMode by rememberUpdatedState(scanMode)
    val currentIsCapturing by rememberUpdatedState(isCapturing)
    val currentDetectedQuad by rememberUpdatedState(detectedQuad)

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val lastAnalysisTs = remember { AtomicLong(0L) }
    val cornerTracker = remember { DocumentCornerDetector.CornerTracker() }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) {
            DocumentCornerDetector.ensureInitialized(context.applicationContext)
        }
    }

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

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(130)
            showShutterFlash = false
        }
    }

    LaunchedEffect(scanMode) {
        if (scanMode == CameraScanMode.MANUAL) {
            cornerTracker.reset()
            detectedQuad = null
            detectionConfidence = 0f
            detectionSource = QuadMath.DetectionSource.NONE
            stabilityProgress = 0f
        } else if (scanMode == CameraScanMode.EDGE_GUIDE) {
            stabilityProgress = 0f
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun takeHighQualityShot(forceManualQuad: Boolean) {
        val capturedQuad = if (!forceManualQuad && currentScanMode != CameraScanMode.MANUAL) {
            currentDetectedQuad
        } else {
            null
        }
        val outFile = createTempFile()
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        showShutterFlash = true
        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    // Re-detect corners on the actual captured high-res photo for sharper alignment
                    scope.launch {
                        val finalQuad = if (!forceManualQuad && currentScanMode != CameraScanMode.MANUAL) {
                            withContext(Dispatchers.Default) {
                                val photoBmp = ImagePipeline.decodeOrientedBitmap(outFile.absolutePath, 1024)
                                try {
                                    photoBmp?.let { DocumentCornerDetector.detectFromBitmap(it) } ?: capturedQuad
                                } finally {
                                    photoBmp?.recycle()
                                }
                            }
                        } else {
                            null
                        }
                        isCapturing = false
                        val entry = outFile.absolutePath to finalQuad
                        if (isSingleShot) {
                            onCapturedFilesConfirmed(listOf(entry))
                        } else {
                            capturedItems.add(entry)
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    outFile.delete()
                }
            },
        )
    }

    fun performCapture(forceManualQuad: Boolean = false) {
        if (currentIsCapturing || !hasCameraPermission || cameraError != null) return
        isCapturing = true
        cornerTracker.markCaptured(cooldownMs = 2000L)
        stabilityProgress = 0f

        val cam = boundCamera
        val pv = previewViewRef
        if (cam != null && pv != null) {
            // Focus and meter on frame center right before taking the high-quality photo
            val fired = AtomicBoolean(false)
            val mainExecutor = ContextCompat.getMainExecutor(context)
            val triggerShot = {
                if (fired.compareAndSet(false, true)) {
                    takeHighQualityShot(forceManualQuad)
                }
            }
            runCatching {
                val centerPt = pv.meteringPointFactory.createPoint(0.5f, 0.5f)
                val action = FocusMeteringAction.Builder(
                    centerPt,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                )
                    .setAutoCancelDuration(2, TimeUnit.SECONDS)
                    .build()
                val afFuture = cam.cameraControl.startFocusAndMetering(action)
                afFuture.addListener({ triggerShot() }, mainExecutor)
                pv.postDelayed({ triggerShot() }, 650L)
            }.onFailure {
                triggerShot()
            }
        } else {
            takeHighQualityShot(forceManualQuad)
        }
    }

    val currentPerformCapture by rememberUpdatedState(::performCapture)

    BackHandler(onBack = onCancel)

    val modeLabel = when (mode) {
        is CameraMode.CreateNewDocument -> "Smart Scan"
        is CameraMode.InsertPages -> "Insert Page"
        is CameraMode.RetakePage -> "Retake Page ${mode.pageIndex + 1}"
    }

    val detectedGreen = Color(0xFF22C55E)
    val lockingAmber = Color(0xFFF59E0B)
    val accentColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("camera_scanner_screen"),
    ) {
        if (hasCameraPermission && cameraError == null) {
            DisposableEffect(lifecycleOwner, previewViewRef, detectEnabled) {
                val view = previewViewRef ?: return@DisposableEffect onDispose {}
                val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
                val mainExecutor = ContextCompat.getMainExecutor(context)
                var disposed = false

                cameraProviderFuture.addListener(
                    {
                        if (disposed) return@addListener
                        view.post {
                            if (disposed) return@post
                            runCatching {
                                val provider = cameraProviderFuture.get()
                                val displayRotation = view.display?.rotation ?: Surface.ROTATION_0
                                val preview = Preview.Builder()
                                    .setTargetRotation(displayRotation)
                                    .build()
                                    .also { it.surfaceProvider = view.surfaceProvider }

                                imageCapture.targetRotation = displayRotation

                                // Share one ViewPort across Preview, Analysis, and Capture so corners align 1:1
                                val sharedViewPort = view.viewPort ?: ViewPort.Builder(
                                    Rational(view.width.coerceAtLeast(3), view.height.coerceAtLeast(4)),
                                    displayRotation,
                                ).setScaleType(ViewPort.FILL_CENTER).build()

                                val useCaseGroupBuilder = UseCaseGroup.Builder()
                                    .setViewPort(sharedViewPort)
                                    .addUseCase(preview)
                                    .addUseCase(imageCapture)

                                if (detectEnabled) {
                                    val analyzer = ImageAnalysis.Builder()
                                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                        .setTargetRotation(displayRotation)
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                    analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                        try {
                                            val now = System.currentTimeMillis()
                                            // Rate-limit live inference (~4.5 fps) so preview stays silky smooth
                                            if (now - lastAnalysisTs.get() >= 220L && !currentIsCapturing) {
                                                lastAnalysisTs.set(now)
                                                val rawResult = DocumentCornerDetector.detectFromRgbaImageProxy(imageProxy)
                                                val tracked = cornerTracker.update(rawResult)

                                                mainExecutor.execute {
                                                    detectedQuad = tracked.quad
                                                    detectionConfidence = tracked.confidence
                                                    detectionSource = tracked.source
                                                    stabilityProgress = if (currentScanMode == CameraScanMode.AUTO_CAPTURE) {
                                                        tracked.stabilityProgress
                                                    } else {
                                                        0f
                                                    }
                                                    if (tracked.readyToAutoCapture &&
                                                        currentScanMode == CameraScanMode.AUTO_CAPTURE &&
                                                        !currentIsCapturing
                                                    ) {
                                                        currentPerformCapture(false)
                                                    }
                                                }
                                            }
                                        } finally {
                                            imageProxy.close()
                                        }
                                    }
                                    useCaseGroupBuilder.addUseCase(analyzer)
                                }

                                provider.unbindAll()
                                boundCamera = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    useCaseGroupBuilder.build(),
                                )
                            }.onFailure { err ->
                                cameraError = err.message ?: "Camera unavailable on this device"
                            }
                        }
                    },
                    mainExecutor,
                )
                onDispose {
                    disposed = true
                    boundCamera = null
                    runCatching {
                        if (cameraProviderFuture.isDone) {
                            cameraProviderFuture.get().unbindAll()
                        }
                    }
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

            // Live 4-Corner Polygon Overlay (with confidence tint + corner handles) OR Manual Reticle
            val animatedPolyColor by animateColorAsState(
                targetValue = when {
                    scanMode == CameraScanMode.AUTO_CAPTURE && stabilityProgress >= 0.35f -> detectedGreen
                    detectionConfidence >= 0.56f -> detectedGreen
                    else -> lockingAmber
                },
                animationSpec = tween(180),
                label = "poly_color",
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val activeQuad = if (detectEnabled) detectedQuad else null
                if (activeQuad != null) {
                    // Shared ViewPort aligns normalized cropRect coords 1:1 with the visible PreviewView
                    val pts = activeQuad.asPoints().map {
                        Offset(it.x * size.width, it.y * size.height)
                    }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    drawPath(path, color = animatedPolyColor.copy(alpha = 0.20f))
                    drawPath(
                        path = path,
                        color = animatedPolyColor,
                        style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    pts.forEach { pt ->
                        drawCircle(Color.White, radius = 9.5.dp.toPx(), center = pt)
                        drawCircle(animatedPolyColor, radius = 6.dp.toPx(), center = pt)
                    }
                } else {
                    val marginX = size.width * 0.08f
                    val marginYTop = size.height * 0.20f
                    val marginYBottom = size.height * 0.24f
                    val left = marginX
                    val right = size.width - marginX
                    val top = marginYTop
                    val bottom = size.height - marginYBottom
                    val cornerLen = 36.dp.toPx()
                    val strokeW = 3.dp.toPx()
                    val guideColor = Color.White.copy(alpha = if (detectEnabled) 0.55f else 0.88f)

                    drawRect(
                        color = Color.Black.copy(alpha = 0.22f),
                        topLeft = Offset.Zero,
                        size = Size(size.width, top),
                    )
                    drawRect(
                        color = Color.Black.copy(alpha = 0.22f),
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

            // Brief white flash feedback on auto/manual capture
            if (showShutterFlash) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.55f)),
                )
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

        // Top Bar Controls + In-App 3-Mode Scanner Selector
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
                    color = Color.Black.copy(alpha = 0.50f),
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

                // 3-Mode Built-in Scanner Switcher (Auto Scan / Edge Detect / Manual)
                if (hasCameraPermission && cameraError == null) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color.Black.copy(alpha = 0.58f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.testTag("camera_mode_selector"),
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            CameraScanMode.entries.forEach { option ->
                                val selected = scanMode == option
                                Surface(
                                    onClick = { scanMode = option },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (selected) accentColor else Color.Transparent,
                                    modifier = Modifier.testTag("camera_mode_${option.name.lowercase()}"),
                                ) {
                                    Text(
                                        text = when (option) {
                                            CameraScanMode.AUTO_CAPTURE -> "Auto"
                                            CameraScanMode.EDGE_GUIDE -> "Edges"
                                            CameraScanMode.MANUAL -> "Manual"
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                        color = if (selected) Color.White else Color.White.copy(alpha = 0.78f),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    )
                                }
                            }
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
                    color = Color.Black.copy(alpha = 0.50f),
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
                val engineTag = if (detectionSource != QuadMath.DetectionSource.NONE) " · ${detectionSource.label}" else ""
                val statusText = when {
                    scanMode == CameraScanMode.MANUAL -> "Manual frame · crop later in Resize"
                    scanMode == CameraScanMode.AUTO_CAPTURE && stabilityProgress >= 0.7f -> "Hold steady — snapping…$engineTag"
                    scanMode == CameraScanMode.AUTO_CAPTURE && detectedQuad != null -> "Corners locked — hold steady$engineTag"
                    scanMode == CameraScanMode.EDGE_GUIDE && detectedQuad != null -> "Corners locked — tap shutter$engineTag"
                    DocumentCornerDetector.isNeuralEngineReady() -> "DocAligner AI active — align page"
                    else -> "Align a document page inside the frame"
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = when {
                        detectEnabled && stabilityProgress >= 0.5f -> detectedGreen.copy(alpha = 0.88f)
                        detectEnabled && detectedQuad != null -> Color.Black.copy(alpha = 0.65f)
                        else -> Color.Black.copy(alpha = 0.48f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (detectEnabled) Icons.Outlined.AutoFixHigh else Icons.Outlined.CropFree,
                            contentDescription = null,
                            tint = if (detectEnabled && detectedQuad != null) Color.White else Color.White.copy(alpha = 0.8f),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
                    }
                }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.54f))
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!isSingleShot && capturedItems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${capturedItems.size} page${if (capturedItems.size == 1) "" else "s"} ready",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                    Surface(
                        onClick = {
                            val removed = capturedItems.removeAt(capturedItems.lastIndex)
                            runCatching { File(removed.first).delete() }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        modifier = Modifier.testTag("camera_undo_last_btn"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = "Undo last capture",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Undo Last",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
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

                // Shutter button with live Auto-Capture stability progress ring
                val shutterScale by animateFloatAsState(
                    targetValue = if (isCapturing) 0.88f else 1f,
                    animationSpec = spring(dampingRatio = 0.55f),
                    label = "shutter_scale",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(84.dp)
                        .scale(shutterScale),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 4.5.dp.toPx()
                        drawCircle(
                            color = if (detectEnabled && detectedQuad != null) {
                                detectedGreen.copy(alpha = 0.4f)
                            } else {
                                Color.White.copy(alpha = 0.9f)
                            },
                            style = Stroke(width = stroke),
                        )
                        if (scanMode == CameraScanMode.AUTO_CAPTURE && stabilityProgress > 0.02f) {
                            drawArc(
                                color = detectedGreen,
                                startAngle = -90f,
                                sweepAngle = 360f * stabilityProgress.coerceIn(0f, 1f),
                                useCenter = false,
                                style = Stroke(width = stroke + 1.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }

                    Surface(
                        onClick = { performCapture(forceManualQuad = false) },
                        shape = CircleShape,
                        color = Color.White,
                        modifier = Modifier
                            .size(64.dp)
                            .testTag("camera_shutter_btn"),
                    ) {}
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
                                Icons.Outlined.AutoAwesome,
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
}
