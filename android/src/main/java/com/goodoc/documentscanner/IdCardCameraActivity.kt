package com.goodoc.documentscanner

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

// 신분증 가이드 틀이 있는 카메라. 셔터로만 찍고 틀 영역만 잘라 저장한다.
class IdCardCameraActivity : ComponentActivity() {

  private lateinit var previewView: PreviewView
  private lateinit var overlay: CardFrameOverlay
  private lateinit var shutterButton: View
  private lateinit var spinner: ProgressBar
  private var imageCapture: ImageCapture? = null
  private val ioExecutor = Executors.newSingleThreadExecutor()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(buildLayout())

    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
      previewView.post { startCamera() }
    } else {
      requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST_CODE)
    }
  }

  override fun onDestroy() {
    ioExecutor.shutdown()
    super.onDestroy()
  }

  @Deprecated("Deprecated in Java")
  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != PERMISSION_REQUEST_CODE) return
    if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
      previewView.post { startCamera() }
    } else {
      finishWithError("permission_denied", "Camera permission denied")
    }
  }

  private fun buildLayout(): View {
    val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

    previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    root.addView(previewView, FrameLayout.LayoutParams(MATCH, MATCH))

    overlay = CardFrameOverlay(this, intent.getStringExtra(EXTRA_GUIDE_TEXT).orEmpty())
    root.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))

    shutterButton = View(this).apply {
      background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
        setStroke(dp(4), Color.argb(102, 255, 255, 255))
      }
      contentDescription = "촬영"
      setOnClickListener { takePicture() }
    }
    root.addView(
      shutterButton,
      FrameLayout.LayoutParams(dp(72), dp(72), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        bottomMargin = dp(48)
      },
    )

    val closeButton = TextView(this).apply {
      text = "닫기"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
      setPadding(dp(16), dp(12), dp(16), dp(12))
      setOnClickListener { finishWithResult(null) }
    }
    root.addView(
      closeButton,
      FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { topMargin = dp(16) },
    )

    spinner = ProgressBar(this).apply { visibility = View.GONE }
    root.addView(spinner, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))

    // 화면이 시스템 바 뒤까지 그려져서, 버튼은 상태 바·내비게이션 바 높이만큼 더 띄운다.
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      shutterButton.updateLayoutParams<FrameLayout.LayoutParams> { bottomMargin = dp(32) + bars.bottom }
      closeButton.updateLayoutParams<FrameLayout.LayoutParams> { topMargin = dp(8) + bars.top }
      insets
    }
    return root
  }

  private fun startCamera() {
    val providerFuture = ProcessCameraProvider.getInstance(this)
    providerFuture.addListener({
      try {
        val provider = providerFuture.get()
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val capture = ImageCapture.Builder()
          .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
          .build()
        // 미리보기에 보이는 영역과 찍히는 영역을 맞춘다.
        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture)
        previewView.viewPort?.let { group.setViewPort(it) }

        provider.unbindAll()
        provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group.build())
        imageCapture = capture
      } catch (e: Exception) {
        finishWithError("no_camera", e.message ?: "Camera is not available")
      }
    }, ContextCompat.getMainExecutor(this))
  }

  private fun takePicture() {
    val capture = imageCapture ?: return
    val frame = overlay.cardFrame()
    shutterButton.isEnabled = false
    spinner.translationY = frame.centerY() - overlay.height / 2f
    spinner.visibility = View.VISIBLE

    val photoFile = File(cacheDir, "${UUID.randomUUID()}-original.jpg")
    val viewWidth = previewView.width
    val viewHeight = previewView.height

    capture.takePicture(
      ImageCapture.OutputFileOptions.Builder(photoFile).build(),
      ioExecutor,
      object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
          val result = runCatching { cropToFrame(photoFile, viewWidth, viewHeight, frame) }
          photoFile.delete()
          runOnUiThread {
            result
              .onSuccess { finishWithResult(Uri.fromFile(it).toString()) }
              .onFailure { finishWithError("save_failed", it.message ?: "Failed to save photo") }
          }
        }

        override fun onError(e: ImageCaptureException) {
          photoFile.delete()
          runOnUiThread { finishWithError("capture_failed", e.message ?: "Failed to take photo") }
        }
      },
    )
  }

  // 미리보기는 FILL_CENTER라 화면에 보이는 영역이 사진의 가운데 부분이다.
  // 사진을 바로 세운 뒤, 화면의 틀 좌표를 사진 좌표로 바꿔 자른다.
  private fun cropToFrame(photoFile: File, viewWidth: Int, viewHeight: Int, frame: RectF): File {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(photoFile.path, bounds)
    // 메모리를 아끼려고 긴 변이 MAX_DECODE_SIZE 이하가 되도록 줄여서 읽는다.
    var sampleSize = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= MAX_DECODE_SIZE) sampleSize *= 2
    val decoded = BitmapFactory.decodeFile(photoFile.path, BitmapFactory.Options().apply { inSampleSize = sampleSize })
      ?: error("Failed to decode photo")

    val rotation = when (ExifInterface(photoFile.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
      ExifInterface.ORIENTATION_ROTATE_90 -> 90f
      ExifInterface.ORIENTATION_ROTATE_180 -> 180f
      ExifInterface.ORIENTATION_ROTATE_270 -> 270f
      else -> 0f
    }
    val upright = if (rotation == 0f) decoded else
      Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(rotation) }, true)

    val scale = max(viewWidth.toFloat() / upright.width, viewHeight.toFloat() / upright.height)
    val offsetX = (upright.width * scale - viewWidth) / 2
    val offsetY = (upright.height * scale - viewHeight) / 2
    val left = ((frame.left + offsetX) / scale).roundToInt().coerceIn(0, upright.width - 1)
    val top = ((frame.top + offsetY) / scale).roundToInt().coerceIn(0, upright.height - 1)
    val width = (frame.width() / scale).roundToInt().coerceIn(1, upright.width - left)
    val height = (frame.height() / scale).roundToInt().coerceIn(1, upright.height - top)
    val framed = Bitmap.createBitmap(upright, left, top, width, height)
    val card = runCatching { extractCard(framed) }.getOrNull() ?: framed

    val outFile = File(cacheDir, "${UUID.randomUUID()}.jpg")
    outFile.outputStream().use { card.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    return outFile
  }

  // 틀 안에서 신분증을 찾아 여백을 지운다. 못 찾으면 null.
  // ponytail: ML Kit은 똑바른 네모 상자만 줘서 기울기는 펴지 않는다. 필요하면 OpenCV로 꼭짓점을 찾아 setPolyToPoly로 편다.
  private fun extractCard(framed: Bitmap): Bitmap? {
    val detector = ObjectDetection.getClient(
      ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).build(),
    )
    val objects = try {
      Tasks.await(detector.process(InputImage.fromBitmap(framed, 0)))
    } finally {
      detector.close()
    }
    val box = objects.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }?.boundingBox ?: return null
    val left = box.left.coerceIn(0, framed.width - 1)
    val top = box.top.coerceIn(0, framed.height - 1)
    val width = (box.right.coerceAtMost(framed.width) - left).coerceAtLeast(1)
    val height = (box.bottom.coerceAtMost(framed.height) - top).coerceAtLeast(1)
    if (width * height < framed.width * framed.height * MIN_CARD_AREA) return null
    return Bitmap.createBitmap(framed, left, top, width, height)
  }

  private fun finishWithResult(uri: String?) {
    setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URI, uri))
    finish()
  }

  private fun finishWithError(code: String, message: String) {
    setResult(RESULT_ERROR, Intent().putExtra(EXTRA_ERROR_CODE, code).putExtra(EXTRA_ERROR_MESSAGE, message))
    finish()
  }

  private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

  private class CardFrameOverlay(context: Context, private val guideText: String) : View(context) {
    private val density = resources.displayMetrics.density
    private val dimPaint = Paint().apply { color = Color.argb(153, 0, 0, 0) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      color = Color.WHITE
      strokeWidth = 2 * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE
      textAlign = Paint.Align.CENTER
      textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
      isFakeBoldText = true
    }
    private val radius = 12 * density

    // 화면 가운데보다 조금 위에 둔다.
    fun cardFrame(): RectF {
      val inset = 24 * density
      val frameWidth = width - inset * 2
      val frameHeight = frameWidth / CARD_ASPECT_RATIO
      val top = (height - frameHeight) / 2 - 40 * density
      return RectF(inset, top, inset + frameWidth, top + frameHeight)
    }

    override fun onDraw(canvas: Canvas) {
      val frame = cardFrame()
      val dim = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        addRoundRect(frame, radius, radius, Path.Direction.CW)
      }
      canvas.drawPath(dim, dimPaint)
      canvas.drawRoundRect(frame, radius, radius, borderPaint)
      canvas.drawText(guideText, width / 2f, frame.top - 24 * density, textPaint)
    }
  }

  companion object {
    const val EXTRA_GUIDE_TEXT = "guideText"
    const val EXTRA_URI = "uri"
    const val EXTRA_ERROR_CODE = "errorCode"
    const val EXTRA_ERROR_MESSAGE = "errorMessage"
    const val RESULT_ERROR = Activity.RESULT_FIRST_USER

    // 신분증 비율 85.6mm x 54mm
    private const val CARD_ASPECT_RATIO = 85.6f / 54f
    private const val MAX_DECODE_SIZE = 3000
    // 틀 넓이 대비 이보다 작게 찾으면 신분증이 아닌 것으로 본다.
    private const val MIN_CARD_AREA = 0.2f
    private const val PERMISSION_REQUEST_CODE = 0x1D
    private const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
    private const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
  }
}
