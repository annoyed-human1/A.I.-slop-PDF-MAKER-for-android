package com.example.engine

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/**
 * Wrapper around Google's production ML Kit Document Scanner API (Play Services).
 *
 * Provides neural auto-capture, accurate multi-page corner detection, shadow & finger
 * removal, perspective warping, and gallery import—without adding large native models
 * to the APK. Requires Play Services + >=1.7 GB RAM.
 */
object MlKitScannerHelper {

    private const val TAG = "MlKitScannerHelper"

    fun requestStartIntent(
        activity: Activity,
        allowMultiplePages: Boolean,
        scannerMode: Int = GmsDocumentScannerOptions.SCANNER_MODE_FULL,
        onReady: (IntentSender) -> Unit,
        onUnavailable: (String) -> Unit,
    ) {
        // Note: Omitting setPageLimit avoids a known GmsDocScanDelAct IllegalStateException
        // ("Failed to handle result") inside play-services-mlkit-document-scanner:16.0.0 when
        // cancelling or finishing scans on certain devices/Play Services builds.
        // Single-page retake flows simply take the first returned page URI.
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(scannerMode)
            .build()

        runCatching {
            val scanner = GmsDocumentScanning.getClient(options)
            scanner.getStartScanIntent(activity)
                .addOnSuccessListener { intentSender ->
                    onReady(intentSender)
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "ML Kit scanner failed to start (mode=$scannerMode, multi=$allowMultiplePages)", error)
                    if (scannerMode == GmsDocumentScannerOptions.SCANNER_MODE_FULL) {
                        requestStartIntent(
                            activity = activity,
                            allowMultiplePages = allowMultiplePages,
                            scannerMode = GmsDocumentScannerOptions.SCANNER_MODE_BASE_WITH_FILTER,
                            onReady = onReady,
                            onUnavailable = onUnavailable,
                        )
                    } else {
                        onUnavailable(
                            error.localizedMessage
                                ?: "Google ML Kit Document Scanner is unavailable on this device. Switching to Studio Camera."
                        )
                    }
                }
        }.onFailure { error ->
            Log.w(TAG, "Failed to initialize ML Kit Document Scanner", error)
            if (scannerMode == GmsDocumentScannerOptions.SCANNER_MODE_FULL) {
                requestStartIntent(
                    activity = activity,
                    allowMultiplePages = allowMultiplePages,
                    scannerMode = GmsDocumentScannerOptions.SCANNER_MODE_BASE_WITH_FILTER,
                    onReady = onReady,
                    onUnavailable = onUnavailable,
                )
            } else {
                onUnavailable(
                    error.localizedMessage
                        ?: "Google ML Kit Document Scanner is unavailable on this device. Switching to Studio Camera."
                )
            }
        }
    }

    fun extractImageUris(resultData: Intent?): List<Uri> {
        if (resultData == null) return emptyList()
        return runCatching {
            val result = GmsDocumentScanningResult.fromActivityResultIntent(resultData)
            result?.pages?.mapNotNull { it.imageUri }.orEmpty()
        }.onFailure { error ->
            Log.e(TAG, "Failed to parse GmsDocumentScanningResult", error)
        }.getOrDefault(emptyList())
    }
}
