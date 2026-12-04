#include "src/whisper.cpp"
#include <jni.h>
#include <cstdlib>
#include <string>

extern "C" JNIEXPORT jlong JNICALL Java_pl_whisperlive_BenchWorkerService_openModel(
    JNIEnv * env, jclass, jstring path, jboolean gpu, jstring nativeDir) {
    const char * dir = env->GetStringUTFChars(nativeDir, nullptr);
    if (dir) { setenv("ADSP_LIBRARY_PATH", dir, 1); env->ReleaseStringUTFChars(nativeDir, dir); }
    const char * p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    auto params = whisper_context_default_params();
    params.use_gpu = gpu;
    params.flash_attn = false;
    auto * ctx = whisper_init_from_file_with_params(p, params);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}
extern "C" JNIEXPORT jstring JNICALL Java_pl_whisperlive_BenchWorkerService_backends(
    JNIEnv * env, jclass, jlong ptr) {
    auto * ctx = reinterpret_cast<whisper_context *>(ptr);
    std::string names;
    if (ctx && ctx->state) for (auto * b : ctx->state->backends) {
        if (!names.empty()) names += ", ";
        names += ggml_backend_name(b);
    }
    return env->NewStringUTF(names.c_str());
}
extern "C" JNIEXPORT jfloatArray JNICALL Java_pl_whisperlive_BenchWorkerService_mel(
    JNIEnv * env, jclass, jlong ptr, jfloatArray samples, jint threads) {
    auto * ctx = reinterpret_cast<whisper_context *>(ptr);
    if (!ctx || !samples) return nullptr;
    auto * audio = env->GetFloatArrayElements(samples, nullptr);
    if (!audio) return nullptr;
    int rc = whisper_pcm_to_mel(ctx, audio, env->GetArrayLength(samples), threads);
    env->ReleaseFloatArrayElements(samples, audio, JNI_ABORT);
    if (rc != 0 || ctx->state->mel.n_mel != 80 || ctx->state->mel.n_len < 3000) return nullptr;
    jfloatArray out = env->NewFloatArray(80 * 3000);
    for (int i = 0; i < 80; i++) env->SetFloatArrayRegion(out, i*3000, 3000,
        ctx->state->mel.data.data() + i*ctx->state->mel.n_len);
    return out;
}
