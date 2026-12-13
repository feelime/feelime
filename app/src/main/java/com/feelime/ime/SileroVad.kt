package com.feelime.ime

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Silero v5.1.2, one recurrent state per recording, always on the decoder worker. */
internal class SileroVad(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        options.setInterOpNumThreads(1)
        env.createSession(context.assets.open("silero_vad.onnx").use { it.readBytes() }, options)
    }
    private val input = FloatArray(64 + 512)
    private val state = FloatArray(256)

    fun probability(pcm: ShortArray): Float {
        for (i in pcm.indices) input[64 + i] = pcm[i] / 32768f
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 576)).use { audio ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { hidden ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000)), longArrayOf()).use { rate ->
                    session.run(mapOf("input" to audio, "state" to hidden, "sr" to rate)).use { result ->
                        (result[1] as OnnxTensor).floatBuffer.get(state)
                        input.copyInto(input, 0, 512, 576)
                        return (result[0] as OnnxTensor).floatBuffer.get()
                    }
                }
            }
        }
    }

    override fun close() = session.close()
}
