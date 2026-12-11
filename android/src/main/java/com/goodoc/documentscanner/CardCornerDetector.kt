package com.goodoc.documentscanner

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

// 사진 속 신분증의 네 변을 밝기 경계선으로 찾아 꼭짓점을 구한다.
// 변마다 기울기·위치를 바꿔 가며 직선을 대 보고, 직선을 따라 경계가 가장 뚜렷한 것을 고른다.
internal object CardCornerDetector {
  private const val MAX_ANGLE_DEGREES = 20.0
  private const val ANGLE_STEP_DEGREES = 0.5
  private const val MIN_EDGE_SCORE = 6f
  private const val MIN_AREA_RATIO = 0.25f
  private const val MIN_ASPECT_RATIO = 1.2f
  private const val MAX_ASPECT_RATIO = 2.2f
  private const val MIN_OPPOSITE_SIDE_RATIO = 0.6f

  private class Line(val offset: Float, val slope: Float, val score: Float)

  // gray는 밝기(0~255). 좌상·우상·우하·좌하 순서로 x, y 8개를 돌려주고, 못 찾으면 null.
  fun detect(gray: FloatArray, width: Int, height: Int): FloatArray? {
    val smooth = boxBlur(gray, width, height)
    val gx = FloatArray(width * height)
    val gy = FloatArray(width * height)
    for (y in 1 until height - 1) {
      for (x in 1 until width - 1) {
        val i = y * width + x
        gx[i] = (smooth[i - width + 1] + 2 * smooth[i + 1] + smooth[i + width + 1] -
          smooth[i - width - 1] - 2 * smooth[i - 1] - smooth[i + width - 1]) / 4
        gy[i] = (smooth[i + width - 1] + 2 * smooth[i + width] + smooth[i + width + 1] -
          smooth[i - width - 1] - 2 * smooth[i - width] - smooth[i - width + 1]) / 4
      }
    }

    val top = bestLine(gx, gy, width, height, horizontal = true, from = 0, to = height / 2)
    val bottom = bestLine(gx, gy, width, height, horizontal = true, from = height / 2, to = height)
    val left = bestLine(gx, gy, width, height, horizontal = false, from = 0, to = width / 2)
    val right = bestLine(gx, gy, width, height, horizontal = false, from = width / 2, to = width)
    if (listOf(top, bottom, left, right).any { it.score < MIN_EDGE_SCORE }) return null

    val cx = width / 2f
    val cy = height / 2f
    val corners = floatArrayOf(
      *intersect(top, left, cx, cy),
      *intersect(top, right, cx, cy),
      *intersect(bottom, right, cx, cy),
      *intersect(bottom, left, cx, cy),
    )
    return corners.takeIf { isCardShape(it, width, height) }
  }

  // horizontal이면 y = offset + slope * (x - 가운데x), 아니면 x = offset + slope * (y - 가운데y).
  // 점수는 직선 위 경계 세기(직선에 수직인 밝기 변화)의 평균이라 짧은 경계선(글자·사진 테두리)은 낮게 나온다.
  private fun bestLine(gx: FloatArray, gy: FloatArray, width: Int, height: Int, horizontal: Boolean, from: Int, to: Int): Line {
    val length = if (horizontal) width else height
    val span = if (horizontal) height else width
    val mid = length / 2f
    var best = Line(0f, 0f, 0f)
    var degrees = -MAX_ANGLE_DEGREES
    while (degrees <= MAX_ANGLE_DEGREES) {
      val radians = Math.toRadians(degrees)
      val slope = tan(radians).toFloat()
      val normalAlong = -sin(radians).toFloat()
      val normalAcross = cos(radians).toFloat()
      for (offset in from until to) {
        var sum = 0f
        for (s in 0 until length) {
          val t = (offset + slope * (s - mid) + 0.5f).toInt()
          if (t < 0 || t >= span) continue
          val i = if (horizontal) t * width + s else s * width + t
          val along = if (horizontal) gx[i] else gy[i]
          val across = if (horizontal) gy[i] else gx[i]
          sum += abs(along * normalAlong + across * normalAcross)
        }
        val score = sum / length
        if (score > best.score) best = Line(offset.toFloat(), slope, score)
      }
      degrees += ANGLE_STEP_DEGREES
    }
    return best
  }

  private fun intersect(horizontal: Line, vertical: Line, cx: Float, cy: Float): FloatArray {
    val x = (vertical.offset + vertical.slope * (horizontal.offset - horizontal.slope * cx - cy)) / (1 - horizontal.slope * vertical.slope)
    val y = horizontal.offset + horizontal.slope * (x - cx)
    return floatArrayOf(x, y)
  }

  private fun isCardShape(c: FloatArray, width: Int, height: Int): Boolean {
    val marginX = width * 0.05f
    val marginY = height * 0.05f
    for (i in 0 until 4) {
      if (c[i * 2] < -marginX || c[i * 2] > width + marginX || c[i * 2 + 1] < -marginY || c[i * 2 + 1] > height + marginY) return false
    }
    fun side(a: Int, b: Int) = hypot(c[b * 2] - c[a * 2], c[b * 2 + 1] - c[a * 2 + 1])
    val top = side(0, 1)
    val right = side(1, 2)
    val bottom = side(2, 3)
    val left = side(3, 0)
    if (minOf(top, bottom) / maxOf(top, bottom) < MIN_OPPOSITE_SIDE_RATIO) return false
    if (minOf(left, right) / maxOf(left, right) < MIN_OPPOSITE_SIDE_RATIO) return false
    val aspect = (top + bottom) / (left + right)
    if (aspect < MIN_ASPECT_RATIO || aspect > MAX_ASPECT_RATIO) return false

    var area = 0f
    for (i in 0 until 4) {
      val j = (i + 1) % 4
      area += c[i * 2] * c[j * 2 + 1] - c[j * 2] * c[i * 2 + 1]
    }
    return area / 2 >= width * height * MIN_AREA_RATIO
  }

  private fun boxBlur(src: FloatArray, width: Int, height: Int): FloatArray {
    val out = src.copyOf()
    for (y in 1 until height - 1) {
      for (x in 1 until width - 1) {
        var sum = 0f
        for (dy in -1..1) for (dx in -1..1) sum += src[(y + dy) * width + x + dx]
        out[y * width + x] = sum / 9
      }
    }
    return out
  }
}
