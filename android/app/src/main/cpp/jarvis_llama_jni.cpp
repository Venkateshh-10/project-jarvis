#include <jni.h>
#include <string>
#include <vector>
#include <atomic>
#include <mutex>
#include <chrono>
#include <cstring>
#include <android/log.h>

#include "llama.h"

#define LOG_TAG "JarvisLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
std::string g_model_path;
std::atomic<bool> g_cancel{false};
std::atomic<bool> g_backend_init{false};

bool jarvis_abort_callback(void* /*data*/) {
    return g_cancel.load(std::memory_order_relaxed);
}

void ensure_backend() {
    bool expected = false;
    if (g_backend_init.compare_exchange_strong(expected, true)) {
        llama_backend_init();
    }
}

void free_locked() {
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_model_path.clear();
}

std::string json_escape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 16);
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeLoadModel(
    JNIEnv* env, jobject /*thiz*/, jstring jpath, jint n_ctx, jint n_threads) {
    ensure_backend();
    const char* cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath ? cpath : "");
    env->ReleaseStringUTFChars(jpath, cpath);

    std::lock_guard<std::mutex> lock(g_mutex);
    free_locked();

    auto mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0; // CPU NEON/dotprod default; QNN/Vulkan probed separately
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", path.c_str());
        return JNI_FALSE;
    }

    auto cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(n_ctx > 128 ? n_ctx : 1024);
    cparams.n_threads = n_threads > 0 ? n_threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    cparams.abort_callback = jarvis_abort_callback;
    cparams.abort_callback_data = nullptr;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama_context for %s", path.c_str());
        free_locked();
        return JNI_FALSE;
    }
    g_model_path = path;
    LOGI("Loaded GGUF model %s (ctx=%u threads=%d)", path.c_str(), cparams.n_ctx, cparams.n_threads);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeUnloadModel(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    g_cancel.store(true);
    std::lock_guard<std::mutex> lock(g_mutex);
    free_locked();
    LOGI("Unloaded GGUF model");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeIsLoaded(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_model != nullptr && g_ctx != nullptr) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeCancel(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    g_cancel.store(true);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeGenerate(
    JNIEnv* env, jobject /*thiz*/, jstring jprompt, jint max_tokens, jfloat temperature) {
    g_cancel.store(false);
    const char* cprompt = env->GetStringUTFChars(jprompt, nullptr);
    std::string prompt(cprompt ? cprompt : "");
    env->ReleaseStringUTFChars(jprompt, cprompt);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF(R"({"ok":false,"error":"model not loaded"})");
    }

    auto t_start = std::chrono::steady_clock::now();
    llama_memory_clear(llama_get_memory(g_ctx), true);

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    const int n_prompt_max = static_cast<int>(prompt.size()) + 16;
    std::vector<llama_token> tokens(n_prompt_max);
    int n_prompt = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                  tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (n_prompt < 0) {
        tokens.resize(-n_prompt);
        n_prompt = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                  tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    }
    if (n_prompt <= 0) {
        return env->NewStringUTF(R"({"ok":false,"error":"tokenization failed"})");
    }
    tokens.resize(n_prompt);

    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    int32_t decode_rc = llama_decode(g_ctx, batch);
    if (g_cancel.load() || decode_rc == 2) {
        long cancel_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - t_start).count();
        char cbuf[160];
        snprintf(cbuf, sizeof(cbuf),
                 R"({"ok":true,"text":"","tokens":0,"ttft_ms":%ld,"total_ms":%ld,"tps":0.00,"cancelled":true,"stage":"prefill"})",
                 cancel_ms, cancel_ms);
        return env->NewStringUTF(cbuf);
    }
    if (decode_rc != 0) {
        return env->NewStringUTF(R"({"ok":false,"error":"prompt decode failed"})");
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.90f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(42));
    }

    std::string output;
    int generated = 0;
    long ttft_ms = -1;
    bool cancelled = false;
    const int limit = max_tokens > 0 ? max_tokens : 96;

    for (int i = 0; i < limit; ++i) {
        if (g_cancel.load()) {
            cancelled = true;
            break;
        }
        llama_token tok = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) {
            break;
        }
        char piece[256];
        int len = llama_token_to_piece(vocab, tok, piece, sizeof(piece), 0, true);
        if (len > 0) {
            if (ttft_ms < 0) {
                ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                    std::chrono::steady_clock::now() - t_start).count();
            }
            output.append(piece, static_cast<size_t>(len));
        }
        generated++;

        llama_batch next = llama_batch_get_one(&tok, 1);
        int32_t step_rc = llama_decode(g_ctx, next);
        if (g_cancel.load() || step_rc == 2) {
            cancelled = true;
            break;
        }
        if (step_rc != 0) {
            break;
        }
    }

    llama_sampler_free(smpl);
    long total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t_start).count();
    double tps = total_ms > 0 ? (generated * 1000.0) / static_cast<double>(total_ms) : 0.0;

    char meta[256];
    snprintf(meta, sizeof(meta),
             R"(,"tokens":%d,"ttft_ms":%ld,"total_ms":%ld,"tps":%.2f,"cancelled":%s})",
             generated, ttft_ms < 0 ? total_ms : ttft_ms, total_ms, tps,
             cancelled ? "true" : "false");
    std::string resp = std::string(R"({"ok":true,"text":")") + json_escape(output) + "\"" + meta;
    return env->NewStringUTF(resp.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jarvis_agent_intelligence_NativeLlamaEngine_nativeSystemInfo(
    JNIEnv* env, jobject /*thiz*/) {
    ensure_backend();
    const char* info = llama_print_system_info();
    return env->NewStringUTF(info ? info : "llama.cpp arm64");
}
