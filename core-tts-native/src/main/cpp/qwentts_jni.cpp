#include <mutex>
#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <dirent.h>
#include <time.h>
#include <unistd.h>
#include <stdlib.h>
#include <sys/resource.h>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <set>
#include <string>
#include <vector>

#include "ggml-cpu.h"
#include "min-frames.h"
#include "qwen.h"

#define LOG_TAG "VoiceReadTTS"

// English fork: the sampling temperature for the next lines; 0 means the model's own.
static std::atomic<float> g_temperature{0.0f};
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

struct EngineHolder {
    qt_context * ctx = nullptr;
    std::atomic<bool> cancel_flag{false};
};

// ---------------------------------------------------------------------------------------------
// CPU layout, thread count and core pinning
// ---------------------------------------------------------------------------------------------

// Cores whose top frequency is at least this are never treated as "little" cores.
static const long FAST_CLUSTER_KHZ = 2800000L;

static std::atomic<int> g_thread_override{0};   // 0 = automatic
static std::atomic<int> g_sme_mode{1};          // 1 = automatic, 0 = SME kernels off
static std::atomic<int> g_threads_in_use{0};
static std::atomic<int> g_pinned_cores{0};

// English fork: which cores the engine is tied to and their top speeds, and which threads are the
// engine's own. Kept so that the threads can be tied again before each line (the system unties
// them whenever it moves the process between its groups, as when the app leaves the screen) and
// so that the speed log can say how the phone treated the engine while a line was made.
static std::mutex g_pin_mutex;
static cpu_set_t g_pin_mask;
static bool g_pin_valid = false;
static std::vector<int> g_pin_core_ids;
static std::vector<long> g_pin_core_khz;
static std::vector<int> g_engine_tids;

static std::set<int> threads_of_this_process() {
    std::set<int> tids;
    DIR * d = opendir("/proc/self/task");
    if (!d) return tids;
    while (struct dirent * e = readdir(d)) {
        int tid = atoi(e->d_name);
        if (tid > 0) tids.insert(tid);
    }
    closedir(d);
    return tids;
}

static void retie_engine_threads() {
    std::lock_guard<std::mutex> lock(g_pin_mutex);
    if (!g_pin_valid) return;
    for (int tid : g_engine_tids) sched_setaffinity(tid, sizeof(g_pin_mask), &g_pin_mask);
}

static double clock_seconds(clockid_t which) {
    struct timespec ts = {};
    clock_gettime(which, &ts);
    return static_cast<double>(ts.tv_sec) + static_cast<double>(ts.tv_nsec) * 1e-9;
}

// How fast the engine's cores are clocked right now, as a share of their top speed (0..1), or a
// negative number where the phone does not let an app read it.
static double engine_core_speed_now() {
    std::vector<int> ids;
    std::vector<long> top;
    {
        std::lock_guard<std::mutex> lock(g_pin_mutex);
        ids = g_pin_core_ids;
        top = g_pin_core_khz;
    }
    double sum = 0.0;
    int n = 0;
    for (size_t i = 0; i < ids.size(); ++i) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", ids[i]);
        FILE * f = fopen(path, "r");
        if (!f) continue;
        long khz = 0;
        if (fscanf(f, "%ld", &khz) == 1 && khz > 0 && top[i] > 0) {
            sum += static_cast<double>(khz) / static_cast<double>(top[i]);
            n++;
        }
        fclose(f);
    }
    return n > 0 ? sum / n : -1.0;
}

// The group the system has put this process in ("top-app" while its app is on screen,
// "foreground", "background" and so on): each group is allowed different cores.
static std::string process_group_now() {
    char buf[96] = {};
    FILE * f = fopen("/proc/self/cpuset", "r");
    if (!f) return "?";
    if (!fgets(buf, sizeof(buf), f)) buf[0] = 0;
    fclose(f);
    std::string g(buf);
    while (!g.empty() && (g.back() == '\n' || g.back() == ' ')) g.pop_back();
    while (!g.empty() && g.front() == '/') g.erase(g.begin());
    for (char & c : g) if (c == ';' || c == ' ') c = '_';
    return g.empty() ? "none" : g;
}

static int cores_allowed_now() {
    cpu_set_t mask;
    CPU_ZERO(&mask);
    if (sched_getaffinity(0, sizeof(mask), &mask) != 0) return -1;
    return CPU_COUNT(&mask);
}

struct CpuLayout {
    long freqs[32] = {};
    long min_freq = 0;
    long max_freq = 0;
    int valid = 0;
};

static CpuLayout read_cpu_layout() {
    CpuLayout l;
    for (int i = 0; i < 32; ++i) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE * f = fopen(path, "r");
        if (!f) continue;
        long khz = 0;
        if (fscanf(f, "%ld", &khz) == 1 && khz > 0) {
            l.freqs[i] = khz;
            if (l.min_freq == 0 || khz < l.min_freq) l.min_freq = khz;
            if (khz > l.max_freq) l.max_freq = khz;
            l.valid++;
        }
        fclose(f);
    }
    // English fork: where the clock speeds cannot be read (some phones keep them from apps), the
    // kernel's own rating of each core does instead: 1024 for the fastest, less for the rest. It
    // is turned into a speed of the same kind so that the rules below hold for both.
    if (l.valid == 0) {
        for (int i = 0; i < 32; ++i) {
            char path[96];
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", i);
            FILE * f = fopen(path, "r");
            if (!f) continue;
            long capacity = 0;
            if (fscanf(f, "%ld", &capacity) == 1 && capacity > 0) {
                long khz = capacity * 3200;
                l.freqs[i] = khz;
                if (l.min_freq == 0 || khz < l.min_freq) l.min_freq = khz;
                if (khz > l.max_freq) l.max_freq = khz;
                l.valid++;
            }
            fclose(f);
        }
    }
    return l;
}

// A performance core is one that is not in the slowest cluster, or any core when even the slowest
// cluster is fast. The second half matters on chips with no little cores: Snapdragon 8 Elite has
// 2 x 4.47 GHz + 6 x 3.53 GHz, and "skip the slowest cluster" left 6 of its 8 cores unused.
static bool is_perf_core(const CpuLayout & l, int i) {
    if (l.freqs[i] <= 0) return false;
    return l.freqs[i] > l.min_freq || l.freqs[i] >= FAST_CLUSTER_KHZ;
}

static int count_perf_cores(const CpuLayout & l) {
    int n = 0;
    for (int i = 0; i < 32; ++i) if (is_perf_core(l, i)) n++;
    return n;
}

// Mirrors backend_cpu_n_threads() in qwentts.cpp/src/backend.h.
static int auto_thread_count(const CpuLayout & l) {
    if (l.valid >= 4 && l.max_freq > l.min_freq) {
        int perf = count_perf_cores(l);
        if (perf >= 2) return perf > 6 ? 6 : perf;
    }
    if (l.valid >= 8) return 6;
    if (l.valid >= 6) return 4;
    return l.valid > 0 ? l.valid : 4;
}

static int resolved_thread_count(const CpuLayout & l) {
    int o = g_thread_override.load(std::memory_order_relaxed);
    return (o >= 1 && o <= 32) ? o : auto_thread_count(l);
}

// Pin this thread (and the ggml worker threads it spawns, which inherit the mask) to the
// performance cores, so that a little core never becomes the straggler in each matrix multiply.
// If more threads were requested than there are performance cores, every core is allowed instead.
static void pin_to_performance_cores(bool verbose_log) {
    CpuLayout l = read_cpu_layout();
    if (l.valid < 4 || l.max_freq <= l.min_freq) return;

    const int threads = resolved_thread_count(l);
    const bool use_all = threads > count_perf_cores(l);

    cpu_set_t mask;
    CPU_ZERO(&mask);
    int pinned_count = 0;
    std::string core_list;
    for (int i = 0; i < 32; ++i) {
        if (l.freqs[i] > 0 && (use_all || is_perf_core(l, i))) {
            CPU_SET(i, &mask);
            pinned_count++;
            if (!core_list.empty()) core_list += ",";
            core_list += std::to_string(i);
        }
    }
    if (pinned_count >= 2) {
        int rc = sched_setaffinity(0, sizeof(mask), &mask);
        {
            std::lock_guard<std::mutex> lock(g_pin_mutex);
            g_pin_mask = mask;
            g_pin_valid = true;
            g_pin_core_ids.clear();
            g_pin_core_khz.clear();
            for (int i = 0; i < 32; ++i) {
                if (CPU_ISSET(i, &mask)) {
                    g_pin_core_ids.push_back(i);
                    g_pin_core_khz.push_back(l.freqs[i]);
                }
            }
        }
        g_pinned_cores.store(pinned_count, std::memory_order_relaxed);
        if (verbose_log) {
            LOGI("CPU affinity: %d cores [%s] for %d threads (slowest=%ldkHz fastest=%ldkHz) rc=%d",
                 pinned_count, core_list.c_str(), threads, l.min_freq, l.max_freq, rc);
        }
    }
}

// Applies the app's performance settings to the engine before it starts.
static void apply_engine_settings() {
    CpuLayout l = read_cpu_layout();
    const int threads = resolved_thread_count(l);
    char buf[16];
    snprintf(buf, sizeof(buf), "%d", threads);
    setenv("QT_NUM_THREADS", buf, 1);
    g_threads_in_use.store(threads, std::memory_order_relaxed);
    // The KleidiAI kernels read this once, the first time the CPU backend starts in this process.
    if (g_sme_mode.load(std::memory_order_relaxed) == 0) {
        setenv("GGML_KLEIDIAI_SME", "0", 1);
    } else {
        unsetenv("GGML_KLEIDIAI_SME");
    }
}

// "2x4.47 + 6x3.53 GHz"
static std::string describe_cpu_layout(const CpuLayout & l) {
    std::string out;
    long seen[32] = {};
    int n_seen = 0;
    for (int pass = 0; pass < 32; ++pass) {
        long best = 0;
        for (int i = 0; i < 32; ++i) {
            if (l.freqs[i] <= 0) continue;
            bool done = false;
            for (int k = 0; k < n_seen; ++k) if (seen[k] == l.freqs[i]) done = true;
            if (!done && l.freqs[i] > best) best = l.freqs[i];
        }
        if (best == 0) break;
        seen[n_seen++] = best;
        int count = 0;
        for (int i = 0; i < 32; ++i) if (l.freqs[i] == best) count++;
        char part[48];
        snprintf(part, sizeof(part), "%s%dx%.2f", out.empty() ? "" : " + ", count, best / 1000000.0);
        out += part;
    }
    return out.empty() ? "unknown" : out + " GHz";
}

// English fork: where the time of the last line went, as the engine itself reports it at the end of
// each line ("[Perf] TalkerDecode 4100.0 ms (48 frames, 85.42 ms/frame)" and so on). Kept for the
// app's speed log.
static std::mutex g_perf_mutex;
static std::string g_perf_lines;

static void android_log_bridge(enum qt_log_level level, const char * msg, void * /*user_data*/) {
    if (msg && strncmp(msg, "[Perf] ", 7) == 0) {
        std::lock_guard<std::mutex> lock(g_perf_mutex);
        if (strncmp(msg + 7, "PromptBuild", 11) == 0) g_perf_lines.clear();
        if (g_perf_lines.size() < 900) {
            if (!g_perf_lines.empty()) g_perf_lines += "; ";
            g_perf_lines += (msg + 7);
        }
    }
    if (level >= QT_LOG_ERROR) {
        LOGE("%s", msg);
    } else if (level >= QT_LOG_INFO) {
        LOGI("%s", msg);
    }
}

struct StreamBridgeCtx {
    JavaVM * jvm = nullptr;
    jobject callback_global = nullptr;
    jmethodID on_chunk_mid = nullptr;
    std::atomic<bool> * cancel_flag = nullptr;
    std::chrono::steady_clock::time_point start_tp;
    int64_t first_chunk_ms = -1;
    int64_t total_samples = 0;
    int chunk_count = 0;
    // for the speed log: time spent handing sound to the app (waiting there is not work), how fast
    // the cores were clocked each time sound came out, and the fewest cores the worker was allowed
    double handing_over_s = 0.0;
    double speed_sum = 0.0;
    int speed_n = 0;
    int allowed_min = 999;
};

static bool cancel_bridge(void * user_data) {
    auto * flag = static_cast<std::atomic<bool> *>(user_data);
    return flag != nullptr && flag->load(std::memory_order_relaxed);
}

static bool chunk_bridge(const float * samples, int n_samples, void * user_data) {
    auto * ctx = static_cast<StreamBridgeCtx *>(user_data);
    if (!ctx || !ctx->jvm || !ctx->callback_global || !ctx->on_chunk_mid) return false;
    if (ctx->cancel_flag && ctx->cancel_flag->load(std::memory_order_relaxed)) return false;
    if (n_samples <= 0) return true;

    if (ctx->first_chunk_ms < 0) {
        auto now = std::chrono::steady_clock::now();
        ctx->first_chunk_ms = std::chrono::duration_cast<std::chrono::milliseconds>(now - ctx->start_tp).count();
    }
    ctx->total_samples += n_samples;
    ctx->chunk_count++;

    JNIEnv * env = nullptr;
    bool attached = false;
    if (ctx->jvm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (ctx->jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return false;
        }
        attached = true;
    }

    {
        double speed = engine_core_speed_now();
        if (speed >= 0.0) { ctx->speed_sum += speed; ctx->speed_n++; }
        int allowed = cores_allowed_now();
        if (allowed > 0 && allowed < ctx->allowed_min) ctx->allowed_min = allowed;
    }
    jfloatArray arr = env->NewFloatArray(n_samples);
    bool keep_going = false;
    if (arr != nullptr) {
        env->SetFloatArrayRegion(arr, 0, n_samples, samples);
        const double handing_t0 = clock_seconds(CLOCK_MONOTONIC);
        jboolean res = env->CallBooleanMethod(ctx->callback_global, ctx->on_chunk_mid, arr);
        ctx->handing_over_s += clock_seconds(CLOCK_MONOTONIC) - handing_t0;
        keep_going = (res == JNI_TRUE) && !env->ExceptionCheck();
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            keep_going = false;
        }
        env->DeleteLocalRef(arr);
    }

    if (attached) {
        ctx->jvm->DetachCurrentThread();
    }
    return keep_going;
}

static bool read_binary_floats(const std::string & path, std::vector<float> & out) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return false;
    std::streamsize sz = ifs.tellg();
    if (sz <= 0 || (sz % sizeof(float)) != 0) return false;
    ifs.seekg(0, std::ios::beg);
    out.resize(static_cast<size_t>(sz) / sizeof(float));
    return static_cast<bool>(ifs.read(reinterpret_cast<char *>(out.data()), sz));
}

static bool read_binary_int32s(const std::string & path, std::vector<int32_t> & out) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return false;
    std::streamsize sz = ifs.tellg();
    if (sz <= 0 || (sz % sizeof(int32_t)) != 0) return false;
    ifs.seekg(0, std::ios::beg);
    out.resize(static_cast<size_t>(sz) / sizeof(int32_t));
    return static_cast<bool>(ifs.read(reinterpret_cast<char *>(out.data()), sz));
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeInit(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jTalkerPath,
    jstring jCodecPath,
    jfloat codecChunkSec
) {
    setpriority(PRIO_PROCESS, 0, -10);
    apply_engine_settings();
    pin_to_performance_cores(true);
    qt_log_set(android_log_bridge, nullptr);

    const char * talker_c = env->GetStringUTFChars(jTalkerPath, nullptr);
    const char * codec_c = env->GetStringUTFChars(jCodecPath, nullptr);

    qt_init_params params;
    qt_init_default_params(&params);
    params.talker_path = talker_c;
    params.codec_path = codec_c;
    params.use_fa = false;
    params.max_batch = 1;
    params.codec_chunk_sec = codecChunkSec > 0.5f ? codecChunkSec : 8.0f;
    params.device = "CPU";

    LOGI("Initializing qwentts.cpp (%s) backend=CPU neon=%d fp16=%d dotprod=%d i8mm=%d talker=%s codec=%s chunk=%.1fs",
         qt_version(),
         ggml_cpu_has_neon(),
         ggml_cpu_has_fp16_va(),
         ggml_cpu_has_dotprod(),
         ggml_cpu_has_matmul_int8(),
         talker_c, codec_c, params.codec_chunk_sec);
    auto init_t0 = std::chrono::steady_clock::now();
    const std::set<int> threads_before = threads_of_this_process();
    qt_context * ctx = qt_init(&params);
    {
        // the threads that appeared while the engine started are its own: its worker and the team
        // that worker keeps for the maths
        std::lock_guard<std::mutex> lock(g_pin_mutex);
        g_engine_tids.clear();
        for (int tid : threads_of_this_process()) {
            if (threads_before.count(tid) == 0) g_engine_tids.push_back(tid);
        }
        LOGI("Engine threads kept: %zu", g_engine_tids.size());
    }
    auto init_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - init_t0).count();
    LOGI("qt_init finished in %lld ms (ok=%d)", static_cast<long long>(init_ms), ctx != nullptr ? 1 : 0);

    env->ReleaseStringUTFChars(jTalkerPath, talker_c);
    env->ReleaseStringUTFChars(jCodecPath, codec_c);

    if (!ctx) {
        LOGE("qt_init failed: %s", qt_last_error());
        return 0L;
    }

    auto * holder = new EngineHolder();
    holder->ctx = ctx;
    return reinterpret_cast<jlong>(holder);
}

JNIEXPORT jboolean JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeExtractVoiceRefToFiles(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong handle,
    jfloatArray jRefAudio24k,
    jstring jOutSpkPath,
    jstring jOutCodesPath
) {
    auto * holder = reinterpret_cast<EngineHolder *>(handle);
    if (!holder || !holder->ctx || !jRefAudio24k) return JNI_FALSE;

    jsize n = env->GetArrayLength(jRefAudio24k);
    jfloat * samples = env->GetFloatArrayElements(jRefAudio24k, nullptr);
    if (!samples) return JNI_FALSE;

    qt_voice_ref ref = {};
    qt_status st = qt_extract_voice_ref(holder->ctx, samples, static_cast<int>(n), &ref);
    env->ReleaseFloatArrayElements(jRefAudio24k, samples, JNI_ABORT);

    if (st != QT_STATUS_OK) {
        LOGE("qt_extract_voice_ref failed (%d): %s", static_cast<int>(st), qt_last_error());
        return JNI_FALSE;
    }

    const char * spk_path = env->GetStringUTFChars(jOutSpkPath, nullptr);
    const char * codes_path = env->GetStringUTFChars(jOutCodesPath, nullptr);

    bool ok = true;
    {
        std::ofstream ofs(spk_path, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open() || !ref.ref_spk_emb || ref.ref_spk_dim <= 0) {
            ok = false;
        } else {
            ofs.write(reinterpret_cast<const char *>(ref.ref_spk_emb),
                      static_cast<std::streamsize>(ref.ref_spk_dim) * sizeof(float));
        }
    }
    if (ok && ref.ref_codes && ref.ref_T > 0 && ref.num_codebooks > 0) {
        std::ofstream ofs(codes_path, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open()) {
            ok = false;
        } else {
            int64_t total = static_cast<int64_t>(ref.num_codebooks) * ref.ref_T;
            ofs.write(reinterpret_cast<const char *>(ref.ref_codes),
                      static_cast<std::streamsize>(total) * sizeof(int32_t));
        }
    }

    env->ReleaseStringUTFChars(jOutSpkPath, spk_path);
    env->ReleaseStringUTFChars(jOutCodesPath, codes_path);
    qt_voice_ref_free(&ref);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeSynthesizeStream(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong handle,
    jstring jText,
    jstring jLang,
    jstring jSpkEmbPath,
    jstring jRefCodesPath,
    jstring jRefText,
    jfloatArray jFallbackAudio24k,
    jint maxTokens,
    jfloat repPenalty,
    jobject jChunkCallback
) {
    auto * holder = reinterpret_cast<EngineHolder *>(handle);
    if (!holder || !holder->ctx || !jText || !jChunkCallback) {
        return QT_STATUS_INVALID_PARAMS;
    }
    holder->cancel_flag.store(false, std::memory_order_relaxed);
    pin_to_performance_cores(false);

    const char * text_c = env->GetStringUTFChars(jText, nullptr);
    const char * lang_c = jLang ? env->GetStringUTFChars(jLang, nullptr) : nullptr;
    const char * ref_text_c = jRefText ? env->GetStringUTFChars(jRefText, nullptr) : nullptr;

    std::vector<float> spk_emb;
    std::vector<int32_t> ref_codes;
    bool has_preencoded_spk = false;
    bool has_preencoded_codes = false;

    if (jSpkEmbPath) {
        const char * p = env->GetStringUTFChars(jSpkEmbPath, nullptr);
        if (p && p[0] != '\0') has_preencoded_spk = read_binary_floats(p, spk_emb);
        env->ReleaseStringUTFChars(jSpkEmbPath, p);
    }
    if (jRefCodesPath) {
        const char * p = env->GetStringUTFChars(jRefCodesPath, nullptr);
        if (p && p[0] != '\0') has_preencoded_codes = read_binary_int32s(p, ref_codes);
        env->ReleaseStringUTFChars(jRefCodesPath, p);
    }

    jfloat * raw_audio_ptr = nullptr;
    jsize raw_audio_len = 0;
    if (!has_preencoded_spk && jFallbackAudio24k) {
        raw_audio_len = env->GetArrayLength(jFallbackAudio24k);
        raw_audio_ptr = env->GetFloatArrayElements(jFallbackAudio24k, nullptr);
    }

    qt_tts_params p;
    qt_tts_default_params(&p);
    p.text = text_c;
    p.lang = (lang_c && lang_c[0] != '\0') ? lang_c : "auto";
    p.max_new_tokens = maxTokens > 24 ? maxTokens : 240;
    // English fork: a line cannot end before its shortest believable length (see min-frames.h):
    // one word lines used to come back as a single frame of sound
    p.min_new_tokens = qt_min_frames_for_text(text_c);
    if (p.min_new_tokens >= p.max_new_tokens) p.min_new_tokens = p.max_new_tokens - 1;
    p.repetition_penalty = repPenalty > 1.0f ? repPenalty : 1.35f;
    // English fork: how freely the voice is sampled, set from the app's expression setting.
    // Nothing set, or a value outside what makes sense, leaves the model's own.
    {
        const float t = g_temperature.load(std::memory_order_relaxed);
        if (t >= 0.2f && t <= 1.5f) {
            p.temperature = t;
        }
    }

    if (has_preencoded_spk) {
        p.ref_spk_emb = spk_emb.data();
        p.ref_spk_dim = static_cast<int>(spk_emb.size());
        int K = qt_num_codebooks(holder->ctx);
        if (has_preencoded_codes && K > 0 && (ref_codes.size() % static_cast<size_t>(K)) == 0 &&
            ref_text_c && ref_text_c[0] != '\0') {
            p.ref_codes = ref_codes.data();
            p.ref_T = static_cast<int>(ref_codes.size() / static_cast<size_t>(K));
            p.ref_text = ref_text_c;
        }
    } else if (raw_audio_ptr && raw_audio_len > 0) {
        p.ref_audio_24k = raw_audio_ptr;
        p.ref_n_samples = static_cast<int>(raw_audio_len);
        if (ref_text_c && ref_text_c[0] != '\0') {
            p.ref_text = ref_text_c;
        }
    }

    JavaVM * jvm = nullptr;
    env->GetJavaVM(&jvm);
    jclass cbCls = env->GetObjectClass(jChunkCallback);
    jmethodID mid = env->GetMethodID(cbCls, "onAudioChunk", "([F)Z");
    jobject globalCb = env->NewGlobalRef(jChunkCallback);

    StreamBridgeCtx stream_ctx;
    stream_ctx.jvm = jvm;
    stream_ctx.callback_global = globalCb;
    stream_ctx.on_chunk_mid = mid;
    stream_ctx.cancel_flag = &holder->cancel_flag;
    stream_ctx.start_tp = std::chrono::steady_clock::now();

    p.on_chunk = chunk_bridge;
    p.on_chunk_user_data = &stream_ctx;
    p.cancel = cancel_bridge;
    p.cancel_user_data = &holder->cancel_flag;

    const size_t text_bytes = text_c ? strlen(text_c) : 0;
    qt_audio out = {};
    retie_engine_threads();
    const std::string group_before = process_group_now();
    struct rusage usage_before = {};
    getrusage(RUSAGE_SELF, &usage_before);
    const double cpu_before = clock_seconds(CLOCK_PROCESS_CPUTIME_ID);
    const double wall_before = clock_seconds(CLOCK_MONOTONIC);
    {
        double speed = engine_core_speed_now();
        if (speed >= 0.0) { stream_ctx.speed_sum += speed; stream_ctx.speed_n++; }
    }
    qt_status st = qt_synthesize(holder->ctx, &p, &out);
    qt_audio_free(&out);
    {
        // English fork: how the phone treated the engine while this line was made, for the speed log
        const double working_s = clock_seconds(CLOCK_MONOTONIC) - wall_before - stream_ctx.handing_over_s;
        const double cpu_s = clock_seconds(CLOCK_PROCESS_CPUTIME_ID) - cpu_before;
        struct rusage usage_after = {};
        getrusage(RUSAGE_SELF, &usage_after);
        const long pushed = usage_after.ru_nivcsw - usage_before.ru_nivcsw;
        const std::string group_after = process_group_now();
        CpuLayout layout = read_cpu_layout();
        char line[256];
        snprintf(line, sizeof(line),
                 "Load cores=%.2f threads=%d speed=%d pushed=%.0f group=%s allowed=%d",
                 working_s > 0.05 ? cpu_s / working_s : 0.0,
                 resolved_thread_count(layout),
                 stream_ctx.speed_n > 0 ? static_cast<int>(100.0 * stream_ctx.speed_sum / stream_ctx.speed_n + 0.5) : -1,
                 working_s > 0.05 ? static_cast<double>(pushed) / working_s : 0.0,
                 group_before == group_after ? group_after.c_str() : (group_before + ">" + group_after).c_str(),
                 stream_ctx.allowed_min == 999 ? -1 : stream_ctx.allowed_min);
        std::lock_guard<std::mutex> lock(g_perf_mutex);
        if (!g_perf_lines.empty()) g_perf_lines += "; ";
        g_perf_lines += line;
    }

    auto total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - stream_ctx.start_tp).count();
    double audio_sec = static_cast<double>(stream_ctx.total_samples) / 24000.0;
    double rtf = audio_sec > 0.01 ? (static_cast<double>(total_ms) / 1000.0) / audio_sec : 0.0;
    LOGI("[Perf] st=%d text_bytes=%zu chunks=%d audio=%.2fs first_chunk=%lldms total=%lldms RTF=%.2f",
         static_cast<int>(st), text_bytes, stream_ctx.chunk_count, audio_sec,
         static_cast<long long>(stream_ctx.first_chunk_ms), static_cast<long long>(total_ms), rtf);

    env->DeleteGlobalRef(globalCb);
    if (raw_audio_ptr) {
        env->ReleaseFloatArrayElements(jFallbackAudio24k, raw_audio_ptr, JNI_ABORT);
    }
    if (ref_text_c) env->ReleaseStringUTFChars(jRefText, ref_text_c);
    if (lang_c) env->ReleaseStringUTFChars(jLang, lang_c);
    env->ReleaseStringUTFChars(jText, text_c);

    if (st != QT_STATUS_OK && st != QT_STATUS_CANCELLED) {
        LOGE("qt_synthesize failed (%d): %s", static_cast<int>(st), qt_last_error());
    }
    return static_cast<jint>(st);
}

JNIEXPORT void JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeSetTemperature(JNIEnv * /*env*/, jobject /*thiz*/, jfloat temperature) {
    g_temperature.store(temperature, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeLastPerf(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_perf_mutex);
    return env->NewStringUTF(g_perf_lines.c_str());
}

JNIEXPORT void JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeCancel(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * holder = reinterpret_cast<EngineHolder *>(handle);
    if (holder) {
        holder->cancel_flag.store(true, std::memory_order_relaxed);
    }
}

JNIEXPORT void JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeFree(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto * holder = reinterpret_cast<EngineHolder *>(handle);
    if (holder) {
        if (holder->ctx) {
            qt_free(holder->ctx);
            holder->ctx = nullptr;
        }
        delete holder;
    }
}

JNIEXPORT jstring JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeLastError(JNIEnv * env, jobject /*thiz*/) {
    const char * err = qt_last_error();
    return env->NewStringUTF(err ? err : "");
}

JNIEXPORT void JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativePinPerfCores(JNIEnv * /*env*/, jobject /*thiz*/) {
    setpriority(PRIO_PROCESS, 0, -10);
    pin_to_performance_cores(true);
}

JNIEXPORT void JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeConfigure(JNIEnv * /*env*/, jobject /*thiz*/, jint threads, jint smeMode) {
    g_thread_override.store(threads > 0 && threads <= 32 ? threads : 0, std::memory_order_relaxed);
    g_sme_mode.store(smeMode == 0 ? 0 : 1, std::memory_order_relaxed);
    apply_engine_settings();
}

JNIEXPORT jstring JNICALL
Java_com_voiceread_tts_QwenTtsBridge_nativeEngineInfo(JNIEnv * env, jobject /*thiz*/) {
    CpuLayout l = read_cpu_layout();
    const int threads = g_threads_in_use.load(std::memory_order_relaxed) > 0
        ? g_threads_in_use.load(std::memory_order_relaxed)
        : resolved_thread_count(l);
    char buf[320];
    snprintf(buf, sizeof(buf),
             "CPU %s | engine threads %d (%s) on %d cores | i8mm %d, dotprod %d, SME %s",
             describe_cpu_layout(l).c_str(),
             threads,
             g_thread_override.load(std::memory_order_relaxed) > 0 ? "manual" : "auto",
             g_pinned_cores.load(std::memory_order_relaxed) > 0 ? g_pinned_cores.load(std::memory_order_relaxed) : l.valid,
             ggml_cpu_has_matmul_int8(),
             ggml_cpu_has_dotprod(),
             !ggml_cpu_has_sme() ? "not present" : (g_sme_mode.load(std::memory_order_relaxed) == 0 ? "present, off" : "present, auto"));
    return env->NewStringUTF(buf);
}

} // extern "C"
