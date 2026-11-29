package com.example.roamkeep

import android.app.Activity
import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * 扫码入口：手机上有 Google Play 服务时，用系统级的扫码界面（识别率更高、不用自己管相机）；
 * 没有或调用失败，就退回 App 内置的 ZXing 界面。
 */
object QrScanner {

    fun playServicesReady(ctx: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) ==
            ConnectionResult.SUCCESS
    } catch (_: Throwable) {
        false
    }

    fun scan(activity: Activity, onResult: (String) -> Unit, onUnavailable: () -> Unit) {
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
            GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { barcode ->
                    val raw = barcode.rawValue
                    if (raw.isNullOrBlank()) onUnavailable() else onResult(raw)
                }
                .addOnFailureListener { onUnavailable() }
        } catch (_: Throwable) {
            onUnavailable()
        }
    }
}