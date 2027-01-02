#pragma once
// backend.h: GGML backend initialization
//
// All modules use the same pattern: load all backends, take the device
// the caller names or the best available one, keep CPU as fallback. Each backend_init call returns a fresh backend
// pair with its own device context and memory pool, so independent
// qt_contexts never share allocator state and can run concurrently.
// Sharing within one pipeline (talker, predictor, codec) is done by
// passing the same BackendPair to each module.

#include "ggml-backend.h"
#include "qt-error.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct BackendPair {
    ggml_backend_t backend;
    ggml_backend_t cpu_backend;
    bool           has_gpu;
};

// Physical core count heuristic (logical / 2 for HT/SMT).
// Used for GGML CPU thread count: GEMM shares SIMD units across hyperthreads,
// so one thread per physical core is optimal.
static int backend_cpu_n_threads(void) {
    int hc = (int) std::thread::hardware_concurrency();
    // Explicit override (set by the Android app from its performance settings).
    if (const char * env = getenv("QT_NUM_THREADS")) {
        int n = atoi(env);
        if (n >= 1 && n <= 32) return n;
    }
#ifdef __ANDROID__
    // 动态识别非小核性能集群（例如骁龙 8 Gen 3 为 1×X4 + 5×A720 = 6 核，避开 2 颗 A520 小核）
    int  perf_cores = 0;
    long min_freq   = 0;
    long max_freq   = 0;
    long freqs[32]  = {};
    int  max_scan   = hc > 0 && hc <= 32 ? hc : 8;
    int  valid      = 0;
    for (int i = 0; i < max_scan; ++i) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE * f = fopen(path, "r");
        if (!f) continue;
        long khz = 0;
        if (fscanf(f, "%ld", &khz) == 1 && khz > 0) {
            freqs[i] = khz;
            if (min_freq == 0 || khz < min_freq) min_freq = khz;
            if (khz > max_freq) max_freq = khz;
            valid++;
        }
        fclose(f);
    }
    if (valid >= 4 && max_freq > min_freq) {
        // A core is a performance core when it is not in the slowest cluster, or when even the
        // slowest cluster is fast (>= 2.8 GHz). Chips with no little cores, such as Snapdragon
        // 8 Elite (2 x 4.47 GHz + 6 x 3.53 GHz), otherwise ran on 2 of their 8 cores.
        for (int i = 0; i < max_scan; ++i) {
            if (freqs[i] > min_freq || freqs[i] >= 2800000L) perf_cores++;
        }
        if (perf_cores >= 2) {
            return perf_cores > 6 ? 6 : perf_cores;
        }
    }
    if (hc >= 8) return 6;
    if (hc >= 6) return 4;
    return hc > 0 ? hc : 4;
#else
    int n = hc / 2;
    return n > 0 ? n : 1;
#endif
}

// English fork: one team of worker threads for the life of the backend.
//
// Left alone, ggml starts a fresh set of worker threads for every graph it computes and ends them
// when the graph is done. This engine computes at least two graphs for every 80 ms of speech (the
// talker step and the code predictor frame) and one more for each piece of sound it decodes, so
// that is a dozen or more teams made and ended every second. On a phone each new thread also
// starts with no history, and the system decides where to run a thread and how fast to clock its
// core from that history. A team that is kept is started once, stays on the fast cores, and is
// found still awake when the next graph arrives a millisecond later.
//
// Every graph on a handle is computed by its one worker thread (see qwen.cpp), so two graphs are
// never given to the team at once. QT_THREADPOOL=0 turns this off.
struct QtKeptWorkers {
    ggml_backend_t    backend;
    ggml_threadpool_t pool;
    void (*free_fn)(ggml_threadpool_t);
};

inline std::vector<QtKeptWorkers> & qt_kept_workers(void) {
    static std::vector<QtKeptWorkers> kept;
    return kept;
}

inline std::mutex & qt_kept_workers_mutex(void) {
    static std::mutex mutex;
    return mutex;
}

static void cpu_backend_keep_workers(ggml_backend_t cpu, ggml_backend_reg_t reg, int n_threads) {
    if (n_threads < 2) {
        return;
    }
    if (const char * env = getenv("QT_THREADPOOL")) {
        if (atoi(env) == 0) {
            return;
        }
    }
    typedef ggml_threadpool_t (*new_fn_t)(struct ggml_threadpool_params *);
    typedef void (*free_fn_t)(ggml_threadpool_t);
    typedef void (*set_fn_t)(ggml_backend_t, ggml_threadpool_t);
    auto new_fn  = (new_fn_t) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new");
    auto free_fn = (free_fn_t) ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free");
    auto set_fn  = (set_fn_t) ggml_backend_reg_get_proc_address(reg, "ggml_backend_cpu_set_threadpool");
    if (!new_fn || !free_fn || !set_fn) {
        return;
    }
    struct ggml_threadpool_params params = ggml_threadpool_params_default(n_threads);
    ggml_threadpool_t             pool   = new_fn(&params);
    if (!pool) {
        return;
    }
    set_fn(cpu, pool);
    std::lock_guard<std::mutex> lock(qt_kept_workers_mutex());
    qt_kept_workers().push_back(QtKeptWorkers{ cpu, pool, free_fn });
    qt_log(QT_LOG_INFO, "[Load] CPU worker threads are kept between graphs (%d)", n_threads);
}

// Ends the kept team of a backend. Call it after the backend itself is freed, so that nothing can
// still be computing on the team.
static void cpu_backend_end_workers(ggml_backend_t cpu) {
    QtKeptWorkers found = {};
    {
        std::lock_guard<std::mutex> lock(qt_kept_workers_mutex());
        auto &                      kept = qt_kept_workers();
        for (size_t i = 0; i < kept.size(); i++) {
            if (kept[i].backend == cpu) {
                found = kept[i];
                kept.erase(kept.begin() + (long) i);
                break;
            }
        }
    }
    if (found.pool && found.free_fn) {
        found.free_fn(found.pool);
    }
}

// Standalone CPU backend via Registry API (DL-safe, no ggml-cpu.h needed).
// Sets thread count via proc address since ggml_backend_cpu_device_init_backend
// ignores its params string and always defaults to GGML_DEFAULT_N_THREADS (4).
// Returns NULL on failure.
static ggml_backend_t cpu_backend_new(int n_threads) {
    ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    ggml_backend_t     cpu     = NULL;
    if (cpu_dev) {
        cpu = ggml_backend_dev_init(cpu_dev, NULL);
    }
    if (!cpu) {
        cpu = ggml_backend_init_by_type(GGML_BACKEND_DEVICE_TYPE_CPU, NULL);
    }
    if (!cpu) {
        return NULL;
    }

    ggml_backend_dev_t dev = ggml_backend_get_device(cpu);
    ggml_backend_reg_t reg = dev ? ggml_backend_dev_backend_reg(dev) : NULL;
    if (reg) {
        auto set_fn =
            (ggml_backend_set_n_threads_t) ggml_backend_reg_get_proc_address(reg, "ggml_backend_set_n_threads");
        if (set_fn) {
            set_fn(cpu, n_threads);
        }
        cpu_backend_keep_workers(cpu, reg, n_threads);
    }
    return cpu;
}

// Collapse exact consecutive duplicate ggml log lines and report the total
// count when the run ends (tames the CUDA graph capture "reused" flood).
static void qt_ggml_log(enum ggml_log_level level, const char * text, void * user_data) {
    (void) user_data;
    // ggml may hand a line over in pieces: the pieces gather until the line
    // ends, and each whole line goes out once through qt_log, tagged, with a
    // run of identical lines collapsed into a count.
    static std::mutex  mutex;
    static std::string pending;
    static std::string last;
    static int         count = 0;

    std::lock_guard<std::mutex> lock(mutex);
    pending += text;
    size_t end;
    while ((end = pending.find('\n')) != std::string::npos) {
        const std::string line = pending.substr(0, end);
        pending.erase(0, end + 1);
        if (count > 0 && line == last) {
            count++;
            continue;
        }
        if (count > 1) {
            qt_log(QT_LOG_INFO, "[Dedup] Previous line repeated %d times total", count);
        }
        qt_log(level == GGML_LOG_LEVEL_ERROR ? QT_LOG_ERROR :
               level == GGML_LOG_LEVEL_WARN  ? QT_LOG_WARN :
                                               QT_LOG_INFO,
               "[GGML] %s", line.c_str());
        last  = line;
        count = 1;
    }
}

// Install the log callback and load every backend. Magic static: it
// happens exactly once, safe under concurrent qt_init calls.
static void backend_load(void) {
    static const bool loaded = [] {
        ggml_log_set(qt_ggml_log, nullptr);
        ggml_backend_load_all();
        return true;
    }();
    (void) loaded;
}

// True when name matches a device (CUDA0, Vulkan0, MTL0, CPU...), the
// check of a --device argument. Otherwise logs the available devices on
// one self-contained line and returns false.
static bool backend_check_device(const char * name) {
    backend_load();
    if (ggml_backend_dev_by_name(name)) {
        return true;
    }
    std::string msg = "--device ";
    msg += name;
    msg += " not found. Available:";
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        msg += ' ';
        msg += ggml_backend_dev_name(ggml_backend_dev_get(i));
    }
    qt_log(QT_LOG_ERROR, "%s", msg.c_str());
    return false;
}

// Initialize backends: the device named by device, or the best available
// one (CUDA, Metal, Vulkan...) when device is NULL, keep CPU as fallback.
// label: log prefix, e.g. "DiT", "VAE", "LM"
// Each call returns a fresh backend pair with its own memory pool.
// Returns a BackendPair with .backend == NULL when initialisation fails;
// the caller must check this before passing it to any pipeline_*_load.
static BackendPair backend_init(const char * label, const char * device) {
    backend_load();

    BackendPair bp = {};
    bp.backend     = device ? ggml_backend_init_by_name(device, nullptr) : ggml_backend_init_best();
    if (!bp.backend) {
        if (device) {
            qt_log(QT_LOG_ERROR, "[Load] device %s not available", device);
        } else {
            qt_log(QT_LOG_ERROR, "[Load] no backend available");
        }
        return BackendPair{};
    }
    bool best_is_cpu = (strcmp(ggml_backend_name(bp.backend), "CPU") == 0);
    int  n_threads   = backend_cpu_n_threads();
    if (best_is_cpu) {
        ggml_backend_free(bp.backend);
        bp.backend     = cpu_backend_new(n_threads);
        bp.cpu_backend = bp.backend;
    } else {
        bp.cpu_backend = cpu_backend_new(n_threads);
    }
    if (!bp.cpu_backend) {
        qt_log(QT_LOG_ERROR, "[Load] failed to init CPU backend");
        if (bp.backend && bp.backend != bp.cpu_backend) {
            ggml_backend_free(bp.backend);
        }
        return BackendPair{};
    }
    bp.has_gpu = !best_is_cpu;
    qt_log(QT_LOG_INFO, "[Load] %s backend: %s (CPU threads: %d)", label, ggml_backend_name(bp.backend), n_threads);
    return bp;
}

// Free a backend pair returned by backend_init.
static void backend_release(ggml_backend_t backend, ggml_backend_t cpu_backend) {
    if (backend && backend != cpu_backend) {
        ggml_backend_free(backend);
    }
    if (cpu_backend) {
        ggml_backend_free(cpu_backend);
        cpu_backend_end_workers(cpu_backend);
    }
}

// Create a scheduler from a backend pair.
// max_nodes: graph size hint (4096 for small models, 8192 for large)
// When a GPU is present, use its host buffer type for the CPU backend.
// Pinned memory lets the scheduler keep more ops on GPU instead of
// falling back to CPU with plain malloc.
static ggml_backend_sched_t backend_sched_new(BackendPair bp, int max_nodes) {
    ggml_backend_t             backends[2] = { bp.backend, bp.cpu_backend };
    ggml_backend_buffer_type_t bufts[2]    = { NULL, NULL };
    int                        n           = (bp.backend == bp.cpu_backend) ? 1 : 2;

    bufts[0] = ggml_backend_get_default_buffer_type(bp.backend);
    if (n == 2) {
        ggml_backend_dev_t         gpu_dev   = ggml_backend_get_device(bp.backend);
        ggml_backend_buffer_type_t host_buft = gpu_dev ? ggml_backend_dev_host_buffer_type(gpu_dev) : NULL;
        bufts[1] = host_buft ? host_buft : ggml_backend_get_default_buffer_type(bp.cpu_backend);
    }

    ggml_backend_sched_t sched = ggml_backend_sched_new(backends, bufts, n, max_nodes, false, true);
    if (!sched) {
        qt_log(QT_LOG_ERROR, "[Load] failed to create scheduler");
        return nullptr;
    }
    return sched;
}
