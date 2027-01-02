@file:Suppress("unused")

package io.legado.app.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.Config
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.*
import kotlin.math.*


@Suppress("WeakerAccess", "MemberVisibilityCanBePrivate")
object BitmapUtils {

    /**
     * 从path中获取图片信息,在通过BitmapFactory.decodeFile(String path)方法将突破转成Bitmap时，
     * 遇到大一些的图片，我们经常会遇到OOM(Out Of Memory)的问题。所以用到了我们上面提到的BitmapFactory.Options这个类。
     *
     * @param path   文件路径
     * @param width  想要显示的图片的宽度
     * @param height 想要显示的图片的高度
     * @return
     */
    @Throws(IOException::class)
    fun decodeBitmap(path: String, width: Int, height: Int? = null): Bitmap? {
        val fis = FileInputStream(path)
        return fis.use {
            val op = BitmapFactory.Options()
            // inJustDecodeBounds如果设置为true,仅仅返回图片实际的宽和高,宽和高是赋值给opts.outWidth,opts.outHeight;
            op.inJustDecodeBounds = true
            BitmapFactory.decodeFileDescriptor(fis.fd, null, op)
            op.inSampleSize = calculateInSampleSize(op, width, height)
            op.inJustDecodeBounds = false
            BitmapFactory.decodeFileDescriptor(fis.fd, null, op)
        }
    }

    /**
     *计算 InSampleSize。缺省返回1
     * @param options BitmapFactory.Options,
     * @param width  想要显示的图片的宽度
     * @param height 想要显示的图片的高度
     * @return
     */
    private fun calculateInSampleSize(
        options: BitmapFactory.Options,
        width: Int? = null,
        height: Int? = null
    ): Int {
        //获取比例大小
        val wRatio = width?.let { options.outWidth / it } ?: -1
        val hRatio = height?.let { options.outHeight / it } ?: -1
        //如果超出指定大小，则缩小相应的比例
        return when {
            wRatio > 1 && hRatio > 1 -> max(wRatio, hRatio)
            wRatio > 1 -> wRatio
            hRatio > 1 -> hRatio
            else -> 1
        }
    }

    /**
     * @param context 设备上下文
     * @param fileNameInAssets Assets里面文件的名称
     * @param width 图片的宽度
     * @param height 图片的高度
     * @return Bitmap
     * @throws IOException
     */
    @Throws(IOException::class)
    fun decodeAssetsBitmap(
        context: Context,
        fileNameInAssets: String,
        width: Int,
        height: Int
    ): Bitmap? {
        val inputStream = try {
            context.assets.open(fileNameInAssets)
        } catch (e: FileNotFoundException) {
            if (!fileNameInAssets.startsWith("bg/") || !fileNameInAssets.endsWith(".jpg")) throw e
            context.assets.open(fileNameInAssets.removeSuffix(".jpg") + ".webp")
        }
        return inputStream.use {
            val op = BitmapFactory.Options()
            // inJustDecodeBounds如果设置为true,仅仅返回图片实际的宽和高,宽和高是赋值给opts.outWidth,opts.outHeight;
            op.inJustDecodeBounds = true
            inputStream.mark(Int.MAX_VALUE)
            BitmapFactory.decodeStream(inputStream, null, op) //获取尺寸信息
            op.inSampleSize = calculateInSampleSize(op, width, height)
            inputStream.reset()
            op.inJustDecodeBounds = false
            BitmapFactory.decodeStream(inputStream, null, op)
        }
    }

    /**
     * 将Bitmap转换成InputStream
     *
     * @param bitmap
     * @return
     */
    fun toInputStream(bitmap: Bitmap): InputStream {
        val bos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90 /*ignored for PNG*/, bos)
        return ByteArrayInputStream(bos.toByteArray()).also { bos.close() }
    }

}

/**
 * 获取指定宽高的图片
 */
fun Bitmap.resizeAndRecycle(newWidth: Int, newHeight: Int): Bitmap {
    //获取新的bitmap
    val bitmap = Bitmap.createScaledBitmap(this, newWidth, newHeight, true)
    if (bitmap !== this) recycle()
    return bitmap
}

/**
 * StackBlur：横向、纵向各做一次三角加权，保留原图的透明度。
 */
fun Bitmap.stackBlur(radius: Int = 8): Bitmap {
    if (radius <= 0 || width <= 0 || height <= 0) return this
    val r = radius.coerceAtMost(25)
    val result = copy(Config.ARGB_8888, true) ?: return this
    val line = IntArray(max(width, height))
    val row = IntArray(width)
    for (y in 0 until height) {
        result.getPixels(row, 0, width, 0, y, width, 1)
        blurLine(row, line, 0, 1, width, r)
        result.setPixels(row, 0, width, 0, y, width, 1)
    }
    val stripWidth = min(64, width)
    val strip = IntArray(stripWidth * height)
    for (x0 in 0 until width step stripWidth) {
        val sw = min(stripWidth, width - x0)
        result.getPixels(strip, 0, stripWidth, x0, 0, sw, height)
        for (x in 0 until sw) {
            blurLine(strip, line, x, stripWidth, height, r)
        }
        result.setPixels(strip, 0, stripWidth, x0, 0, sw, height)
    }
    return result
}

private fun blurLine(
    pixels: IntArray, line: IntArray, start: Int, stride: Int, size: Int, radius: Int
) {
    val divisor = (radius + 1) * (radius + 1)
    for (shift in 0..16 step 8) {
        for (i in 0 until size) {
            line[i] = (pixels[start + i * stride] ushr shift) and 0xff
        }
        // 边界重复首尾像素，先计算首个加权和及其相对于前一位置的增量。
        var sum = line[0] * divisor
        var delta = 0
        for (i in 1..radius) {
            val diff = line[min(i, size - 1)] - line[0]
            sum += diff * (radius + 1 - i)
            delta += diff
        }
        val mask = (0xff shl shift).inv()
        for (i in 0 until size) {
            val index = start + i * stride
            pixels[index] = (pixels[index] and mask) or ((sum / divisor) shl shift)
            // 三角权重的二阶差分只涉及左右边界和中心，每次移动为 O(1)。
            delta += line[max(0, i - radius - 1)] + line[min(size - 1, i + radius + 1)] - 2 * line[i]
            sum += delta
        }
    }
}

/**
 * 取平均色
 */
fun Bitmap.getMeanColor(): Int {
    val width: Int = this.width
    val height: Int = this.height
    var pixel: Int
    var pixelSumRed = 0
    var pixelSumBlue = 0
    var pixelSumGreen = 0
    for (i in 0..99) {
        for (j in 70..99) {
            pixel = this.getPixel(
                (i * width / 100.toFloat()).roundToInt(),
                (j * height / 100.toFloat()).roundToInt()
            )
            pixelSumRed += Color.red(pixel)
            pixelSumGreen += Color.green(pixel)
            pixelSumBlue += Color.blue(pixel)
        }
    }
    val averagePixelRed = pixelSumRed / 3000
    val averagePixelBlue = pixelSumBlue / 3000
    val averagePixelGreen = pixelSumGreen / 3000
    return Color.rgb(
        averagePixelRed + 3,
        averagePixelGreen + 3,
        averagePixelBlue + 3
    )

}
