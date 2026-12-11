#include <jni.h>
#include <llama.h>

#include <memory>
#include <string>
#include <vector>

namespace {
static_assert(GGML_TYPE_STQ1_0 == 43, "Keep the packaged GGUF type IDs in sync");
constexpr int context_size = 768;
constexpr int max_output_tokens = 256;

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool special) {
    std::vector<llama_token> tokens(text.size() + 8);
    const int count = llama_tokenize(vocab, text.data(), text.size(), tokens.data(), tokens.size(), false, special);
    if (count <= 0) return {};
    tokens.resize(count);
    return tokens;
}

// All JNI calls run on the same serial executor.
std::unique_ptr<llama_model, decltype(&llama_model_free)> model(nullptr, llama_model_free);

std::string translate(const char * path, const std::string & body, int target) {
    if (!model) {
        static const bool initialized = [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
            return true;
        }();
        (void) initialized;
        auto model_params = llama_model_default_params();
        model_params.n_gpu_layers = 0;
        model.reset(llama_model_load_from_file(path, model_params));
        if (!model) return {};
    }

    const llama_vocab * vocab = llama_model_get_vocab(model.get());
    const std::string instruction = target == 0
        ? "将以下文本翻译成英语，只输出译文，不要额外解释：\n\n"
        : target == 2
            ? "Translate the following text into Traditional Chinese. Output only the translation.\n\n"
            : "Translate the following text into Simplified Chinese. Output only the translation.\n\n";
    auto tokens = tokenize(vocab, "<｜hy_begin▁of▁sentence｜><｜hy_User｜>" + instruction, true);
    const auto source = tokenize(vocab, body, false);
    const auto suffix = tokenize(vocab, "<｜hy_Assistant｜>", true);
    if (tokens.empty() || source.empty() || suffix.empty()) return {};
    tokens.insert(tokens.end(), source.begin(), source.end());
    tokens.insert(tokens.end(), suffix.begin(), suffix.end());
    if (tokens.size() > context_size - max_output_tokens) return {};

    auto params = llama_context_default_params();
    params.n_ctx = context_size;
    params.n_batch = context_size;
    params.n_ubatch = 128;
    params.n_threads = 1;
    params.n_threads_batch = 1;
    const std::unique_ptr<llama_context, decltype(&llama_free)> context(
        llama_init_from_model(model.get(), params), llama_free);
    if (!context || llama_decode(context.get(), llama_batch_get_one(tokens.data(), tokens.size())) != 0) return {};

    const std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.6f, 1));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));

    std::string result;
    for (int i = 0; i < max_output_tokens; ++i) {
        llama_token token = llama_sampler_sample(sampler.get(), context.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) return result;
        char piece[256];
        const int count = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (count < 0) return {};
        result.append(piece, count);
        if (llama_decode(context.get(), llama_batch_get_one(&token, 1)) != 0) return {};
    }
    // An incomplete translation can change the meaning of a message.
    return {};
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_thoughtcrime_securesms_translation_LocalMessageTranslation_translateNative(
    JNIEnv * env, jobject, jstring model_path, jbyteArray input, jint target) {
    const char * path = env->GetStringUTFChars(model_path, nullptr);
    if (!path) return nullptr;

    std::string result;
    try {
        std::string body(env->GetArrayLength(input), '\0');
        env->GetByteArrayRegion(input, 0, body.size(), reinterpret_cast<jbyte *>(body.data()));
        if (!env->ExceptionCheck()) result = translate(path, body, target);
    } catch (const std::exception &) {
        // Signal the failure without exposing message text in error output.
    }
    env->ReleaseStringUTFChars(model_path, path);
    if (result.empty() || env->ExceptionCheck()) return nullptr;

    jbyteArray output = env->NewByteArray(result.size());
    if (output) env->SetByteArrayRegion(output, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_org_thoughtcrime_securesms_translation_LocalMessageTranslation_releaseNativeModel(JNIEnv *, jobject) {
    model.reset();
}
