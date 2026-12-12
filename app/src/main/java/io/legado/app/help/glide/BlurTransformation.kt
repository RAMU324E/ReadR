package io.legado.app.help.glide

import android.graphics.Bitmap
import androidx.annotation.IntRange
import com.bumptech.glide.load.Key
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import io.legado.app.utils.stackBlur
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * 模糊
 * @radius: 0..25
 */
class BlurTransformation(
    @param:IntRange(from = 0, to = 25) private val radius: Int
) : BitmapTransformation() {

    override fun transform(
        pool: BitmapPool,
        toTransform: Bitmap,
        outWidth: Int,
        outHeight: Int
    ): Bitmap {
        return toTransform.stackBlur(radius)
    }

    override fun equals(other: Any?): Boolean {
        return other is BlurTransformation && other.radius == radius
    }

    override fun hashCode(): Int {
        return ID.hashCode() * 31 + radius
    }

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update(ID_BYTES)
        messageDigest.update(ByteBuffer.allocate(4).putInt(radius).array())
    }

    companion object {
        private const val ID = "io.legado.app.help.glide.BlurTransformation"
        private val ID_BYTES = ID.toByteArray(Key.CHARSET)
    }
}
