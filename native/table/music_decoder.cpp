#include <jni.h>
#include <limits>
#include <memory>

#define STB_VORBIS_HEADER_ONLY
#include "vendor/stb_vorbis.c"

namespace {
constexpr int channels = 2;
constexpr int sampleRate = 48000;
constexpr int chunkFrames = 4096;

jshortArray fail(JNIEnv *env, const char *message, const char *type = "java/lang/IllegalArgumentException") {
    if (jclass error = env->FindClass(type)) env->ThrowNew(error, message);
    return nullptr;
}
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_dev_riichi_table_MusicDecoder_decode(JNIEnv *env, jobject, jbyteArray input, jint frames) {
    if (!input || frames <= 0 || frames > std::numeric_limits<jsize>::max() / channels)
        return fail(env, "Invalid music loop length");
    const jsize size = env->GetArrayLength(input);
    if (!size) return fail(env, "Empty music asset");

    // stb_vorbis borrows the compressed bytes until close. Never pin a critical
    // array across a full loop decode or allocate a second full-length PCM buffer.
    auto release = [env, input](jbyte *data) { env->ReleaseByteArrayElements(input, data, JNI_ABORT); };
    std::unique_ptr<jbyte, decltype(release)> bytes(env->GetByteArrayElements(input, nullptr), release);
    if (!bytes) return nullptr; // JVM exception pending

    int error = 0;
    std::unique_ptr<stb_vorbis, decltype(&stb_vorbis_close)> stream(
        stb_vorbis_open_memory(reinterpret_cast<const unsigned char *>(bytes.get()), size, &error, nullptr),
        stb_vorbis_close);
    if (!stream) {
        if (error == VORBIS_outofmem)
            return fail(env, "Cannot allocate Vorbis decoder", "java/lang/OutOfMemoryError");
        return fail(env, "Invalid Ogg Vorbis music asset");
    }
    const auto info = stb_vorbis_get_info(stream.get());
    if (info.channels != channels || info.sample_rate != sampleRate)
        return fail(env, "Music requires stereo 48000 Hz Vorbis");
    if (stb_vorbis_stream_length_in_samples64(stream.get()) != frames)
        return fail(env, "Music loop length differs from Ogg granule position");

    jshortArray pcm = env->NewShortArray(frames * channels);
    if (!pcm) return nullptr;
    jshort chunk[chunkFrames * channels];
    jsize offset = 0;
    for (;;) {
        // The input capacity counts shorts. The return value counts stereo frames.
        const int count = stb_vorbis_get_samples_short_interleaved(
            stream.get(), channels, chunk, chunkFrames * channels);
        if (count < 0 || count > frames - offset || stb_vorbis_get_error(stream.get()) != VORBIS__no_error)
            return fail(env, "Invalid Vorbis music data");
        if (!count) break;
        env->SetShortArrayRegion(pcm, offset * channels, count * channels, chunk);
        if (env->ExceptionCheck()) return nullptr;
        offset += count;
    }
    if (offset != frames) return fail(env, "Truncated Vorbis music loop");
    return pcm;
}
