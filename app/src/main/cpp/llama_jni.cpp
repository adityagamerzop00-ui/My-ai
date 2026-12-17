// JNI bridge to llama.cpp for the control plane: grammar-constrained greedy decoding with KV-cache prefix reuse.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <mutex>
#include <string>
#include <vector>
#include "llama.h"

#define TAG "LlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_batch_ext *batch = nullptr;
    std::vector<llama_token> cached;   // tokens currently in the KV cache (seq 0)
    std::atomic<bool> cancel{false};
    std::mutex lock;
};

std::once_flag g_backend_once;

void log_cb(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(ANDROID_LOG_WARN, TAG, "%s", text);
}

void batch_fill(llama_batch_ext *batch, const llama_token *toks, int32_t n, llama_pos pos0, bool logits_last) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, toks[i]);
        const llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    if (logits_last) llama_batch_ext_set_output_logits(batch, n - 1, true);
}

std::string jstr(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Prefill tokens[from..] in n_batch chunks; logits only for the very last token.
bool prefill(Engine *e, const std::vector<llama_token> &toks, size_t from) {
    const int32_t nb = (int32_t) llama_n_batch(e->ctx);
    for (size_t i = from; i < toks.size(); i += nb) {
        if (e->cancel.load()) return false;
        const int32_t n = (int32_t) std::min<size_t>(nb, toks.size() - i);
        const bool last = i + n == toks.size();
        batch_fill(e->batch, toks.data() + i, n, (llama_pos) i, last);
        if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch) != 0) return false;
    }
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_localagent_intent_LlamaNative_load(JNIEnv *env, jobject, jstring jpath, jint n_ctx, jint n_threads) {
    std::call_once(g_backend_once, [] { llama_log_set(log_cb, nullptr); llama_backend_init(); });
    const std::string path = jstr(env, jpath);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) { LOGE("failed to load %s", path.c_str()); return 0; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 256;
    cp.n_ubatch = 256;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) { LOGE("failed to create context"); llama_model_free(model); return 0; }

    auto *e = new Engine();
    e->model = model;
    e->ctx = ctx;
    e->vocab = llama_model_get_vocab(model);
    e->batch = llama_batch_ext_init(ctx);
    LOGI("loaded %s (ctx %d, threads %d)", path.c_str(), n_ctx, n_threads);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jstring JNICALL
Java_com_localagent_intent_LlamaNative_complete(JNIEnv *env, jobject, jlong handle, jstring jprompt, jstring jgrammar, jint max_tokens) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return env->NewStringUTF("");
    std::lock_guard<std::mutex> guard(e->lock);
    e->cancel.store(false);

    const std::string prompt = jstr(env, jprompt);
    const std::string grammar = jstr(env, jgrammar);

    // Tokenize (parse_special so <|im_start|> etc. become control tokens).
    int32_t n = -llama_tokenize(e->vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> toks(n);
    if (llama_tokenize(e->vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), n, true, true) < 0)
        return env->NewStringUTF("");
    const int32_t n_ctx = (int32_t) llama_n_ctx(e->ctx);
    if ((int32_t) toks.size() + max_tokens >= n_ctx) { LOGE("prompt too long: %zu", toks.size()); return env->NewStringUTF(""); }

    // Reuse the longest common prefix already in the KV cache (the static system prompt).
    size_t common = 0;
    while (common < e->cached.size() && common < toks.size() && e->cached[common] == toks[common]) ++common;
    if (common == toks.size()) --common;                // must decode at least one token to get logits
    llama_memory_t mem = llama_get_memory(e->ctx);
    if (!llama_memory_seq_rm(mem, 0, (llama_pos) common, -1)) { llama_memory_clear(mem, true); common = 0; }
    e->cached.resize(common);

    if (!prefill(e, toks, common)) { llama_memory_clear(mem, true); e->cached.clear(); return env->NewStringUTF(""); }
    e->cached = toks;
    if (max_tokens <= 0) return env->NewStringUTF("");  // warm-up call: prefill only

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (!grammar.empty()) {
        llama_sampler *g = llama_sampler_init_grammar(e->vocab, grammar.c_str(), "root");
        if (!g) { LOGE("grammar failed to parse"); llama_sampler_free(smpl); return env->NewStringUTF(""); }
        llama_sampler_chain_add(smpl, g);
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    std::string out;
    for (int i = 0; i < max_tokens; ++i) {
        if (e->cancel.load()) break;
        llama_token id = llama_sampler_sample(smpl, e->ctx, -1);
        if (llama_vocab_is_eog(e->vocab, id)) break;
        char buf[256];
        int len = llama_token_to_piece(e->vocab, id, buf, sizeof(buf), 0, false);
        if (len > 0) out.append(buf, len);
        batch_fill(e->batch, &id, 1, (llama_pos) e->cached.size(), true);
        if (llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch) != 0) break;
        e->cached.push_back(id);
    }
    llama_sampler_free(smpl);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_localagent_intent_LlamaNative_cancel(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e) e->cancel.store(true);
}

JNIEXPORT void JNICALL
Java_com_localagent_intent_LlamaNative_free(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    e->cancel.store(true);
    {
        std::lock_guard<std::mutex> guard(e->lock);   // wait for a running completion to stop
        llama_batch_ext_free(e->batch);
        llama_free(e->ctx);
        llama_model_free(e->model);
    }
    delete e;
}

} // extern "C"
