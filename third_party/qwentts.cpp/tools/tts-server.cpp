// tts-server.cpp: OpenAI-compatible HTTP server backed by the qwentts
// ABI. Loads a talker + codec once, GPU resident, and serves synthesis over
// POST /v1/audio/speech. The shared core lives in src/tts-server.h ; this
// file only wires the qt_* ABI into the generic adapter.

#include "min-frames.h"
#include "tts-server.h"

#include "backend.h"
#include "qwen.h"
#include "rvq-file.h"
#include "version.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>

// Packed .rvq code width, fixed by the Qwen3-TTS 12 Hz codec (2048
// entries per codebook).
static const int RVQ_CODE_BITS = 11;

// One registered cloned voice: the extraction latents in the ABI
// ownership contract (malloc-owned, released by qt_voice_ref_free) plus
// the reference transcript that enables ICL clone mode when present.
struct voice_entry {
    struct qt_voice_ref ref;
    std::string         ref_text;
};

// Registered voices, name keyed. Every access happens under
// g_voices_mutex; the backend side of a registration runs on the
// library compute worker (qt_extract_voice_ref blocks until it lands
// between two engine frames), and the synthesize lookup copies the
// latents out so a concurrent replace or delete never frees buffers a
// running synthesis still reads.
static std::mutex                                   g_voices_mutex;
static std::unordered_map<std::string, voice_entry> g_voices;

// Model id a request sends to create a voice from a text description. It is
// served by the voice_design talker given with --design-model, which is loaded
// for the one request and released again so it costs no memory in between.
static const char * const DESIGN_MODEL_ID = "voice-design";
// Listed when a language model server on this machine answers chat requests
// passed on by POST /v1/chat/completions (see --director-port).
static const char * const DIRECTOR_MODEL_ID = "director";
static std::mutex         g_design_mutex;

// Sampling overrides ride straight into the ABI, each field driving its own
// stack. A temperature of zero selects greedy decoding on that stack.
static void apply_sampling(const tts_request & req, struct qt_tts_params & p) {
    p.seed = req.seed;
    if (req.max_new_tokens != -1) {
        p.max_new_tokens = req.max_new_tokens;
    }
    // a line cannot end before its shortest believable length (min-frames.h), unless the request says otherwise
    p.min_new_tokens = req.min_new_tokens >= 0 ? req.min_new_tokens : qt_min_frames_for_text(req.input.c_str());
    if (p.min_new_tokens >= p.max_new_tokens) {
        p.min_new_tokens = p.max_new_tokens - 1;
    }
    if (req.top_k != -1) {
        p.top_k = req.top_k;
    }
    if (!std::isnan(req.temperature)) {
        p.temperature = req.temperature;
    }
    if (!std::isnan(req.top_p)) {
        p.top_p = req.top_p;
    }
    if (req.subtalker_top_k != -1) {
        p.subtalker_top_k = req.subtalker_top_k;
    }
    if (!std::isnan(req.subtalker_temperature)) {
        p.subtalker_temperature = req.subtalker_temperature;
    }
    if (!std::isnan(req.subtalker_top_p)) {
        p.subtalker_top_p = req.subtalker_top_p;
    }
    if (!std::isnan(req.repetition_penalty)) {
        p.repetition_penalty = req.repetition_penalty;
    }
}

// Run one synthesis on q and push the audio to sink: streamed frame by frame
// for pcm, in one piece for wav.
static int run_synthesis(struct qt_context *    q,
                         struct qt_tts_params & p,
                         const tts_request &    req,
                         const tts_sink &       sink,
                         std::string &          err) {
    // Trampoline : the C ABI on_chunk forwards to the C++ sink.
    const tts_sink * sink_ptr = &sink;
    if (req.format == "pcm") {
        p.on_chunk = [](const float * s, int ns, void * u) -> bool {
            return (*static_cast<const tts_sink *>(u))(s, ns);
        };
        p.on_chunk_user_data = (void *) sink_ptr;
    }

    struct qt_audio out = {};
    enum qt_status  rc  = qt_synthesize(q, &p, &out);
    if (rc == QT_STATUS_OK && p.on_chunk == NULL && out.n_samples > 0) {
        sink(out.samples, out.n_samples);
    }
    qt_audio_free(&out);
    if (rc != QT_STATUS_OK) {
        err = qt_last_error();
        return (int) rc;
    }
    return 0;
}

static void print_usage(const char * prog) {
    fprintf(stderr, "qwentts.cpp %s\n\n", QWEN_VERSION);
    fprintf(stderr,
            "Usage: %s --model <gguf> --codec <gguf> [options]\n\n"
            "Required:\n"
            "  --model <gguf>          Talker LM GGUF (qwen-talker-*.gguf)\n"
            "  --codec <gguf>          Codec GGUF (qwen-tokenizer-*.gguf)\n\n"
            "Optional:\n"
            "  --device <name>         Compute device: CUDA0, Vulkan0, MTL0, CPU...\n"
            "                          (default: best available)\n"
            "  --alias <name>          Report this model id instead of the GGUF file name\n"
            "  --design-model <gguf>   Voice-design talker (qwen-talker-*-voicedesign-*.gguf). Requests with\n"
            "                          \"model\": \"voice-design\" and \"instructions\" describing a voice\n"
            "                          load it for that request only\n"
            "  --design-device <name>  Compute device for the voice-design talker (default: CPU, so it never\n"
            "                          competes with the main model for graphics memory)\n"
            "  --host <ip>             Listen address (default: 127.0.0.1)\n"
            "  --port <n>              Listen port (default: 8080)\n"
            "  --api-key <key>         Require \"Authorization: Bearer <key>\" on every route but /health\n"
            "                          (the TTS_API_KEY environment variable is used when this is absent)\n"
            "  --lan-only              Refuse clients outside loopback, private and link-local addresses\n"
            "  --discovery             Answer \"VOICEREAD-DISCOVER 1\" UDP probes from the local network on the\n"
            "                          listen port, so phones can find this server\n"
            "  --name <label>          Name given to phones that find this server (default: the host name)\n"
            "  --web-root <dir>        Serve the web page in this folder at / (its files need no pairing code;\n"
            "                          the API under /v1/ still does)\n"
            "  --director-port <n>     Pass POST /v1/chat/completions to a language model server (llama-server)\n"
            "                          on 127.0.0.1:<n>; its bearer token, if it wants one, comes from the\n"
            "                          TTS_DIRECTOR_KEY environment variable\n"
            "  --jobs-dir <dir>        Take book jobs (POST /v1/jobs): whole books handed over to be made\n"
            "                          unattended and collected later. Their text and sound are kept in <dir>.\n"
            "  --lang <name>           Language label when a request omits one (default: auto)\n"
            "  --max-batch <n>         Concurrent requests batched on the GPU (default: 1)\n"
            "  --no-fa                 Disable flash attention\n"
            "  --clamp-fp16            Clamp hidden states to FP16 range\n"
            "  --codec-chunk-dur <f>   Codec decode chunk duration in seconds, wav responses (default: 24.0)\n",
            prog);
}

// Trim a path down to its file name for the reported model id.
static std::string basename_of(const char * path) {
    std::string s = path;
    size_t      p = s.find_last_of("/\\");
    return p == std::string::npos ? s : s.substr(p + 1);
}

int main(int argc, char ** argv) {
    const char *  talker_path = NULL;
    const char *  codec_path  = NULL;
    const char *  device      = NULL;
    const char *  design_path   = NULL;
    const char *  design_device = "CPU";
    std::string   model_alias;
    std::string   lang = "auto";
    server_config cfg;
    bool          use_fa          = true;
    bool          clamp_fp16      = false;
    int           max_batch       = 1;
    // Chunk sentinel : qt_init resolves a non positive value to the
    // library default.
    float         codec_chunk_dur = 0.0f;

    for (int i = 1; i < argc; i++) {
        const char * arg = argv[i];
        if (!std::strcmp(arg, "--model") && i + 1 < argc) {
            talker_path = argv[++i];
        } else if (!std::strcmp(arg, "--codec") && i + 1 < argc) {
            codec_path = argv[++i];
        } else if (!std::strcmp(arg, "--device") && i + 1 < argc) {
            device = argv[++i];
        } else if (!std::strcmp(arg, "--alias") && i + 1 < argc) {
            model_alias = argv[++i];
        } else if (!std::strcmp(arg, "--design-model") && i + 1 < argc) {
            design_path = argv[++i];
        } else if (!std::strcmp(arg, "--design-device") && i + 1 < argc) {
            design_device = argv[++i];
        } else if (!std::strcmp(arg, "--host") && i + 1 < argc) {
            cfg.host = argv[++i];
        } else if (!std::strcmp(arg, "--port") && i + 1 < argc) {
            cfg.port = std::atoi(argv[++i]);
        } else if (!std::strcmp(arg, "--api-key") && i + 1 < argc) {
            cfg.api_key = argv[++i];
        } else if (!std::strcmp(arg, "--lan-only")) {
            cfg.lan_only = true;
        } else if (!std::strcmp(arg, "--discovery")) {
            cfg.discovery = true;
        } else if (!std::strcmp(arg, "--name") && i + 1 < argc) {
            cfg.name = argv[++i];
        } else if (!std::strcmp(arg, "--web-root") && i + 1 < argc) {
            cfg.web_root = argv[++i];
        } else if (!std::strcmp(arg, "--director-port") && i + 1 < argc) {
            cfg.director_port = atoi(argv[++i]);
        } else if (!std::strcmp(arg, "--jobs-dir") && i + 1 < argc) {
            cfg.jobs_dir = argv[++i];
        } else if (!std::strcmp(arg, "--lang") && i + 1 < argc) {
            lang = argv[++i];
        } else if (!std::strcmp(arg, "--no-fa")) {
            use_fa = false;
        } else if (!std::strcmp(arg, "--clamp-fp16")) {
            clamp_fp16 = true;
        } else if (!std::strcmp(arg, "--max-batch") && i + 1 < argc) {
            max_batch = std::atoi(argv[++i]);
        } else if (!std::strcmp(arg, "--codec-chunk-dur") && i + 1 < argc) {
            codec_chunk_dur = (float) std::atof(argv[++i]);
        } else {
            print_usage(argv[0]);
            return 1;
        }
    }

    if (!talker_path || !codec_path) {
        print_usage(argv[0]);
        return 1;
    }
    if (cfg.api_key.empty()) {
        const char * env_key = std::getenv("TTS_API_KEY");
        if (env_key && env_key[0]) {
            cfg.api_key = env_key;
        }
    }
    if (device && !backend_check_device(device)) {
        print_usage(argv[0]);
        return 1;
    }
    if (design_path && !backend_check_device(design_device)) {
        print_usage(argv[0]);
        return 1;
    }
    if (design_path) {
        FILE * probe = fopen(design_path, "rb");
        if (!probe) {
            fprintf(stderr, "[Server] FATAL: cannot open the voice-design model %s\n", design_path);
            return 1;
        }
        fclose(probe);
    }

    struct qt_init_params iparams;
    qt_init_default_params(&iparams);
    iparams.talker_path     = talker_path;
    iparams.codec_path      = codec_path;
    iparams.use_fa          = use_fa;
    iparams.clamp_fp16      = clamp_fp16;
    iparams.max_batch       = max_batch;
    iparams.codec_chunk_sec = codec_chunk_dur;
    iparams.device          = device;

    struct qt_context * q = qt_init(&iparams);
    if (!q) {
        fprintf(stderr, "[Server] FATAL: %s\n", qt_last_error());
        return 1;
    }

    tts_backend be;
    be.model_id = model_alias.empty() ? basename_of(talker_path) : model_alias;
    if (design_path) {
        be.extra_model_ids.push_back(DESIGN_MODEL_ID);
        fprintf(stderr, "[Server] voice design available on request (%s, device %s)\n", basename_of(design_path).c_str(),
                design_device);
    }
    if (cfg.director_port > 0) {
        if (cfg.director_port > 65535) {
            fprintf(stderr, "[Server] FATAL: --director-port must be a port number\n");
            return 1;
        }
        be.extra_model_ids.push_back(DIRECTOR_MODEL_ID);
        const char * director_key = std::getenv("TTS_DIRECTOR_KEY");
        if (director_key && *director_key) {
            cfg.director_key = director_key;
        }
    }

    // Voice design: "model": "voice-design" plus "instructions" describing the
    // voice. The voice_design talker is a second, independent context that
    // exists only for the duration of the request; requests are served one at
    // a time. The main model keeps serving in the meantime.
    struct qt_init_params design_params = iparams;
    design_params.talker_path           = design_path;
    design_params.device                = design_device;
    design_params.max_batch             = 1;
    auto design_synthesize = [design_params, design_path, &lang](const tts_request & req, const tts_sink & sink,
                                                                 std::string & err) -> int {
        if (!design_path) {
            err = "this server has no voice-design model (start it with --design-model)";
            return (int) QT_STATUS_MODE_INVALID;
        }
        if (req.instructions.empty()) {
            err = "'instructions' must describe the voice to create";
            return (int) QT_STATUS_INVALID_PARAMS;
        }
        std::lock_guard<std::mutex> lock(g_design_mutex);
        struct qt_context *         dq = qt_init(&design_params);
        if (!dq) {
            err = std::string("cannot load the voice-design model: ") + qt_last_error();
            return (int) QT_STATUS_GENERATE_FAILED;
        }
        const std::string mt = qt_model_type(dq);
        if (mt != "voice_design") {
            qt_free(dq);
            err = "--design-model is not a voice_design talker (it is: " + mt + ")";
            return (int) QT_STATUS_MODE_INVALID;
        }
        struct qt_tts_params p;
        qt_tts_default_params(&p);
        p.text     = req.input.c_str();
        p.lang     = req.lang.empty() ? lang.c_str() : req.lang.c_str();
        p.instruct = req.instructions.c_str();
        apply_sampling(req, p);
        int rc = run_synthesis(dq, p, req, sink, err);
        qt_free(dq);
        fprintf(stderr, "[Server] voice design request finished (status %d)\n", rc);
        return rc;
    };
    int n       = qt_n_speakers(q);
    for (int i = 0; i < n; i++) {
        be.voices.push_back(qt_speaker_name(q, i));
    }

    // Voice registry: POST /v1/audio/voices stores a cloned voice either from a
    // WAV (server side extraction through qt_extract_voice_ref) or from
    // pre-extracted .spk / .rvq payloads. Re-registering a name replaces
    // the previous entry. Only base models synthesize from a voice
    // reference, so both payloads are refused on any other model type.
    be.register_voice = [q](const tts_voice_upload & up, std::string & err) -> bool {
        const std::string mt = qt_model_type(q);
        if (mt != "base") {
            err = "voice registration is only valid for base models (loaded: " + mt + ")";
            return false;
        }

        voice_entry entry;
        entry.ref      = {};
        entry.ref_text = up.ref_text;

        if (!up.wav.empty()) {
            int     T   = 0;
            float * pcm = audio_read_mono_buf((const uint8_t *) up.wav.data(), up.wav.size(), 24000, &T);
            if (!pcm) {
                err = "cannot decode the WAV payload";
                return false;
            }
            enum qt_status rc = qt_extract_voice_ref(q, pcm, T, &entry.ref);
            free(pcm);
            if (rc != QT_STATUS_OK) {
                err = qt_last_error();
                return false;
            }
        } else {
            if (up.spk.size() % sizeof(float) != 0 || up.spk.empty()) {
                err = "'spk_b64' must decode to a positive multiple of 4 bytes";
                return false;
            }
            std::vector<int32_t> codes;
            int                  ref_T = 0;
            const int            K     = qt_num_codebooks(q);
            if (!rvq_read_buf((const uint8_t *) up.rvq.data(), up.rvq.size(), K, RVQ_CODE_BITS, codes, &ref_T)) {
                err = "'rvq_b64' does not decode to a valid packed code stream";
                return false;
            }
            entry.ref.ref_spk_dim = (int) (up.spk.size() / sizeof(float));
            entry.ref.ref_spk_emb = (float *) malloc(up.spk.size());
            std::memcpy(entry.ref.ref_spk_emb, up.spk.data(), up.spk.size());
            entry.ref.ref_T         = ref_T;
            entry.ref.num_codebooks = K;
            entry.ref.ref_codes     = (int32_t *) malloc(codes.size() * sizeof(int32_t));
            std::memcpy(entry.ref.ref_codes, codes.data(), codes.size() * sizeof(int32_t));
        }

        std::lock_guard<std::mutex> lock(g_voices_mutex);
        auto                        it = g_voices.find(up.name);
        if (it != g_voices.end()) {
            qt_voice_ref_free(&it->second.ref);
            g_voices.erase(it);
        }
        fprintf(stderr, "[Server] voice '%s' registered (T=%d, ref_text=%s)\n", up.name.c_str(), entry.ref.ref_T,
                entry.ref_text.empty() ? "no" : "yes");
        g_voices.emplace(up.name, std::move(entry));
        return true;
    };

    be.remove_voice = [](const std::string & name) -> bool {
        std::lock_guard<std::mutex> lock(g_voices_mutex);
        auto                        it = g_voices.find(name);
        if (it == g_voices.end()) {
            return false;
        }
        qt_voice_ref_free(&it->second.ref);
        g_voices.erase(it);
        return true;
    };

    be.registered_voices = []() -> std::vector<std::string> {
        std::lock_guard<std::mutex> lock(g_voices_mutex);
        std::vector<std::string>    names;
        names.reserve(g_voices.size());
        for (const auto & kv : g_voices) {
            names.push_back(kv.first);
        }
        return names;
    };

    // pcm drives the streaming pipeline : on_chunk routes each decoded
    // frame to the shared sink for lowest latency. wav leaves on_chunk
    // unset so the pipeline runs the buffered chunked codec path (batch
    // decode, talker uninterrupted) and the whole utterance pushes to
    // the sink once. A registered voice wins over a model speaker of
    // the same name and injects the pre-extracted reference latents. A
    // name matching neither is rejected instead of silently generating
    // voiceless.
    be.synthesize = [q, &lang, design_synthesize](const tts_request & req, const tts_sink & sink,
                                                  std::string & err) -> int {
        if (req.model == DESIGN_MODEL_ID) {
            return design_synthesize(req, sink, err);
        }
        struct qt_tts_params p;
        qt_tts_default_params(&p);
        p.text = req.input.c_str();
        p.lang = req.lang.empty() ? lang.c_str() : req.lang.c_str();

        // Copy the registered voice latents out under the lock: the
        // synthesis may run for seconds while another connection
        // replaces or deletes the entry.
        std::vector<float>   voice_spk;
        std::vector<int32_t> voice_codes;
        std::string          voice_ref_text;
        int                  voice_ref_T = 0;
        bool                 have_voice  = false;
        if (!req.voice.empty()) {
            std::lock_guard<std::mutex> lock(g_voices_mutex);
            auto                        vit = g_voices.find(req.voice);
            if (vit != g_voices.end()) {
                const voice_entry & v = vit->second;
                have_voice            = true;
                voice_spk.assign(v.ref.ref_spk_emb, v.ref.ref_spk_emb + v.ref.ref_spk_dim);
                if (!v.ref_text.empty() && v.ref.ref_codes) {
                    voice_codes.assign(v.ref.ref_codes,
                                       v.ref.ref_codes + (size_t) v.ref.num_codebooks * (size_t) v.ref.ref_T);
                    voice_ref_T    = v.ref.ref_T;
                    voice_ref_text = v.ref_text;
                }
            }
        }
        if (have_voice) {
            p.ref_spk_emb = voice_spk.data();
            p.ref_spk_dim = (int) voice_spk.size();
            if (!voice_codes.empty()) {
                p.ref_codes = voice_codes.data();
                p.ref_T     = voice_ref_T;
                p.ref_text  = voice_ref_text.c_str();
            }
        } else if (!req.voice.empty() && qt_n_speakers(q) > 0) {
            p.speaker = req.voice.c_str();
        } else if (!req.voice.empty()) {
            err = "unknown voice '" + req.voice + "'";
            return (int) QT_STATUS_INVALID_PARAMS;
        }
        if (!req.instructions.empty()) {
            p.instruct = req.instructions.c_str();
        }

        apply_sampling(req, p);
        return run_synthesis(q, p, req, sink, err);
    };

    int rc = tts_server_run(be, cfg);
    qt_free(q);
    return rc;
}
