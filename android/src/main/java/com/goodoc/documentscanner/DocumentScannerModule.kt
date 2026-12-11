package com.goodoc.documentscanner

import android.app.Activity
import android.content.Intent
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.module.annotations.ReactModule
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

@ReactModule(name = DocumentScannerModule.NAME)
class DocumentScannerModule(reactContext: ReactApplicationContext) :
  NativeDocumentScannerSpec(reactContext), ActivityEventListener {

  private var promise: Promise? = null
  private var cameraPromise: Promise? = null

  init {
    reactContext.addActivityEventListener(this)
  }

  override fun invalidate() {
    reactApplicationContext.removeActivityEventListener(this)
    super.invalidate()
  }

  override fun getName() = NAME

  override fun scanDocument(maxPages: Double, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      if (this.promise != null) {
        promise.reject("in_progress", "A scan is already in progress")
        return@runOnUiThread
      }
      val activity = reactApplicationContext.currentActivity
      if (activity == null) {
        promise.reject("no_activity", "No activity to launch the scanner")
        return@runOnUiThread
      }

      val options = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(false)
        .setPageLimit(maxPages.toInt().coerceAtLeast(1))
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        .build()

      this.promise = promise
      GmsDocumentScanning.getClient(options)
        .getStartScanIntent(activity)
        .addOnSuccessListener { intentSender ->
          try {
            activity.startIntentSenderForResult(intentSender, REQUEST_CODE, null, 0, 0, 0)
          } catch (e: Exception) {
            reject("scan_failed", e)
          }
        }
        // Google Play 서비스가 없거나 스캐너 모듈을 받지 못한 기기
        .addOnFailureListener { e -> reject("unsupported", e) }
    }
  }

  override fun openIdCardCamera(title: String, description: String, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      if (cameraPromise != null) {
        promise.reject("in_progress", "The camera is already open")
        return@runOnUiThread
      }
      val activity = reactApplicationContext.currentActivity
      if (activity == null) {
        promise.reject("no_activity", "No activity to launch the camera")
        return@runOnUiThread
      }
      cameraPromise = promise
      activity.startActivityForResult(
        Intent(activity, IdCardCameraActivity::class.java)
          .putExtra(IdCardCameraActivity.EXTRA_TITLE, title)
          .putExtra(IdCardCameraActivity.EXTRA_DESCRIPTION, description),
        CAMERA_REQUEST_CODE,
      )
    }
  }

  override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
    if (requestCode == CAMERA_REQUEST_CODE) {
      val promise = cameraPromise ?: return
      cameraPromise = null
      when (resultCode) {
        IdCardCameraActivity.RESULT_ERROR -> promise.reject(
          data?.getStringExtra(IdCardCameraActivity.EXTRA_ERROR_CODE) ?: "capture_failed",
          data?.getStringExtra(IdCardCameraActivity.EXTRA_ERROR_MESSAGE),
        )
        // 뒤로 가기로 닫으면 RESULT_CANCELED
        else -> promise.resolve(data?.getStringExtra(IdCardCameraActivity.EXTRA_URI))
      }
      return
    }
    if (requestCode != REQUEST_CODE) return
    val promise = this.promise ?: return
    this.promise = null

    if (resultCode != Activity.RESULT_OK) {
      promise.resolve(Arguments.createArray())
      return
    }
    val pages = GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages
    if (pages == null) {
      promise.reject("scan_failed", "No scan result")
      return
    }
    promise.resolve(Arguments.fromList(pages.map { it.imageUri.toString() }))
  }

  override fun onNewIntent(intent: Intent) {}

  private fun reject(code: String, e: Exception) {
    promise?.reject(code, e.message, e)
    promise = null
  }

  companion object {
    const val NAME = "RNDocumentScanner"
    private const val REQUEST_CODE = 0x5CA1
    private const val CAMERA_REQUEST_CODE = 0x5CA2
  }
}
