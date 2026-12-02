package cl.darkmaster.iptv

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** Nitidez ligera: realza cada pixel respecto de sus cuatro vecinos. */
class SharpenEffect(private val amount: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        SharpenProgram(useHdr, amount)
}

private class SharpenProgram(useHdr: Boolean, private val amount: Float) :
    BaseGlShaderProgram(useHdr, 1) {

    private val program: GlProgram
    private var texelWidth = 0f
    private var texelHeight = 0f

    init {
        try {
            program = GlProgram(VERTEX, FRAGMENT)
            program.setBufferAttribute(
                "aPosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        texelWidth = 1f / inputWidth
        texelHeight = 1f / inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexture", inputTexId, 0)
            program.setFloatsUniform("uTexel", floatArrayOf(texelWidth, texelHeight))
            program.setFloatUniform("uAmount", amount)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private companion object {
        const val VERTEX = """
            attribute vec4 aPosition;
            varying vec2 vUv;
            void main() {
              gl_Position = aPosition;
              vUv = aPosition.xy * 0.5 + 0.5;
            }
        """
        const val FRAGMENT = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform vec2 uTexel;
            uniform float uAmount;
            varying vec2 vUv;
            void main() {
              vec4 c = texture2D(uTexture, vUv);
              vec3 n = texture2D(uTexture, vUv + vec2(0.0, uTexel.y)).rgb
                     + texture2D(uTexture, vUv - vec2(0.0, uTexel.y)).rgb
                     + texture2D(uTexture, vUv + vec2(uTexel.x, 0.0)).rgb
                     + texture2D(uTexture, vUv - vec2(uTexel.x, 0.0)).rgb;
              vec3 sharp = c.rgb + (c.rgb * 4.0 - n) * uAmount;
              gl_FragColor = vec4(clamp(sharp, 0.0, 1.0), c.a);
            }
        """
    }
}
