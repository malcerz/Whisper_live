#include "src/whisper.cpp"
#include <jni.h>
#include <cstdlib>
#include <string>
#include <cstdio>
#include <exception>
#include <unistd.h>
#include <fcntl.h>
#ifdef WHISPER_BENCH_HEXAGON
extern "C" uint64_t whisper_bench_htp_completed_ops(void);
#endif
extern "C" JNIEXPORT jlong JNICALL Java_pl_whisperlive_BenchWorkerService_htpCompletedOps(JNIEnv *, jclass) {
#ifdef WHISPER_BENCH_HEXAGON
    return static_cast<jlong>(whisper_bench_htp_completed_ops());
#else
    return 0;
#endif
}

// A separate file per worker: survives SIGABRT/SIGSEGV or exit(1).
static FILE * bench_log_file = nullptr;
static void bench_native_log(enum ggml_log_level level, const char * text, void *) {
    (void)level;
    if (bench_log_file && text) {
        flockfile(bench_log_file);
        fputs(text, bench_log_file);
        fflush(bench_log_file);
        funlockfile(bench_log_file);
    }
}
extern "C" JNIEXPORT void JNICALL Java_pl_whisperlive_BenchWorkerService_configureNative(
    JNIEnv * env, jclass, jstring logPath, jstring modeName, jboolean safe, jboolean cpuDecoder, jboolean vkFp32) {
    const char * path = env->GetStringUTFChars(logPath, nullptr);
    const char * mode = env->GetStringUTFChars(modeName, nullptr);
    if (path) {
        bench_log_file = fopen(path, "a");
        if (bench_log_file) {
            setvbuf(bench_log_file, nullptr, _IONBF, 0);
            dup2(fileno(bench_log_file), STDERR_FILENO);
        }
        env->ReleaseStringUTFChars(logPath, path);
    }
    whisper_log_set(bench_native_log, nullptr);
    ggml_log_set(bench_native_log, nullptr);
    if (mode && (std::string(mode) == "vulkan" || std::string(mode) == "opencl")) setenv("WHISPER_BENCH_TRACE_GPU", "1", 1);
    if (mode && std::string(mode) == "hexagon") {
        setenv("GGML_HEXAGON_DEVICES", "HTP0", 1);
        setenv("GGML_HEXAGON_VERBOSE", "1", 1);
        setenv("WHISPER_BENCH_TRACE_GPU", "1", 1);
        if (bench_log_file) fputs("profile Hexagon: HTP0, auto DSP arch, HMX default\n", bench_log_file);
    }
    if (mode && std::string(mode) == "vulkan" && cpuDecoder) {
        setenv("WHISPER_BENCH_CPU_DECODER", "1", 1);
        if (bench_log_file) fputs("profile Vulkan HYBRID: encoder GPU; decoder weights/KV/scheduler CPU\n", bench_log_file);
    }
    if (mode && std::string(mode) == "vulkan" && safe) {
        const char * flags[] = {"GGML_VK_DISABLE_COOPMAT", "GGML_VK_DISABLE_COOPMAT2", "GGML_VK_DISABLE_INTEGER_DOT_PRODUCT", "GGML_VK_DISABLE_ASYNC", "GGML_VK_SERIALIZE_SUBMISSIONS", "GGML_VK_DISABLE_FUSION", "GGML_VK_DISABLE_GRAPH_OPTIMIZE" , "GGML_VK_DISABLE_MMVQ"};
        for (auto * key : flags) { setenv(key, "1", 1); if (bench_log_file) fprintf(bench_log_file, "profile %s=1\n", key); }
        if (vkFp32) {setenv("GGML_VK_DISABLE_F16", "1", 1);if (bench_log_file) fputs("profile GGML_VK_DISABLE_F16=1\n", bench_log_file);}
        else if (bench_log_file) fputs("profile Vulkan SAFE FP16: FP16 allowed\n", bench_log_file);
    }
    if (mode && std::string(mode) == "opencl" && safe) {
        setenv("GGML_OPENCL_ADRENO_XMEM_GEMM", "0", 1);
        setenv("GGML_OPENCL_DISABLE_FUSION", "1", 1);
        unsetenv("GGML_OPENCL_ADRENO_USE_LARGE_BUFFER");
        if (bench_log_file) fputs("profile OpenCL: xmem=0 fusion=0 large_buffer=0\n", bench_log_file);
    }
    if (mode) env->ReleaseStringUTFChars(modeName, mode);
}


extern "C" JNIEXPORT jlong JNICALL Java_pl_whisperlive_BenchWorkerService_openModel(
    JNIEnv * env, jclass, jstring path, jboolean gpu, jstring nativeDir) {
    const char * dir = env->GetStringUTFChars(nativeDir, nullptr);
    if (dir) { setenv("ADSP_LIBRARY_PATH", dir, 1); env->ReleaseStringUTFChars(nativeDir, dir); }
    const char * p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    auto params = whisper_context_default_params();
    params.use_gpu = gpu;
    params.flash_attn = false;
    whisper_context * ctx = nullptr;
    try {
        if (bench_log_file) fputs("STAGE native whisper_init_from_file_with_params begin\n", bench_log_file);
        ctx = whisper_init_from_file_with_params(p, params);
        if (bench_log_file) fprintf(bench_log_file, "STAGE native model init end: %s\n", ctx ? "OK" : "NULL");
    } catch (const std::exception & e) {
        if (bench_log_file) fprintf(bench_log_file, "Native C++ exception: %s\n", e.what());
    } catch (...) {
        if (bench_log_file) fputs("Unknown native C++ exception\n", bench_log_file);
    }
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
