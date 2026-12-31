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
extern "C" int whisper_bench_htp_arch(void);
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
static bool bench_hex_flash = false;
static bool bench_hex_mode = false;

extern "C" JNIEXPORT jint JNICALL Java_pl_whisperlive_BenchWorkerService_hexagonArch(JNIEnv *, jclass) {
#ifdef WHISPER_BENCH_HEXAGON
    return whisper_bench_htp_arch();
#else
    return 0;
#endif
}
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
    JNIEnv * env, jclass, jstring logPath, jstring modeName, jboolean safe, jboolean cpuDecoder, jboolean vkFp32, jint hexProfile, jboolean hexVerbose) {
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
        bench_hex_mode = true;
        bench_hex_flash = hexProfile == 3;
        setenv("GGML_HEXAGON_DEVICES", "HTP0", 1);
        setenv("GGML_HEXAGON_VERBOSE", hexVerbose ? "1" : "0", 1);
        setenv("WHISPER_BENCH_TRACE_GPU", "1", 1);
        if (hexProfile == 1) {
            setenv("GGML_HEXAGON_NHMX", "1", 1);
            setenv("GGML_HEXAGON_MM_SELECT", "3", 1);
        } else if (hexProfile == 2) {
            setenv("GGML_HEXAGON_NHMX", "0", 1);
            setenv("GGML_HEXAGON_MM_SELECT", "2", 1);
            setenv("GGML_HEXAGON_FA_SELECT", "1", 1);
        } else if (hexProfile == 4) {
            setenv("WHISPER_BENCH_CPU_DECODER", "1", 1);
        }
        if (bench_log_file) fprintf(bench_log_file, "profile Hexagon: HTP0, auto DSP arch, profile=%d, flash=%d, verbose=%d\n",
            (int)hexProfile, (int)bench_hex_flash, (int)hexVerbose);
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


#ifdef WHISPER_BENCH_HEXAGON
// Direct HTP graph, not the fallback scheduler. Compare all output elements,
// including padding and sentinel values around the destination view.
static bool bench_hex_cpy_case(ggml_backend_t backend, int test) {
    const bool reverse = test == 2, transpose = test == 3, padded = test == 4;
    const int64_t w = test == 0 ? 128 : (test == 1 || test == 2) ? 1280 : 7;
    const int64_t h = test == 0 ? 4 : (test == 1 || test == 2) ? 1500 : 5;
    const int64_t n = w*h, offset = 64, pitch = w+3;
    const int64_t dest_count = offset+(padded ? pitch*h : n)+64;
    const ggml_type src_type = reverse ? GGML_TYPE_F16 : GGML_TYPE_F32;
    const ggml_type dst_type = reverse ? GGML_TYPE_F32 : GGML_TYPE_F16;
    const size_t ds = ggml_type_size(dst_type);
    auto * gctx = ggml_init({ggml_tensor_overhead()*12 + ggml_graph_overhead(), nullptr, true});
    if (!gctx) return false;
    auto * src_base = ggml_new_tensor_2d(gctx, src_type, w, h);
    auto * src = transpose ? ggml_transpose(gctx, src_base) : src_base;
    auto * dst_base = ggml_new_tensor_1d(gctx, dst_type, dest_count);
    ggml_tensor * dst = nullptr;
    if (padded) dst = ggml_view_2d(gctx, dst_base, w, h, pitch*ds, offset*ds);
    else if (test == 0) dst = ggml_view_2d(gctx, dst_base, w, h, w*ds, offset*ds);
    else dst = ggml_view_1d(gctx, dst_base, n, offset*ds);
    auto * op = ggml_cpy(gctx, src, dst);
    auto * graph = ggml_new_graph(gctx);
    ggml_build_forward_expand(graph, op);
    auto * buffer = ggml_backend_alloc_ctx_tensors(gctx, backend);
    bool ok = false;
    if (buffer && ggml_backend_supports_op(backend, op)) {
        std::vector<float> input(n), expected(dest_count, -123.0f);
        for (int64_t i=0; i<n; ++i) input[i] = float(i%127-63)*0.125f;
        for (int64_t i=0; i<n; ++i) {
            const int64_t si = transpose ? (i%h)*w+i/h : i;
            const int64_t di = offset + (padded ? (i/w)*pitch+i%w : i);
            expected[di] = input[si];
        }
        std::vector<float> out32(dest_count, -123.0f);
        std::vector<ggml_fp16_t> in16, out16;
        if (reverse) {
            in16.resize(n);
            for (int64_t i=0;i<n;++i) in16[i]=ggml_fp32_to_fp16(input[i]);
            ggml_backend_tensor_set(src_base, in16.data(), 0, n*sizeof(ggml_fp16_t));
            ggml_backend_tensor_set(dst_base, out32.data(), 0, dest_count*sizeof(float));
        } else {
            out16.assign(dest_count, ggml_fp32_to_fp16(-123.0f));
            ggml_backend_tensor_set(src_base, input.data(), 0, n*sizeof(float));
            ggml_backend_tensor_set(dst_base, out16.data(), 0, dest_count*sizeof(ggml_fp16_t));
        }
        const uint64_t before = whisper_bench_htp_completed_ops();
        if (ggml_backend_graph_compute(backend, graph) == GGML_STATUS_SUCCESS) {
            ggml_backend_synchronize(backend);
            if (reverse) ggml_backend_tensor_get(dst_base, out32.data(), 0, dest_count*sizeof(float));
            else {
                ggml_backend_tensor_get(dst_base, out16.data(), 0, dest_count*sizeof(ggml_fp16_t));
                for (int64_t i=0;i<dest_count;++i) out32[i]=ggml_fp16_to_fp32(out16[i]);
            }
            ok = whisper_bench_htp_completed_ops() > before;
            for (int64_t i=0;i<dest_count;++i) {
                if (out32[i] != expected[i]) { ok = false; break; }
            }
        }
    }
    if (buffer) ggml_backend_buffer_free(buffer);
    ggml_free(gctx);
    return ok;
}
static bool bench_hex_preflight() {
    auto * dev = ggml_backend_dev_by_name("HTP0");
    auto * backend = dev ? ggml_backend_dev_init(dev, nullptr) : nullptr;
    if (!backend) {
        if (bench_log_file) fputs("HTP preflight: HTP0 unavailable\n", bench_log_file);
        return false;
    }
    const char * names[] = {"same shape + offset", "1280x1500 -> flat KV + offset",
        "reverse F16 -> F32", "transposed source", "padded destination view"};
    bool all = true;
    for (int i=0;i<5;++i) {
        if (bench_log_file) fprintf(bench_log_file, "HTP preflight CPY %s begin\n", names[i]);
        const bool ok = bench_hex_cpy_case(backend, i);
        if (bench_log_file) fprintf(bench_log_file, "HTP preflight CPY %s: %s\n", names[i], ok ? "PASS" : "FAIL");
        all &= ok;
        if (!ok) break;
    }
    ggml_backend_free(backend);
    return all;
}
#endif

extern "C" JNIEXPORT jstring JNICALL Java_pl_whisperlive_BenchWorkerService_phaseTimes(
    JNIEnv * env, jclass, jlong ptr) {
    auto * ctx = reinterpret_cast<whisper_context *>(ptr);
    char out[256] = {};
    if (ctx && ctx->state) snprintf(out, sizeof(out),
        "Encoder+conv+cross: %.3f s; decoder: %.3f s\n",
        ctx->state->t_encode_us/1e6, ctx->state->t_decode_us/1e6);
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT jlong JNICALL Java_pl_whisperlive_BenchWorkerService_openModel(
    JNIEnv * env, jclass, jstring path, jboolean gpu, jstring nativeDir) {
    const char * dir = env->GetStringUTFChars(nativeDir, nullptr);
    if (dir) { setenv("ADSP_LIBRARY_PATH", dir, 1); env->ReleaseStringUTFChars(nativeDir, dir); }
    const char * p = env->GetStringUTFChars(path, nullptr);
    if (!p) return 0;
    auto params = whisper_context_default_params();
    params.use_gpu = gpu;
    params.flash_attn = bench_hex_mode && bench_hex_flash;
    whisper_context * ctx = nullptr;
    try {
#ifdef WHISPER_BENCH_HEXAGON
        if (bench_hex_mode && !bench_hex_preflight()) {
            if (bench_log_file) fputs("HTP preflight failed; model inference not attempted\n", bench_log_file);
            env->ReleaseStringUTFChars(path, p);
            return 0;
        }
#endif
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
