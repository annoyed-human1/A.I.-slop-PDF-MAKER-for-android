package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.util.Rational
import android.view.Surface
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SquareFoot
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.data.CameraAspectRatio
import com.example.data.CropQuad
import com.example.data.ScanEngineMode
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

private enum class FocusUiState {
    IDLE,
    FOCUSING,
    LOCKED,
    FAILED,
}

@OptIn(ExperimentalCamera2Interop::class)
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
    var engineMode by remember { mutableStateOf(ScanEngineMode.DOCUMENTS) }
    var aspectRatio by remember { mutableStateOf(CameraAspectRatio.RATIO_4_3) }
    var autoSnapEnabled by remember { mutableStateOf(true) }
    var detectedQuad by remember { mutableStateOf<CropQuad?>(null) }
    var detectionConfidence by remember { mutableFloatStateOf(0f) }
    var detectionSource by remember { mutableStateOf(QuadMath.DetectionSource.NONE) }
    var stabilityProgress by remember { mutableFloatStateOf(0f) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var focusUiState by remember { mutableStateOf(FocusUiState.IDLE) }
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }
    var lastFocusNorm by remember { mutableStateOf<Offset?>(null) }
    var focusLocked by remember { mutableStateOf(false) }
    var focusRequestNonce by remember { mutableIntStateOf(0) }
    var showFocusReticle by remember { mutableStateOf(false) }

    val detectEnabled = engineMode != ScanEngineMode.MANUAL
    val currentEngineMode by rememberUpdatedState(engineMode)
    val currentAspectRatio by rememberUpdatedState(aspectRatio)
    val currentViewfinderSize by rememberUpdatedState(viewfinderSize)
    val currentAutoSnapEnabled by rememberUpdatedState(autoSnapEnabled)
    val currentIsCapturing by rememberUpdatedState(isCapturing)
    val currentDetectedQuad by rememberUpdatedState(detectedQuad)
    val currentFocusLocked by rememberUpdatedState(focusLocked)
    val currentFocusUiState by rememberUpdatedState(focusUiState)

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val lastAnalysisTs = remember { AtomicLong(0L) }
    val focusCounter = remember { AtomicLong(0L) }
    val cornerTracker = remember { DocumentCornerDetector.CornerTracker() }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) {
            DocumentCornerDetector.ensureInitialized(context.applicationContext)
        }
    }

    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdownNow() }
    }

    val aspectRatioStrategy = remember(aspectRatio) {
        when (aspectRatio) {
            CameraAspectRatio.RATIO_4_3, CameraAspectRatio.RATIO_1_1 ->
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            CameraAspectRatio.RATIO_16_9, CameraAspectRatio.FULL ->
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
    }

    val imageCapture = remember(aspectRatioStrategy) {
        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(aspectRatioStrategy)
            .build()
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(resolutionSelector)
            .setJpegQuality(95)
            .setFlashMode(flashMode)
            .build()
    }

    LaunchedEffect(flashMode, imageCapture) {
        imageCapture.flashMode = flashMode
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(130)
            showShutterFlash = false
        }
    }

    LaunchedEffect(engineMode, aspectRatio) {
        // Strictly reset tracking state whenever user switches scan engine or aspect ratio
        cornerTracker.reset()
        lastAnalysisTs.set(0L)
        detectedQuad = null
        detectionConfidence = 0f
        detectionSource = QuadMath.DetectionSource.NONE
        stabilityProgress = 0f
    }

    LaunchedEffect(aspectRatio) {
        focusLocked = false
        focusUiState = FocusUiState.IDLE
        showFocusReticle = false
        lastFocusNorm = null
    }

    LaunchedEffect(autoSnapEnabled) {
        if (!autoSnapEnabled) {
            stabilityProgress = 0f
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(focusRequestNonce, focusUiState, focusLocked) {
        if (showFocusReticle && !focusLocked && (focusUiState == FocusUiState.LOCKED || focusUiState == FocusUiState.FAILED)) {
            delay(1500)
            showFocusReticle = false
        }
    }

    fun applyContinuousAf(camera: Camera) {
        runCatching {
            val cam2 = Camera2CameraControl.from(camera.cameraControl)
            cam2.captureRequestOptions = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                )
                .build()
        }
    }

    fun focusAtPixel(
        pixel: Offset,
        lock: Boolean,
        displayReticle: Boolean,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        val cam = boundCamera
        val pv = previewViewRef
        if (cam == null || pv == null || pv.width <= 0 || pv.height <= 0) {
            onComplete?.invoke(false)
            return
        }
        val px = pixel.x.coerceIn(0f, pv.width.toFloat())
        val py = pixel.y.coerceIn(0f, pv.height.toFloat())
        val reqId = focusCounter.incrementAndGet()

        if (displayReticle) {
            focusTapOffset = Offset(px, py)
            lastFocusNorm = Offset(px / pv.width.toFloat(), py / pv.height.toFloat())
            focusUiState = FocusUiState.FOCUSING
            showFocusReticle = true
            focusRequestNonce++
        }

        val mainExecutor = ContextCompat.getMainExecutor(context)
        runCatching {
            val meteringPt = pv.meteringPointFactory.createPoint(px, py)
            val builder = FocusMeteringAction.Builder(
                meteringPt,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
            )
            if (lock) {
                builder.disableAutoCancel()
            } else {
                builder.setAutoCancelDuration(5, TimeUnit.SECONDS)
            }
            val afFuture = cam.cameraControl.startFocusAndMetering(builder.build())
            afFuture.addListener(
                {
                    val success = runCatching { afFuture.get().isFocusSuccessful }.getOrDefault(false)
                    if (focusCounter.get() == reqId) {
                        focusUiState = if (success) FocusUiState.LOCKED else FocusUiState.FAILED
                        if (success && displayReticle) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                    onComplete?.invoke(success)
                },
                mainExecutor,
            )
        }.onFailure {
            if (focusCounter.get() == reqId) {
                focusUiState = FocusUiState.FAILED
            }
            onComplete?.invoke(false)
        }
    }

    fun preferredFocusPixel(pv: PreviewView): Offset {
        val w = pv.width.toFloat()
        val h = pv.height.toFloat()
        val norm = lastFocusNorm
        if (norm != null && currentFocusLocked) {
            return Offset((norm.x * w).coerceIn(0f, w), (norm.y * h).coerceIn(0f, h))
        }
        val quad = currentDetectedQuad
        if (quad != null) {
            val pts = quad.asPoints()
            val cx = (pts.sumOf { it.x.toDouble() }.toFloat() * 0.25f).coerceIn(0.1f, 0.9f)
            val cy = (pts.sumOf { it.y.toDouble() }.toFloat() * 0.25f).coerceIn(0.1f, 0.9f)
            return Offset(cx * w, cy * h)
        }
        if (norm != null) {
            return Offset((norm.x * w).coerceIn(0f, w), (norm.y * h).coerceIn(0f, h))
        }
        return Offset(w * 0.5f, h * 0.5f)
    }

    fun toggleFocusLock() {
        val cam = boundCamera ?: return
        val pv = previewViewRef ?: return
        if (focusLocked) {
            focusLocked = false
            focusUiState = FocusUiState.IDLE
            showFocusReticle = false
            lastFocusNorm = null
            runCatching { cam.cameraControl.cancelFocusAndMetering() }
            applyContinuousAf(cam)
        } else {
            focusLocked = true
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            if (pv.width > 0 && pv.height > 0) {
                focusAtPixel(preferredFocusPixel(pv), lock = true, displayReticle = true)
            }
        }
    }

    fun takeHighQualityShot(
        forceManualQuad: Boolean,
        shotMode: ScanEngineMode,
        sendToAi: Boolean = false,
    ) {
        val shotAspect = currentAspectRatio
        val shotVfSize = currentViewfinderSize
        val capturedQuad = if (!forceManualQuad && shotMode != ScanEngineMode.MANUAL) {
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
                    scope.launch {
                        // Crop saved JPEG to match exact visible viewfinder ratio (native 4:3 stays untouched!)
                        val targetRatio = when {
                            shotAspect.portraitRatio > 0f -> shotAspect.portraitRatio
                            shotVfSize.width > 0 && shotVfSize.height > 0 ->
                                shotVfSize.width.toFloat() / shotVfSize.height.toFloat()
                            else -> 0f
                        }
                        if (targetRatio > 0.1f) {
                            withContext(Dispatchers.IO) {
                                ImagePipeline.cropFileToAspectRatio(outFile.absolutePath, targetRatio)
                            }
                        }

                        if (sendToAi) {
                            isCapturing = false
                            onAnalyzeWithAi(outFile.absolutePath)
                            return@launch
                        }

                        // Re-detect corners strictly with the engine selected when the shutter fired
                        val finalQuad = if (!forceManualQuad && shotMode != ScanEngineMode.MANUAL) {
                            val detected = withContext(Dispatchers.Default) {
                                val photoBmp = ImagePipeline.decodeOrientedBitmap(outFile.absolutePath, 1024)
                                try {
                                    photoBmp?.let { DocumentCornerDetector.detectFromBitmap(it, shotMode) }
                                        ?: capturedQuad
                                } finally {
                                    photoBmp?.recycle()
                                }
                            }
                            when {
                                shotMode.autoDewarp -> (detected ?: CropQuad.FULL).copy(dewarpEnabled = true)
                                detected != null -> detected.copy(dewarpEnabled = false)
                                else -> null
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

    fun performCapture(forceManualQuad: Boolean = false, sendToAi: Boolean = false) {
        if (currentIsCapturing || !hasCameraPermission || cameraError != null) return
        isCapturing = true
        val shotMode = currentEngineMode
        cornerTracker.markCaptured(cooldownMs = 2000L)
        stabilityProgress = 0f

        val cam = boundCamera
        val pv = previewViewRef
        // Keep user's locked focus untouched if already pinned and achieved
        if (cam == null || pv == null || pv.width <= 0 || pv.height <= 0 ||
            (currentFocusLocked && currentFocusUiState == FocusUiState.LOCKED)
        ) {
            takeHighQualityShot(forceManualQuad, shotMode, sendToAi)
            return
        }

        // Focus & meter on actual view pixel coordinates (never normalized 0.5f, 0.5f!)
        val fired = AtomicBoolean(false)
        val triggerShot = {
            if (fired.compareAndSet(false, true)) {
                takeHighQualityShot(forceManualQuad, shotMode, sendToAi)
            }
        }
        val targetPixel = preferredFocusPixel(pv)
        focusAtPixel(
            pixel = targetPixel,
            lock = currentFocusLocked,
            displayReticle = true,
            onComplete = { triggerShot() },
        )
        // Give lens up to 1400ms to rack focus sharply from far to close-up document
        pv.postDelayed({ triggerShot() }, 1400L)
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
            DisposableEffect(lifecycleOwner, previewViewRef, detectEnabled, aspectRatio, imageCapture) {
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
                                val resSelector = ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(aspectRatioStrategy)
                                    .build()
                                val preview = Preview.Builder()
                                    .setTargetRotation(displayRotation)
                                    .setResolutionSelector(resSelector)
                                    .build()
                                    .also { it.surfaceProvider = view.surfaceProvider }

                                imageCapture.targetRotation = displayRotation

                                // Match ViewPort strictly to the exact rendered viewfinder box (4:3, 16:9, 1:1, or Full)
                                val vpWidth = view.width.coerceAtLeast(3)
                                val vpHeight = view.height.coerceAtLeast(4)
                                val sharedViewPort = if (aspectRatio.portraitRatio > 0f) {
                                    val rNum = (aspectRatio.portraitRatio * 1000f).toInt().coerceAtLeast(1)
                                    ViewPort.Builder(Rational(rNum, 1000), displayRotation)
                                        .setScaleType(ViewPort.FILL_CENTER)
                                        .build()
                                } else {
                                    view.viewPort ?: ViewPort.Builder(
                                        Rational(vpWidth, vpHeight),
                                        displayRotation,
                                    ).setScaleType(ViewPort.FILL_CENTER).build()
                                }

                                val useCaseGroupBuilder = UseCaseGroup.Builder()
                                    .setViewPort(sharedViewPort)
                                    .addUseCase(preview)
                                    .addUseCase(imageCapture)

                                if (detectEnabled) {
                                    val analyzer = ImageAnalysis.Builder()
                                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                        .setTargetRotation(displayRotation)
                                        .setResolutionSelector(resSelector)
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                    analyzer.setAnalyzer(analysisExecutor) { imageProxy ->
                                        try {
                                            val now = System.currentTimeMillis()
                                            // Rate-limit live inference (~4.5 fps) so preview stays silky smooth
                                            if (now - lastAnalysisTs.get() >= 220L && !currentIsCapturing) {
                                                val modeSnapshot = currentEngineMode
                                                if (modeSnapshot != ScanEngineMode.MANUAL) {
                                                    lastAnalysisTs.set(now)
                                                    val rawResult = DocumentCornerDetector.detectFromRgbaImageProxy(
                                                        imageProxy = imageProxy,
                                                        engineMode = modeSnapshot,
                                                    )
                                                    if (currentEngineMode == modeSnapshot) {
                                                        val tracked = cornerTracker.update(rawResult)
                                                        mainExecutor.execute {
                                                            // Discard stale frames if user switched engine while frame was processing
                                                            if (currentEngineMode != modeSnapshot) return@execute
                                                            detectedQuad = tracked.quad
                                                            detectionConfidence = tracked.confidence
                                                            detectionSource = tracked.source
                                                            stabilityProgress = if (currentAutoSnapEnabled) {
                                                                tracked.stabilityProgress
                                                            } else {
                                                                0f
                                                            }
                                                            if (tracked.readyToAutoCapture &&
                                                                currentAutoSnapEnabled &&
                                                                !currentIsCapturing
                                                            ) {
                                                                currentPerformCapture(false, false)
                                                            }
                                                        }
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
                                val camera = provider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    useCaseGroupBuilder.build(),
                                )
                                boundCamera = camera
                                applyContinuousAf(camera)
                                // Kick off an initial center AF/AE focus using real view pixel coords
                                view.post {
                                    if (!disposed && view.width > 0 && view.height > 0 && !focusLocked) {
                                        val cx = view.width * 0.5f
                                        val cy = view.height * 0.5f
                                        runCatching {
                                            val pt = view.meteringPointFactory.createPoint(cx, cy)
                                            val initAction = FocusMeteringAction.Builder(
                                                pt,
                                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                                            )
                                                .setAutoCancelDuration(5, TimeUnit.SECONDS)
                                                .build()
                                            camera.cameraControl.startFocusAndMetering(initAction)
                                        }
                                    }
                                }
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

            // Frame the PreviewView, Tap-to-Focus, Quad Overlay & Focus Reticle in ONE exact aspect-ratio box
            // so what you see matches 1:1 with live detection AND saved JPEG (no surprise outer crop!).
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                val frameModifier = if (aspectRatio.portraitRatio > 0f) {
                    val desired = aspectRatio.portraitRatio
                    val availW = maxWidth
                    val availH = maxHeight
                    val containerRatio = if (availH.value > 0f) availW.value / availH.value else 0.5f
                    val fitW = if (containerRatio > desired) availH * desired else availW
                    val fitH = if (containerRatio > desired) availH else availW / desired
                    val shiftBottom = if (desired > containerRatio * 1.15f) 84.dp else 0.dp
                    Modifier
                        .padding(bottom = shiftBottom)
                        .size(width = fitW, height = fitH)
                } else {
                    Modifier.fillMaxSize()
                }

                Box(
                    modifier = frameModifier
                        .clip(if (aspectRatio == CameraAspectRatio.FULL) RoundedCornerShape(0.dp) else RoundedCornerShape(10.dp))
                        .onSizeChanged { viewfinderSize = it }
                        .testTag("camera_viewfinder_frame"),
                ) {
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

                    // Tap anywhere inside the viewfinder to focus & meter cleanly (behind top/bottom controls)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures { tapOffset ->
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    focusAtPixel(
                                        pixel = tapOffset,
                                        lock = focusLocked,
                                        displayReticle = true,
                                    )
                                }
                            }
                            .testTag("camera_tap_focus_layer"),
                    )

            // Live 4-Corner Polygon Overlay (with confidence tint + corner handles) OR Manual Reticle
            val animatedPolyColor by animateColorAsState(
                targetValue = when {
                    autoSnapEnabled && stabilityProgress >= 0.35f -> detectedGreen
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

            // Animated tap-to-focus reticle (white while focusing, green when locked, amber if failed)
            val reticleScale by animateFloatAsState(
                targetValue = if (focusUiState == FocusUiState.FOCUSING) 1.28f else 1.0f,
                animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
                label = "focus_reticle_scale",
            )
            val reticleColor by animateColorAsState(
                targetValue = when (focusUiState) {
                    FocusUiState.LOCKED -> detectedGreen
                    FocusUiState.FAILED -> lockingAmber
                    else -> Color.White
                },
                animationSpec = tween(150),
                label = "focus_reticle_color",
            )
            if (showFocusReticle) {
                val tapPt = focusTapOffset
                if (tapPt != null) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val half = 34.dp.toPx() * reticleScale
                        val corner = 12.dp.toPx()
                        val alpha = if (focusLocked && focusUiState == FocusUiState.LOCKED) 0.72f else 0.96f
                        val c = reticleColor.copy(alpha = alpha)
                        val strokeW = 2.4.dp.toPx()
                        val l = tapPt.x - half
                        val r = tapPt.x + half
                        val t = tapPt.y - half
                        val b = tapPt.y + half

                        // Corner bracket reticle
                        drawLine(c, Offset(l, t), Offset(l + corner, t), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(l, t), Offset(l, t + corner), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(r, t), Offset(r - corner, t), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(r, t), Offset(r, t + corner), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(l, b), Offset(l + corner, b), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(l, b), Offset(l, b - corner), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(r, b), Offset(r - corner, b), strokeW, StrokeCap.Round)
                        drawLine(c, Offset(r, b), Offset(r, b - corner), strokeW, StrokeCap.Round)
                        drawCircle(c, radius = 3.dp.toPx(), center = tapPt)
                    }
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
                } // end viewfinder frame Box
            } // end BoxWithConstraints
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

                // Auto-Snap vs Tap toggle (only when an active detector engine is selected)
                if (hasCameraPermission && cameraError == null && detectEnabled) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = Color.Black.copy(alpha = 0.58f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.testTag("camera_autosnap_selector"),
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            listOf(true to "Auto", false to "Tap").forEach { (isAuto, label) ->
                                val selected = autoSnapEnabled == isAuto
                                Surface(
                                    onClick = { autoSnapEnabled = isAuto },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (selected) accentColor else Color.Transparent,
                                    modifier = Modifier.testTag(if (isAuto) "camera_trigger_auto" else "camera_trigger_tap"),
                                ) {
                                    Text(
                                        text = label,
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
                            text = if (hasCameraPermission && cameraError == null) "Manual Crop" else modeLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasCameraPermission && cameraError == null) {
                        Surface(
                            shape = CircleShape,
                            color = if (focusLocked) accentColor.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.50f),
                        ) {
                            IconButton(
                                onClick = { toggleFocusLock() },
                                modifier = Modifier.testTag("camera_focus_lock_btn"),
                            ) {
                                Icon(
                                    imageVector = if (focusLocked) Icons.Outlined.Lock else Icons.Outlined.CenterFocusStrong,
                                    contentDescription = if (focusLocked) "Unlock autofocus" else "Lock focus on page",
                                    tint = Color.White,
                                )
                            }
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
            }

            if (hasCameraPermission && cameraError == null) {
                Spacer(Modifier.height(8.dp))
                val statusText = when {
                    focusUiState == FocusUiState.FOCUSING -> "Focusing… hold steady"
                    focusUiState == FocusUiState.FAILED -> "Focus missed — step back or tap page"
                    focusLocked && focusUiState == FocusUiState.LOCKED -> "AF Locked · ${engineMode.engineName}"
                    engineMode == ScanEngineMode.MANUAL -> "Manual · tap page to focus"
                    !DocumentCornerDetector.isEngineReady(engineMode) -> "${engineMode.engineName} loading…"
                    autoSnapEnabled && stabilityProgress >= 0.7f -> "${engineMode.engineName} · Hold steady — snapping…"
                    detectedQuad != null && autoSnapEnabled -> "${engineMode.engineName} locked — hold steady"
                    detectedQuad != null -> "${engineMode.engineName} locked — tap shutter"
                    engineMode == ScanEngineMode.BOOK -> "DocAligner + Dewarp · tap page to focus"
                    engineMode == ScanEngineMode.EDGES -> "OpenCV only · tap page to focus"
                    else -> "DocAligner AI only · tap page to focus"
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = when {
                        detectEnabled && autoSnapEnabled && stabilityProgress >= 0.5f -> detectedGreen.copy(alpha = 0.88f)
                        detectEnabled && detectedQuad != null -> Color.Black.copy(alpha = 0.65f)
                        else -> Color.Black.copy(alpha = 0.48f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = when (engineMode) {
                                ScanEngineMode.DOCUMENTS -> Icons.Outlined.Description
                                ScanEngineMode.BOOK -> Icons.Outlined.MenuBook
                                ScanEngineMode.EDGES -> Icons.Outlined.SquareFoot
                                ScanEngineMode.MANUAL -> Icons.Outlined.CropFree
                            },
                            contentDescription = null,
                            tint = if (detectEnabled && detectedQuad != null) Color.White else Color.White.copy(alpha = 0.85f),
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

            // Compact Aspect Ratio Selector (4:3 default matches sensor native FOV so you can get closer)
            if (hasCameraPermission && cameraError == null) {
                Row(
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                        .padding(3.dp)
                        .testTag("camera_aspect_ratio_selector"),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CameraAspectRatio.entries.forEach { ratio ->
                        val selected = aspectRatio == ratio
                        Surface(
                            onClick = { aspectRatio = ratio },
                            shape = RoundedCornerShape(13.dp),
                            color = if (selected) Color.White.copy(alpha = 0.92f) else Color.Transparent,
                            modifier = Modifier.testTag("camera_ratio_${ratio.name.lowercase()}"),
                        ) {
                            Text(
                                text = ratio.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = if (selected) Color.Black else Color.White.copy(alpha = 0.82f),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Strict Manual Scan Target / Engine Selector (runs ONLY the selected model)
            if (hasCameraPermission && cameraError == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 12.dp)
                        .testTag("camera_engine_mode_selector"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ScanEngineMode.entries.forEach { option ->
                        val selected = engineMode == option
                        val icon = when (option) {
                            ScanEngineMode.DOCUMENTS -> Icons.Outlined.Description
                            ScanEngineMode.BOOK -> Icons.Outlined.MenuBook
                            ScanEngineMode.EDGES -> Icons.Outlined.SquareFoot
                            ScanEngineMode.MANUAL -> Icons.Outlined.CropFree
                        }
                        Surface(
                            onClick = { engineMode = option },
                            shape = RoundedCornerShape(18.dp),
                            color = if (selected) accentColor else Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(
                                1.dp,
                                if (selected) accentColor else Color.White.copy(alpha = 0.22f),
                            ),
                            modifier = Modifier.testTag("camera_engine_${option.name.lowercase()}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = option.label,
                                    tint = if (selected) Color.White else Color.White.copy(alpha = 0.80f),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = if (selected) Color.White else Color.White.copy(alpha = 0.84f),
                                )
                            }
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
                        if (detectEnabled && autoSnapEnabled && stabilityProgress > 0.02f) {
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
                            performCapture(forceManualQuad = true, sendToAi = true)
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
