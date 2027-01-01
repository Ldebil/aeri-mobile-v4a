#include <jni.h>
#include <cstdint>
#include "viper/ViPER.h"
#include "ViPERParams.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>
#include <vector>
#include <utility>

namespace {
enum class CommandKind : uint8_t { Bool, Int, Float, LoadKernel, UnloadKernel, LoadDdc };

struct ParamCommand {
    CommandKind kind;
    int32_t parameter;
    int32_t index;
    bool bool_value;
    int32_t int_value;
    float float_value;
    uint32_t frame_count = 0;
    uint32_t channels = 0;
    uint32_t kernel_id = 0;
    uint32_t section_count = 0;
    std::vector<float> payload;
};

class ViperEngine final {
public:
    explicit ViperEngine(uint32_t sample_rate) {
        dsp_.SetSamplingRate(sample_rate);
        dsp_.ResetAllEffects();
        block_.reserve(kMaxFramesPerBlock * 2);
        incoming_.reserve(kMaxQueuedCommands);
        ready_.reserve(kMaxQueuedCommands);
    }

    bool Enqueue(ParamCommand command) {
        std::lock_guard<std::mutex> lock(queue_mutex_);
        if (incoming_.size() >= kMaxQueuedCommands) return false;
        incoming_.push_back(std::move(command));
        return true;
    }

    bool EnqueueKernel(std::vector<float> samples, uint32_t frames,
                       uint32_t channels, uint32_t kernel_id) {
        if (frames < 16 || channels < 1 || channels > 2 ||
            samples.size() != static_cast<size_t>(frames) * channels) return false;
        ParamCommand command{};
        command.kind = CommandKind::LoadKernel;
        command.frame_count = frames;
        command.channels = channels;
        command.kernel_id = kernel_id;
        command.payload = std::move(samples);
        return Enqueue(std::move(command));
    }

    bool EnqueueUnloadKernel() {
        ParamCommand command{};
        command.kind = CommandKind::UnloadKernel;
        return Enqueue(std::move(command));
    }

    bool EnqueueDdc(std::vector<float> coefficients, uint32_t sections) {
        if (sections > 8192 || coefficients.size() != static_cast<size_t>(sections) * 10) return false;
        ParamCommand command{};
        command.kind = CommandKind::LoadDdc;
        command.section_count = sections;
        command.payload = std::move(coefficients);
        return Enqueue(std::move(command));
    }

    void RequestBuffersReset() { dsp_.RequestBuffersReset(); }
    void FlushParams() { ApplyQueuedCommands(); }

    bool Process(const uint8_t *input, uint8_t *output,
                 uint32_t frames, bool input_is_float) {
        if (input == nullptr || output == nullptr) return false;
        // Commands are drained by FlushParams() from the processor before each
        // Process() call. Avoid taking the command-queue mutex a second time here.

        const uint32_t bytes_per_sample =
            input_is_float ? sizeof(float) : sizeof(int16_t);

        uint32_t frame_offset = 0;
        while (frame_offset < frames) {
            const uint32_t block_frames =
                std::min(kMaxFramesPerBlock, frames - frame_offset);
            const size_t sample_count = static_cast<size_t>(block_frames) * 2;
            block_.resize(sample_count);

            const size_t byte_offset =
                static_cast<size_t>(frame_offset) * 2 * bytes_per_sample;
            const uint8_t *src = input + byte_offset;
            uint8_t *dst = output + byte_offset;

            if (input_is_float) {
                std::memcpy(block_.data(), src, sample_count * sizeof(float));
                // Keep non-finite input from poisoning the DSP's filter state.
                for (float &sample : block_) {
                    if (!std::isfinite(sample)) sample = 0.0f;
                }
            } else {
                for (size_t i = 0; i < sample_count; ++i) {
                    int16_t sample = 0;
                    std::memcpy(&sample, src + i * sizeof(int16_t), sizeof(int16_t));
                    block_[i] = static_cast<float>(sample) / 32768.0f;
                }
            }

            // ViPER::Process size is frames; the vector contains L/R samples.
            dsp_.Process(block_, block_frames);

            if (input_is_float) {
                for (float &sample : block_) {
                    if (!std::isfinite(sample)) sample = 0.0f;
                }
                std::memcpy(dst, block_.data(), sample_count * sizeof(float));
            } else {
                for (size_t i = 0; i < sample_count; ++i) {
                    const float finite_sample =
                        std::isfinite(block_[i]) ? block_[i] : 0.0f;
                    const float scaled =
                        std::clamp(finite_sample, -1.0f, 0.9999695f) * 32768.0f;
                    const int32_t rounded = static_cast<int32_t>(std::lrint(scaled));
                    const int16_t sample = static_cast<int16_t>(
                        std::clamp(rounded, -32768, 32767));
                    std::memcpy(dst + i * sizeof(int16_t), &sample, sizeof(int16_t));
                }
            }
            frame_offset += block_frames;
        }
        return true;
    }

private:
    void ApplyQueuedCommands() {
        {
            std::lock_guard<std::mutex> lock(queue_mutex_);
            incoming_.swap(ready_);
        }

        for (const ParamCommand &command : ready_) {
            if (command.kind == CommandKind::LoadKernel) {
                (void)dsp_.LoadConvolverKernel(
                    command.payload.data(), command.frame_count, command.channels, command.kernel_id);
                continue;
            }
            if (command.kind == CommandKind::UnloadKernel) {
                dsp_.UnloadConvolverKernel();
                continue;
            }
            if (command.kind == CommandKind::LoadDdc) {
                if (command.section_count == 0) {
                    dsp_.LoadDdcCoefficients(nullptr, nullptr, 0);
                } else {
                    const auto *rate_44100 = reinterpret_cast<const viper::BiquadSection *>(command.payload.data());
                    const auto *rate_48000 = rate_44100 + command.section_count;
                    dsp_.LoadDdcCoefficients(rate_44100, rate_48000, command.section_count);
                }
                continue;
            }

            viper::ParamValue value{};
            value.index = command.index;
            switch (command.kind) {
                case CommandKind::Bool:
                    value.type = viper::ParamValueType::kBool;
                    value.bool_value = command.bool_value;
                    break;
                case CommandKind::Int:
                    value.type = viper::ParamValueType::kInt;
                    value.int_value = command.int_value;
                    break;
                case CommandKind::Float:
                    value.type = viper::ParamValueType::kFloat;
                    value.float_value = command.float_value;
                    break;
                case CommandKind::LoadKernel:
                case CommandKind::UnloadKernel:
                case CommandKind::LoadDdc:
                    continue;
            }
            // All DSP parameter writes happen on the audio thread.
            (void)dsp_.DispatchParamValue(command.parameter, value);
        }
        ready_.clear();
    }

    static constexpr uint32_t kMaxFramesPerBlock = 1024;
    static constexpr size_t kMaxQueuedCommands = 2048;
    ViPER dsp_;
    std::vector<float> block_;
    std::mutex queue_mutex_;
    std::vector<ParamCommand> incoming_;
    std::vector<ParamCommand> ready_;
};

ViperEngine *FromHandle(jlong handle) {
    return reinterpret_cast<ViperEngine *>(static_cast<intptr_t>(handle));
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeCreate(
    JNIEnv *, jobject, jint sample_rate) {
    if (sample_rate <= 0) return 0;
    try {
        auto *engine = new ViperEngine(static_cast<uint32_t>(sample_rate));
        return static_cast<jlong>(reinterpret_cast<intptr_t>(engine));
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeDestroy(
    JNIEnv *, jobject, jlong handle) {
    delete FromHandle(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeResetBuffers(
    JNIEnv *, jobject, jlong handle) {
    if (auto *engine = FromHandle(handle)) engine->RequestBuffersReset();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeLoadConvolverKernel(
    JNIEnv *env, jobject, jlong handle, jfloatArray samples,
    jint frame_count, jint channels, jint kernel_id) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr || samples == nullptr || frame_count < 16 ||
        channels < 1 || channels > 2) return JNI_FALSE;
    const jsize length = env->GetArrayLength(samples);
    const uint64_t expected = static_cast<uint64_t>(frame_count) * static_cast<uint32_t>(channels);
    if (expected != static_cast<uint64_t>(length) || expected > 12'000'000ULL) return JNI_FALSE;
    std::vector<float> payload(static_cast<size_t>(length));
    env->GetFloatArrayRegion(samples, 0, length, payload.data());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return engine->EnqueueKernel(std::move(payload), static_cast<uint32_t>(frame_count),
                                 static_cast<uint32_t>(channels), static_cast<uint32_t>(kernel_id))
        ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeUnloadConvolverKernel(
    JNIEnv *, jobject, jlong handle) {
    if (auto *engine = FromHandle(handle)) (void)engine->EnqueueUnloadKernel();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeLoadDdcCoefficients(
    JNIEnv *env, jobject, jlong handle, jfloatArray coefficients, jint section_count) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr || coefficients == nullptr || section_count < 0 || section_count > 8192)
        return JNI_FALSE;
    const jsize length = env->GetArrayLength(coefficients);
    const uint64_t expected = static_cast<uint64_t>(section_count) * 10ULL;
    if (expected != static_cast<uint64_t>(length)) return JNI_FALSE;
    std::vector<float> payload(static_cast<size_t>(length));
    if (length > 0) env->GetFloatArrayRegion(coefficients, 0, length, payload.data());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return engine->EnqueueDdc(std::move(payload), static_cast<uint32_t>(section_count))
        ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeProcess(
    JNIEnv *env, jobject, jlong handle, jobject input_buffer,
    jobject output_buffer, jint frames, jboolean input_is_float) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr || frames < 0) return JNI_FALSE;

    auto *input = static_cast<const uint8_t *>(env->GetDirectBufferAddress(input_buffer));
    auto *output = static_cast<uint8_t *>(env->GetDirectBufferAddress(output_buffer));
    if (input == nullptr || output == nullptr) return JNI_FALSE;

    const size_t bytes_per_sample = input_is_float ? sizeof(float) : sizeof(int16_t);
    const size_t required = static_cast<size_t>(frames) * 2 * bytes_per_sample;
    const jlong input_capacity = env->GetDirectBufferCapacity(input_buffer);
    const jlong output_capacity = env->GetDirectBufferCapacity(output_buffer);
    if (input_capacity < 0 || output_capacity < 0 ||
        static_cast<uint64_t>(input_capacity) < required ||
        static_cast<uint64_t>(output_capacity) < required) {
        return JNI_FALSE;
    }

    return engine->Process(input, output, static_cast<uint32_t>(frames),
                           input_is_float == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetBool(
    JNIEnv *, jobject, jlong handle, jint parameter, jint index, jboolean value) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    ParamCommand command{};
    command.kind = CommandKind::Bool;
    command.parameter = parameter;
    command.index = index;
    command.bool_value = value == JNI_TRUE;
    return engine->Enqueue(std::move(command)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetInt(
    JNIEnv *, jobject, jlong handle, jint parameter, jint index, jint value) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    ParamCommand command{};
    command.kind = CommandKind::Int;
    command.parameter = parameter;
    command.index = index;
    command.int_value = value;
    return engine->Enqueue(std::move(command)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetFloat(
    JNIEnv *, jobject, jlong handle, jint parameter, jint index, jfloat value) {
    auto *engine = FromHandle(handle);
    if (engine == nullptr) return JNI_FALSE;
    ParamCommand command{};
    command.kind = CommandKind::Float;
    command.parameter = parameter;
    command.index = index;
    command.float_value = value;
    return engine->Enqueue(std::move(command)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeFlushParams(
    JNIEnv *, jobject, jlong handle) {
    if (auto *engine = FromHandle(handle)) engine->FlushParams();
}

// Register methods explicitly rather than relying on exported JNI symbol names.
// This also makes the binding resilient to native symbol stripping and R8 changes.
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm == nullptr ||
        vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK ||
        env == nullptr) {
        return JNI_ERR;
    }

    jclass processor = env->FindClass(
        "io/github/grapedjuice/ytmrs/player/ViPERAudioProcessor");
    if (processor == nullptr) {
        return JNI_ERR;
    }

    static JNINativeMethod methods[] = {
        {const_cast<char *>("nativeCreate"), const_cast<char *>("(I)J"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeCreate)},
        {const_cast<char *>("nativeDestroy"), const_cast<char *>("(J)V"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeDestroy)},
        {const_cast<char *>("nativeResetBuffers"), const_cast<char *>("(J)V"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeResetBuffers)},
        {const_cast<char *>("nativeFlushParams"), const_cast<char *>("(J)V"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeFlushParams)},
        {const_cast<char *>("nativeLoadConvolverKernel"), const_cast<char *>("(J[FIII)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeLoadConvolverKernel)},
        {const_cast<char *>("nativeUnloadConvolverKernel"), const_cast<char *>("(J)V"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeUnloadConvolverKernel)},
        {const_cast<char *>("nativeLoadDdcCoefficients"), const_cast<char *>("(J[FI)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeLoadDdcCoefficients)},
        {const_cast<char *>("nativeProcess"), const_cast<char *>("(JLjava/nio/ByteBuffer;Ljava/nio/ByteBuffer;IZ)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeProcess)},
        {const_cast<char *>("nativeSetBool"), const_cast<char *>("(JIIZ)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetBool)},
        {const_cast<char *>("nativeSetInt"), const_cast<char *>("(JIII)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetInt)},
        {const_cast<char *>("nativeSetFloat"), const_cast<char *>("(JIIF)Z"),
         reinterpret_cast<void *>(Java_io_github_grapedjuice_ytmrs_player_ViPERAudioProcessor_nativeSetFloat)},
    };

    const jint result = env->RegisterNatives(
        processor, methods, static_cast<jint>(sizeof(methods) / sizeof(methods[0])));
    env->DeleteLocalRef(processor);
    return result == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}

