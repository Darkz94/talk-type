// Bridge between Kotlin (LocalWhisper.kt) and whisper.cpp.
#include <jni.h>
#include <string>
#include <android/log.h>
#include "whisper.h"

#define TAG "TalkTypeWhisper"

extern "C" JNIEXPORT jlong JNICALL
Java_com_darkz94_talktype_LocalWhisper_nativeInit(JNIEnv *env, jobject, jstring modelPath) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);
    if (ctx == nullptr) __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to load model");
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_darkz94_talktype_LocalWhisper_nativeFree(JNIEnv *, jobject, jlong handle) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx != nullptr) whisper_free(ctx);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_darkz94_talktype_LocalWhisper_nativeTranscribe(
        JNIEnv *env, jobject, jlong handle, jfloatArray samples, jstring language, jstring prompt, jint threads) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) return nullptr;

    const char *lang = env->GetStringUTFChars(language, nullptr);
    const char *initialPrompt = env->GetStringUTFChars(prompt, nullptr);
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.translate = false;
    p.language = lang;
    p.detect_language = false;
    p.no_context = true;
    p.no_timestamps = true;
    p.single_segment = false;
    p.suppress_blank = true;
    p.print_special = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    if (initialPrompt != nullptr && initialPrompt[0] != '\0') p.initial_prompt = initialPrompt;

    int rc = whisper_full(ctx, p, data, n);

    std::string out;
    if (rc == 0) {
        const int segments = whisper_full_n_segments(ctx);
        for (int i = 0; i < segments; ++i) {
            const char *t = whisper_full_get_segment_text(ctx, i);
            if (t != nullptr) out += t;
        }
    } else {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "whisper_full failed: %d", rc);
    }

    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    env->ReleaseStringUTFChars(language, lang);
    env->ReleaseStringUTFChars(prompt, initialPrompt);
    if (rc != 0) return nullptr;
    // Return raw UTF-8 bytes (NewStringUTF can't handle every character safely).
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}
