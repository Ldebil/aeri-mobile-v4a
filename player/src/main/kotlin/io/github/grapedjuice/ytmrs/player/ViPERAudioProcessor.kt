package io.github.grapedjuice.ytmrs.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue

internal sealed interface ViPERCommand

internal data class ViPERParamCommand(
    val kind: Kind,
    val parameter: Int,
    val index: Int,
    val boolValue: Boolean = false,
    val intValue: Int = 0,
    val floatValue: Float = 0f,
) : ViPERCommand {
    enum class Kind { Bool, Int, Float }
}

internal data class ViPERKernelCommand(
    val samples: FloatArray,
    val frameCount: Int,
    val channels: Int,
    val kernelId: Int,
) : ViPERCommand

internal data class ViPERDdcCommand(
    val coefficients: FloatArray,
    val sectionCount: Int,
) : ViPERCommand

internal data object ViPERUnloadKernelCommand : ViPERCommand

/** Internal command queue consumed by the Media3 audio callback. */
internal object ViPERRuntime {
    @Volatile var enabled: Boolean = false
    private val pending = ConcurrentLinkedQueue<ViPERCommand>()

    fun setBool(parameter: Int, value: Boolean, index: Int = -1) {
        pending.offer(ViPERParamCommand(ViPERParamCommand.Kind.Bool, parameter, index, boolValue = value))
    }

    fun setInt(parameter: Int, value: Int, index: Int = -1) {
        pending.offer(ViPERParamCommand(ViPERParamCommand.Kind.Int, parameter, index, intValue = value))
    }

    fun setFloat(parameter: Int, value: Float, index: Int = -1) {
        pending.offer(ViPERParamCommand(ViPERParamCommand.Kind.Float, parameter, index, floatValue = value))
    }

    fun loadKernel(samples: FloatArray, frames: Int, channels: Int, kernelId: Int) {
        pending.offer(ViPERKernelCommand(samples, frames, channels, kernelId))
    }

    fun unloadKernel() {
        pending.offer(ViPERUnloadKernelCommand)
    }

    fun loadDdc(coefficients: FloatArray, sections: Int) {
        pending.offer(ViPERDdcCommand(coefficients, sections))
    }

    internal fun poll(): ViPERCommand? = pending.poll()
}

/** Public control surface for the app's settings UI. No platform driver or service is involved. */
object ViPERControl {
    var enabled: Boolean
        get() = ViPERRuntime.enabled
        set(value) { ViPERRuntime.enabled = value }

    fun setBool(parameter: Int, value: Boolean, index: Int = -1) = ViPERRuntime.setBool(parameter, value, index)
    fun setInt(parameter: Int, value: Int, index: Int = -1) = ViPERRuntime.setInt(parameter, value, index)
    fun setFloat(parameter: Int, value: Float, index: Int = -1) = ViPERRuntime.setFloat(parameter, value, index)
    fun loadConvolverKernel(samples: FloatArray, frameCount: Int, channels: Int, kernelId: Int) =
        ViPERRuntime.loadKernel(samples, frameCount, channels, kernelId)
    fun unloadConvolverKernel() = ViPERRuntime.unloadKernel()
    fun loadDdcCoefficients(coefficients: FloatArray, sectionCount: Int) =
        ViPERRuntime.loadDdc(coefficients, sectionCount)
}

/**
 * In-process ViPERDSP processor for stereo PCM.
 *
 * The existing Aeri SoundAudioProcessor is retained. ViPER is disabled by default.
 * Non-stereo streams pass through unchanged because the upstream ViPER core is stereo.
 */
@UnstableApi
internal class ViPERAudioProcessor : BaseAudioProcessor() {
    private var handle = 0L
    private var configuredFormat = AudioProcessor.AudioFormat.NOT_SET

    init {
        System.loadLibrary("viper_jni")
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val format = inputAudioFormat
        if (format == AudioProcessor.AudioFormat.NOT_SET || format.channelCount != 2) return

        if (handle == 0L || configuredFormat != format) {
            releaseEngine()
            handle = nativeCreate(format.sampleRate)
            configuredFormat = if (handle != 0L) format else AudioProcessor.AudioFormat.NOT_SET
        } else {
            nativeResetBuffers(handle)
        }
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return

        val format = inputAudioFormat
        val bytesPerSample = if (format.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameBytes = format.channelCount * bytesPerSample
        val bytes = inputBuffer.remaining()
        val output = replaceOutputBuffer(bytes).order(ByteOrder.nativeOrder())

        drainParamCommands()

        val canProcess = ViPERRuntime.enabled &&
            handle != 0L &&
            format.channelCount == 2 &&
            frameBytes > 0 &&
            bytes % frameBytes == 0

        if (canProcess) {
            val source = inputBuffer.slice().order(ByteOrder.nativeOrder())
            val frames = bytes / frameBytes
            val processed = nativeProcess(
                handle, source, output, frames,
                format.encoding == C.ENCODING_PCM_FLOAT,
            )
            if (processed) {
                inputBuffer.position(inputBuffer.limit())
                output.position(bytes)
            } else {
                output.put(inputBuffer)
            }
        } else {
            output.put(inputBuffer)
        }
        output.flip()
    }

    private fun drainParamCommands() {
        if (handle == 0L) return
        var queued = false
        while (true) {
            val command = ViPERRuntime.poll() ?: break
            queued = true
            when (command) {
                is ViPERParamCommand -> when (command.kind) {
                    ViPERParamCommand.Kind.Bool ->
                        nativeSetBool(handle, command.parameter, command.index, command.boolValue)
                    ViPERParamCommand.Kind.Int ->
                        nativeSetInt(handle, command.parameter, command.index, command.intValue)
                    ViPERParamCommand.Kind.Float ->
                        nativeSetFloat(handle, command.parameter, command.index, command.floatValue)
                }
                is ViPERKernelCommand ->
                    nativeLoadConvolverKernel(handle, command.samples, command.frameCount, command.channels, command.kernelId)
                is ViPERDdcCommand ->
                    nativeLoadDdcCoefficients(handle, command.coefficients, command.sectionCount)
                ViPERUnloadKernelCommand -> nativeUnloadConvolverKernel(handle)
            }
        }
        // Apply parameters even while the master switch is off. This keeps the native queue
        // current and avoids filling its bounded queue while audio is in bypass mode.
        if (queued) nativeFlushParams(handle)
    }

    override fun onReset() {
        releaseEngine()
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
    }

    private fun releaseEngine() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(sampleRate: Int): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeResetBuffers(handle: Long)
    private external fun nativeFlushParams(handle: Long)
    private external fun nativeLoadConvolverKernel(handle: Long, samples: FloatArray, frameCount: Int, channels: Int, kernelId: Int): Boolean
    private external fun nativeUnloadConvolverKernel(handle: Long)
    private external fun nativeLoadDdcCoefficients(handle: Long, coefficients: FloatArray, sectionCount: Int): Boolean
    private external fun nativeProcess(
        handle: Long,
        input: java.nio.ByteBuffer,
        output: java.nio.ByteBuffer,
        frames: Int,
        inputIsFloat: Boolean,
    ): Boolean
    private external fun nativeSetBool(handle: Long, parameter: Int, index: Int, value: Boolean): Boolean
    private external fun nativeSetInt(handle: Long, parameter: Int, index: Int, value: Int): Boolean
    private external fun nativeSetFloat(handle: Long, parameter: Int, index: Int, value: Float): Boolean
}
