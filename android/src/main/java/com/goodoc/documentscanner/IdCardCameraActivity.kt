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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
import androidx.core.view.updatePadding
import androidx.core.widget.TextViewCompat
import com.facebook.react.common.assets.ReactFontManager
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

// 신분증 가이드 틀이 있는 카메라. 셔터로만 찍고 틀 영역만 잘라 저장한다.
class IdCardCameraActivity : ComponentActivity() {

  private lateinit var previewView: PreviewView
  private lateinit var overlay: CardFrameOverlay
  private lateinit var frameView: View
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
    val root = FrameLayout(this).apply { setBackgroundColor(BACKGROUND_COLOR) }

    previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    root.addView(previewView, FrameLayout.LayoutParams(MATCH, MATCH))

    overlay = CardFrameOverlay(this) { cardFrame() }
    root.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))

    // 닫기 버튼 아래부터 촬영 버튼 위까지의 가운데에 제목·틀·설명을 한 덩어리로 둔다.
    val content = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      updatePadding(left = dp(24), right = dp(24))
    }
    content.addView(
      textView(intent.getStringExtra(EXTRA_TITLE).orEmpty(), "Pretendard-SemiBold", 20f, 30, Color.WHITE),
      LinearLayout.LayoutParams(MATCH, WRAP),
    )
    frameView = object : View(this) {
      override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (width / FRAME_ASPECT_RATIO).roundToInt())
      }
    }
    content.addView(frameView, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(20), 0, dp(20)) })
    content.addView(
      textView(intent.getStringExtra(EXTRA_DESCRIPTION).orEmpty(), "Pretendard-Regular", 13f, 20, Color.argb(179, 255, 255, 255)),
      LinearLayout.LayoutParams(MATCH, WRAP),
    )
    root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))
    frameView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> overlay.invalidate() }

    shutterButton = View(this).apply {
      background = LayerDrawable(
        arrayOf(
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(102, 255, 255, 255))
          },
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
          },
        ),
      ).apply { setLayerInset(1, dp(4), dp(4), dp(4), dp(4)) }
      contentDescription = "촬영"
      setOnClickListener { takePicture() }
    }
    root.addView(shutterButton, FrameLayout.LayoutParams(dp(SHUTTER_SIZE), dp(SHUTTER_SIZE), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

    val closeButton = ImageView(this).apply {
      setImageDrawable(closeIcon())
      setPadding(dp(4), dp(4), dp(4), dp(4))
      contentDescription = "닫기"
      setOnClickListener { finishWithResult(null) }
    }
    root.addView(
      closeButton,
      FrameLayout.LayoutParams(dp(CLOSE_SIZE), dp(CLOSE_SIZE), Gravity.TOP or Gravity.START).apply { leftMargin = dp(16) },
    )

    spinner = ProgressBar(this).apply { visibility = View.GONE }
    root.addView(spinner, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))

    // 화면이 시스템 바 뒤까지 그려져서, 버튼은 상태 바·내비게이션 바 높이만큼 더 띄운다.
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      val bottomPadding = max(dp(48), bars.bottom + dp(16))
      shutterButton.updateLayoutParams<FrameLayout.LayoutParams> { bottomMargin = bottomPadding }
      closeButton.updateLayoutParams<FrameLayout.LayoutParams> { topMargin = bars.top + dp(8) }
      content.updatePadding(top = bars.top + dp(8) + dp(CLOSE_SIZE), bottom = bottomPadding + dp(SHUTTER_SIZE) + dp(24))
      insets
    }
    return root
  }

  private fun textView(text: String, fontFamily: String, sizeSp: Float, lineHeightDp: Int, color: Int) = TextView(this).apply {
    this.text = text
    gravity = Gravity.CENTER
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = ReactFontManager.getInstance().getTypeface(fontFamily, Typeface.NORMAL, assets)
    includeFontPadding = false
    TextViewCompat.setLineHeight(this, dp(lineHeightDp))
    visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
  }

  // 피그마 ic_close (24 x 24)
  private fun closeIcon(): ShapeDrawable {
    val points = floatArrayOf(6.4f, 19f, 5f, 17.6f, 10.6f, 12f, 5f, 6.4f, 6.4f, 5f, 12f, 10.6f, 17.6f, 5f, 19f, 6.4f, 13.4f, 12f, 19f, 17.6f, 17.6f, 19f, 12f, 13.4f)
    val path = Path().apply {
      moveTo(points[0], points[1])
      for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
      close()
    }
    return ShapeDrawable(PathShape(path, 24f, 24f)).apply {
      paint.color = Color.WHITE
      intrinsicWidth = dp(24)
      intrinsicHeight = dp(24)
    }
  }

  private fun cardFrame() = RectF(frameView.left.toFloat(), frameView.top.toFloat(), frameView.right.toFloat(), frameView.bottom.toFloat())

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
    val frame = cardFrame()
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
    val card = runCatching { straightenCard(upright, left, top, width, height) }.getOrNull()
      ?: runCatching { extractCard(framed) }.getOrNull()
      ?: framed

    val outFile = File(cacheDir, "${UUID.randomUUID()}.jpg")
    outFile.outputStream().use { card.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    return outFile
  }

  // 틀보다 조금 넓게 신분증 꼭짓점을 찾아, 기울어진 카드를 반듯한 직사각형으로 편다. 못 찾으면 null.
  private fun straightenCard(upright: Bitmap, frameLeft: Int, frameTop: Int, frameWidth: Int, frameHeight: Int): Bitmap? {
    val marginX = (frameWidth * DETECT_MARGIN).roundToInt()
    val marginY = (frameHeight * DETECT_MARGIN).roundToInt()
    val left = (frameLeft - marginX).coerceAtLeast(0)
    val top = (frameTop - marginY).coerceAtLeast(0)
    val right = (frameLeft + frameWidth + marginX).coerceAtMost(upright.width)
    val bottom = (frameTop + frameHeight + marginY).coerceAtMost(upright.height)

    val scale = DETECT_SIZE.toFloat() / max(right - left, bottom - top)
    val region = Bitmap.createBitmap(upright, left, top, right - left, bottom - top)
    val small = Bitmap.createScaledBitmap(region, ((right - left) * scale).roundToInt(), ((bottom - top) * scale).roundToInt(), true)
    val pixels = IntArray(small.width * small.height)
    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    val gray = FloatArray(pixels.size) { 0.299f * Color.red(pixels[it]) + 0.587f * Color.green(pixels[it]) + 0.114f * Color.blue(pixels[it]) }
    val corners = CardCornerDetector.detect(gray, small.width, small.height) ?: return null
    val src = FloatArray(8) { if (it % 2 == 0) corners[it] / scale + left else corners[it] / scale + top }

    val cardWidth = max(hypot(src[2] - src[0], src[3] - src[1]), hypot(src[4] - src[6], src[5] - src[7])).roundToInt()
    val cardHeight = (cardWidth / ID_CARD_ASPECT_RATIO).roundToInt()
    val w = cardWidth.toFloat()
    val h = cardHeight.toFloat()
    val matrix = Matrix()
    if (!matrix.setPolyToPoly(src, 0, floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, 4)) return null
    return Bitmap.createBitmap(cardWidth, cardHeight, Bitmap.Config.ARGB_8888).also {
      Canvas(it).drawBitmap(upright, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    }
  }

  // 꼭짓점을 못 찾을 때: 틀 안에서 신분증을 찾아 여백만 지운다(기울기는 그대로). 못 찾으면 null.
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

  // 틀 바깥은 배경색으로 가려 틀 안에만 카메라가 보이고, 틀 네 모서리에 꺾쇠를 그린다.
  private class CardFrameOverlay(context: Context, private val cardFrame: () -> RectF) : View(context) {
    private val density = resources.displayMetrics.density
    private val backgroundPaint = Paint().apply { color = BACKGROUND_COLOR }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      color = Color.WHITE
      strokeWidth = 3 * density
    }

    override fun onDraw(canvas: Canvas) {
      val frame = cardFrame()
      if (frame.isEmpty) return
      val radius = 10 * density
      val background = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        addRoundRect(frame, radius, radius, Path.Direction.CW)
      }
      canvas.drawPath(background, backgroundPaint)
      canvas.drawPath(cornerPath(frame, radius), cornerPaint)
    }

    // 선 두께의 가운데를 따라 그린다.
    private fun cornerPath(frame: RectF, radius: Float): Path {
      val inset = cornerPaint.strokeWidth / 2
      val arcRadius = radius - inset
      val length = 28 * density
      fun arc(centerX: Float, centerY: Float) = RectF(centerX - arcRadius, centerY - arcRadius, centerX + arcRadius, centerY + arcRadius)
      return Path().apply {
        moveTo(frame.left + inset, frame.top + length)
        arcTo(arc(frame.left + radius, frame.top + radius), 180f, 90f)
        lineTo(frame.left + length, frame.top + inset)

        moveTo(frame.right - length, frame.top + inset)
        arcTo(arc(frame.right - radius, frame.top + radius), 270f, 90f)
        lineTo(frame.right - inset, frame.top + length)

        moveTo(frame.right - inset, frame.bottom - length)
        arcTo(arc(frame.right - radius, frame.bottom - radius), 0f, 90f)
        lineTo(frame.right - length, frame.bottom - inset)

        moveTo(frame.left + length, frame.bottom - inset)
        arcTo(arc(frame.left + radius, frame.bottom - radius), 90f, 90f)
        lineTo(frame.left + inset, frame.bottom - length)
      }
    }
  }

  companion object {
    const val EXTRA_TITLE = "title"
    const val EXTRA_DESCRIPTION = "description"
    const val EXTRA_URI = "uri"
    const val EXTRA_ERROR_CODE = "errorCode"
    const val EXTRA_ERROR_MESSAGE = "errorMessage"
    const val RESULT_ERROR = Activity.RESULT_FIRST_USER

    // 피그마 시안의 촬영 틀 327 x 204
    private const val FRAME_ASPECT_RATIO = 327f / 204f
    private const val SHUTTER_SIZE = 68
    private const val CLOSE_SIZE = 32
    private val BACKGROUND_COLOR = Color.rgb(0x16, 0x18, 0x1D)
    private const val MAX_DECODE_SIZE = 3000
    // 틀 넓이 대비 이보다 작게 찾으면 신분증이 아닌 것으로 본다.
    private const val MIN_CARD_AREA = 0.2f
    // 틀 밖으로 살짝 나간 카드도 찾도록 틀보다 이만큼 넓게 본다.
    private const val DETECT_MARGIN = 0.1f
    private const val DETECT_SIZE = 480
    // 신분증 규격(85.6mm x 54mm)
    private const val ID_CARD_ASPECT_RATIO = 85.6f / 54f
    private const val PERMISSION_REQUEST_CODE = 0x1D
    private const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
    private const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
  }
}
