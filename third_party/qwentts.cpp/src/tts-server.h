#pragma once
// tts-server.h: shared OpenAI-compatible TTS HTTP core for the *.cpp ports.
//
// One synthesis context lives GPU resident for the process lifetime. The
// project tool fills a tts_backend adapter that wires its own ABI
// (qt_synthesize / ov_synthesize) into the generic sink, then calls
// tts_server_run. The HTTP layer, tuning, OAI parsing and audio framing
// are identical across projects ; only the adapter differs.
//
// Endpoints:
//   POST   /v1/audio/speech         OAI text-to-speech
//   GET    /v1/models               the loaded model, then any on-demand models
//   GET    /v1/audio/voices         model speakers plus registered cloned voices
//   POST   /v1/audio/voices         register a cloned voice: {name, ref_text,
//                                   wav_b64} extracts server side, {name,
//                                   ref_text, spk_b64, rvq_b64} takes
//                                   pre-extracted latents verbatim
//   DELETE /v1/audio/voices/{name}  drop a registered voice
//   GET    /health                  liveness probe
//
// With a web root the server also serves that folder's files at "/" (a web
// page that uses the API above).
//
// With a director port, POST /v1/chat/completions is passed on to a language
// model server on this same machine (llama-server on 127.0.0.1), and the model
// list gains the id "director".
//
// With discovery enabled the listen port also answers, over UDP, the probe
// "VOICEREAD-DISCOVER 1" from local network addresses with a JSON datagram
// {service, version, name, port, pairing, models}.
//
// Audio out: response_format "pcm" streams s16le 24 kHz mono chunked as it
// is generated (real time), "wav" returns a one-shot RIFF file. pcm is the
// default so streaming is on unless the client asks for a file.

#include "../vendor/cpp-httplib/httplib.h"
#include "audio-io.h"
#include "qt-error.h"
#include "yyjson.h"

#include <atomic>
#include <cctype>
#include <cfloat>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

// One synthesis request parsed from the OAI JSON body.
struct tts_request {
    std::string model;         // OAI model id, empty or unknown selects the main model
    std::string input;         // text to speak
    std::string lang;          // language label, empty keeps the server default
    std::string voice;         // OAI voice, mapped to a speaker by the adapter
    std::string instructions;  // OAI instructions, mapped to the ABI instruct field
    std::string format;        // "pcm" (stream) or "wav" (one-shot)
    float       speed;         // OAI speed, parsed then ignored (no time stretch in the ABI)

    // Optional sampling overrides, one set per stack. -1 (ints) and NaN
    // (floats) mark a field the client left unset, keeping the engine
    // defaults.
    int64_t seed;                   // forwarded verbatim, -1 draws a random seed
    int     max_new_tokens;         // strictly positive
    int     min_new_tokens;         // -1 = chosen from the text (min-frames.h), 0 = none
    int     top_k;                  // 0 disables the top-k filter
    float   temperature;            // 0 selects greedy decoding
    float   top_p;                  // in (0, 1]
    float   repetition_penalty;     // strictly positive
    int     subtalker_top_k;        // 0 disables the top-k filter
    float   subtalker_temperature;  // 0 selects greedy decoding
    float   subtalker_top_p;        // in (0, 1]
};

// One voice registration parsed from the POST /v1/audio/voices JSON body.
// Exactly one payload form is present: wav holds decoded base64 WAV
// bytes for server side extraction, or spk plus rvq hold the raw
// contents of pre-extracted .spk and .rvq files. ref_text carries the
// reference transcript enabling ICL clone mode when present.
struct tts_voice_upload {
    std::string name;
    std::string ref_text;
    std::string wav;  // WAV file bytes
    std::string spk;  // .spk file bytes, raw f32 values
    std::string rvq;  // .rvq file bytes, packed codes
};

// The adapter pushes mono f32 24 kHz audio here. Returns false to abort the
// synthesis (client gone or cancellation), which propagates into the ABI
// on_chunk and stops generation.
using tts_sink = std::function<bool(const float * samples, int n_samples)>;

// Adapter implemented by each project tool.
struct tts_backend {
    std::string              model_id;  // reported by GET /v1/models
    // Further model ids the adapter can serve on request (loaded on demand),
    // listed after model_id by GET /v1/models. A request picks one with "model".
    std::vector<std::string> extra_model_ids;
    std::vector<std::string> voices;    // reported by GET /v1/audio/voices, may be empty
    // Run synthesis. When the request streams, the adapter routes the ABI
    // on_chunk to sink ; otherwise it pushes the whole buffer once. Returns
    // the ABI status (0 on success), and fills err with the ABI message on
    // failure. The shared layer maps the status to an HTTP code.
    std::function<int(const tts_request & req, const tts_sink & sink, std::string & err)> synthesize;
    // Voice registry hooks, all optional: a null hook answers 501 on the
    // matching route. register_voice stores or replaces a cloned voice,
    // remove_voice drops one (false when absent), registered_voices lists
    // the current names for GET /v1/audio/voices alongside the model speakers.
    std::function<bool(const tts_voice_upload & up, std::string & err)>                   register_voice;
    std::function<bool(const std::string & name)>                                         remove_voice;
    std::function<std::vector<std::string>()>                                             registered_voices;
};

struct server_config {
    std::string host = "127.0.0.1";
    int         port = 8080;
    // When set, every route except GET /health requires the header
    // "Authorization: Bearer <api_key>". Meant as a pairing code for a
    // server that listens beyond loopback.
    std::string api_key;
    // Refuse any client whose address is outside loopback, the private
    // ranges (10/8, 172.16/12, 192.168/16, fc00::/7) and link-local
    // (169.254/16, fe80::/10), so the server only ever answers the local network.
    bool lan_only = false;
    // Answer discovery probes: a UDP datagram "VOICEREAD-DISCOVER 1" sent to
    // the listen port (usually as a broadcast) gets a small JSON reply naming
    // this server, so a phone can find it without the address being typed.
    // Only probes from local network addresses are answered, and the reply
    // never contains the pairing code.
    bool        discovery = false;
    std::string name;  // name given in the discovery reply, the host name when empty
    // Folder holding a web page (index.html and what it loads) to serve at "/".
    // The page's files are public to whoever may reach the server: with a web
    // root, reading them needs no pairing code, the API under /v1/ still does,
    // and the page sends it with each API call. Without a web root nothing changes.
    std::string web_root;
    // The "director": a language model served by a separate program on this
    // same machine (llama-server), always reached at 127.0.0.1:<director_port>.
    // 0 = no director. Chat requests arriving at POST /v1/chat/completions are
    // passed to it under this server's own pairing code and local-network rule,
    // so that program never has to listen beyond this machine.
    int         director_port = 0;
    std::string director_key;  // bearer token that program asks for, if any
    // Folder for book jobs (see tts-jobs.h): whole books handed over to be made
    // unattended and collected later. Empty = the job routes answer 501.
    std::string jobs_dir;
};

// True for loopback, private and link-local addresses, in the textual form
// cpp-httplib reports (IPv4 dotted quad, IPv6 with an optional %scope, or an
// IPv4-mapped IPv6 address).
static bool tts_addr_is_local(const std::string & addr_in) {
    std::string addr = addr_in;
    for (char & c : addr) {
        if (c >= 'A' && c <= 'Z') {
            c = (char) (c - 'A' + 'a');
        }
    }
    size_t scope = addr.find('%');
    if (scope != std::string::npos) {
        addr.resize(scope);
    }
    const std::string mapped = "::ffff:";
    if (addr.compare(0, mapped.size(), mapped) == 0 && addr.find('.') != std::string::npos) {
        addr = addr.substr(mapped.size());
    }
    if (addr.find(':') != std::string::npos) {
        if (addr == "::1") {
            return true;
        }
        if (addr.size() >= 4 && addr[0] == 'f') {
            // fc00::/7 unique local, fe80::/10 link-local
            if (addr[1] == 'c' || addr[1] == 'd') {
                return true;
            }
            if (addr[1] == 'e' && (addr[2] == '8' || addr[2] == '9' || addr[2] == 'a' || addr[2] == 'b')) {
                return true;
            }
        }
        return false;
    }
    int a = -1, b = -1, c = -1, d = -1;
    char tail = 0;
    if (std::sscanf(addr.c_str(), "%d.%d.%d.%d%c", &a, &b, &c, &d, &tail) != 4) {
        return false;
    }
    if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) {
        return false;
    }
    return a == 127 || a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
}

// Compares without stopping at the first difference, so the time taken says
// nothing about how much of a guessed key was right.
static bool tts_const_time_eq(const std::string & x, const std::string & y) {
    unsigned char diff = (unsigned char) (x.size() != y.size());
    size_t        n    = x.size() < y.size() ? x.size() : y.size();
    for (size_t i = 0; i < n; i++) {
        diff |= (unsigned char) (x[i] ^ y[i]);
    }
    return diff == 0;
}

// Discovery responder. Runs on its own thread next to the HTTP server and
// stops when *stop is set (checked once a second). A bind failure only
// disables discovery: the server itself is unaffected.
static const char * const TTS_DISCOVERY_PROBE = "VOICEREAD-DISCOVER 1";

// True when a request's Host header names this machine the way a device on
// the local network would: an address written in numbers, "localhost", a bare
// name ("den-pc") or a name under a home-network ending. A web page elsewhere
// that points its own domain at this machine (DNS rebinding) arrives with that
// domain here, and is told apart by it. An absent header is not a browser.
static bool tts_host_is_local_name(const std::string & host_header) {
    std::string host = host_header;
    for (char & c : host) {
        if (c >= 'A' && c <= 'Z') {
            c = (char) (c - 'A' + 'a');
        }
    }
    if (host.empty()) {
        return true;
    }
    if (host[0] == '[') {
        return host.find(']') != std::string::npos;  // an IPv6 address
    }
    size_t colon = host.rfind(':');
    if (colon != std::string::npos) {
        host.resize(colon);
    }
    if (host.empty()) {
        return false;
    }
    if (host.find_first_not_of("0123456789.") == std::string::npos) {
        return true;  // an IPv4 address
    }
    if (host == "localhost" || host.find('.') == std::string::npos) {
        return true;
    }
    for (const char * ending : { ".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".localhost" }) {
        const size_t n = strlen(ending);
        if (host.size() > n && host.compare(host.size() - n, n, ending) == 0) {
            return true;
        }
    }
    return false;
}

// True when a browser says the request was made by a page of this same server
// (its Origin is http://<the Host it asked>). Any other origin, "null" included,
// is a page from somewhere else.
static bool tts_origin_is_own(const std::string & origin_in, const std::string & host_in) {
    std::string origin = origin_in, host = host_in;
    for (std::string * s : { &origin, &host }) {
        for (char & c : *s) {
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c - 'A' + 'a');
            }
        }
    }
    return !host.empty() && origin == "http://" + host;
}

static std::string tts_discovery_reply(const server_config & cfg, const tts_backend & be) {
    std::string name = cfg.name;
    if (name.empty()) {
        char host[256] = { 0 };
        if (gethostname(host, sizeof(host) - 1) == 0) {
            name = host;
        }
    }
    if (name.empty()) {
        name = "PC";
    }
    yyjson_mut_doc * doc  = yyjson_mut_doc_new(NULL);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);
    yyjson_mut_obj_add_str(doc, root, "service", "voiceread-companion");
    yyjson_mut_obj_add_int(doc, root, "version", 1);
    yyjson_mut_obj_add_val(doc, root, "name", yyjson_mut_strcpy(doc, name.c_str()));
    yyjson_mut_obj_add_int(doc, root, "port", cfg.port);
    yyjson_mut_obj_add_bool(doc, root, "pairing", !cfg.api_key.empty());
    yyjson_mut_val * models = yyjson_mut_arr(doc);
    yyjson_mut_arr_add_val(models, yyjson_mut_strcpy(doc, be.model_id.c_str()));
    for (const std::string & id : be.extra_model_ids) {
        yyjson_mut_arr_add_val(models, yyjson_mut_strcpy(doc, id.c_str()));
    }
    yyjson_mut_obj_add_val(doc, root, "models", models);
    char *      json = yyjson_mut_write(doc, 0, NULL);
    std::string out  = json ? json : "{}";
    if (json) {
        free(json);
    }
    yyjson_mut_doc_free(doc);
    return out;
}

static void tts_discovery_loop(const server_config cfg, const std::string reply, std::atomic<bool> * stop) {
    socket_t sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock == INVALID_SOCKET) {
        qt_log(QT_LOG_WARN, "[Server] discovery off: cannot create a UDP socket");
        return;
    }
    auto close_sock = [&sock]() {
#ifdef _WIN32
        closesocket(sock);
#else
        close(sock);
#endif
    };
#ifdef _WIN32
    DWORD timeout_ms = 1000;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, (const char *) &timeout_ms, sizeof(timeout_ms));
#else
    struct timeval tv;
    tv.tv_sec  = 1;
    tv.tv_usec = 0;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
#endif
    struct sockaddr_in addr;
    std::memset(&addr, 0, sizeof(addr));
    addr.sin_family      = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    addr.sin_port        = htons((uint16_t) cfg.port);
    if (bind(sock, (struct sockaddr *) &addr, sizeof(addr)) != 0) {
        qt_log(QT_LOG_WARN, "[Server] discovery off: UDP port %d is in use", cfg.port);
        close_sock();
        return;
    }
    qt_log(QT_LOG_INFO, "[Server] discovery on (UDP port %d, local network only)", cfg.port);

    const size_t probe_len = std::strlen(TTS_DISCOVERY_PROBE);
    // At most this many replies a second, whoever asks: a reply is small and
    // only goes to a local address, this just keeps a noisy device cheap.
    const int max_per_sec = 20;
    int       sent        = 0;
    auto      window      = std::chrono::steady_clock::now();
    char      buf[128];
    while (!stop->load(std::memory_order_acquire)) {
        struct sockaddr_in from;
        std::memset(&from, 0, sizeof(from));
#ifdef _WIN32
        int from_len = sizeof(from);
#else
        socklen_t from_len = sizeof(from);
#endif
        int n = (int) recvfrom(sock, buf, sizeof(buf), 0, (struct sockaddr *) &from, &from_len);
        if (n < 0) {
            // usually the one second timeout; the short pause keeps a socket
            // that keeps failing from spinning the thread
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            continue;
        }
        if (n < (int) probe_len || std::memcmp(buf, TTS_DISCOVERY_PROBE, probe_len) != 0) {
            continue;  // something that is not a probe
        }
        char ip[INET_ADDRSTRLEN] = { 0 };
        if (!inet_ntop(AF_INET, &from.sin_addr, ip, sizeof(ip)) || !tts_addr_is_local(ip)) {
            continue;
        }
        auto now = std::chrono::steady_clock::now();
        if (now - window >= std::chrono::seconds(1)) {
            window = now;
            sent   = 0;
        }
        if (sent >= max_per_sec) {
            continue;
        }
        sent++;
        sendto(sock, reply.data(), (int) reply.size(), 0, (struct sockaddr *) &from, from_len);
    }
    close_sock();
}

// Concurrency lives behind the ABI: qt_synthesize is thread safe and
// batches concurrent requests when the context was initialised with
// max_batch > 1, so connection threads call the backend directly.
static httplib::Server * g_svr = nullptr;

static void tts_on_signal(int) {
    if (g_svr) {
        g_svr->stop();
    }
}

// Clamp to [-1, 1] and scale to s16. lrintf rounds to nearest, ties to even.
static inline int16_t tts_f32_to_s16(float x) {
    float v = x < -1.0f ? -1.0f : (x > 1.0f ? 1.0f : x);
    return (int16_t) lrintf(v * 32767.0f);
}

// Append a mono f32 block as s16le bytes onto out.
static void tts_append_s16le(std::string & out, const float * samples, int n_samples) {
    size_t base = out.size();
    out.resize(base + (size_t) n_samples * 2);
    char * p = &out[base];
    for (int i = 0; i < n_samples; i++) {
        int16_t s = tts_f32_to_s16(samples[i]);
        *p++      = (char) ((uint16_t) s & 0xff);
        *p++      = (char) (((uint16_t) s >> 8) & 0xff);
    }
}

// Voice names are case insensitive: the registry, the synthesis lookup
// and the delete route all see the lowercase form, matching the model
// speaker lookup.
static std::string tts_voice_name(const char * s) {
    std::string out(s);
    for (char & c : out) {
        c = (char) std::tolower((unsigned char) c);
    }
    return out;
}

// Write a JSON error body in the OAI error envelope and set the status.
static void tts_json_error(httplib::Response & res, int status, const char * type, const char * message) {
    yyjson_mut_doc * doc  = yyjson_mut_doc_new(NULL);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);
    yyjson_mut_val * err = yyjson_mut_obj(doc);
    yyjson_mut_obj_add_str(doc, err, "message", message);
    yyjson_mut_obj_add_str(doc, err, "type", type);
    yyjson_mut_obj_add_val(doc, root, "error", err);
    char * json = yyjson_mut_write(doc, 0, NULL);
    res.status  = status;
    res.set_content(json ? json : "{}", "application/json");
    if (json) {
        free(json);
    }
    yyjson_mut_doc_free(doc);
}

// Parse the OAI body into req. Returns false and fills err on bad input.
// Reads one speech request from a JSON object that is already parsed (the whole body of
// POST /v1/audio/speech, or one line of a book job).
static bool tts_parse_request_obj(yyjson_val * root, tts_request & req, std::string & err) {
    if (!yyjson_is_obj(root)) {
        err = "a speech request must be a JSON object";
        return false;
    }

    yyjson_val * input = yyjson_obj_get(root, "input");
    if (!yyjson_is_str(input) || yyjson_get_len(input) == 0) {
        err = "'input' must be a non-empty string";
        return false;
    }
    req.input = yyjson_get_str(input);

    yyjson_val * model = yyjson_obj_get(root, "model");
    req.model          = yyjson_is_str(model) ? yyjson_get_str(model) : "";

    yyjson_val * voice = yyjson_obj_get(root, "voice");
    req.voice          = yyjson_is_str(voice) ? tts_voice_name(yyjson_get_str(voice)) : "";

    yyjson_val * language = yyjson_obj_get(root, "language");
    req.lang              = yyjson_is_str(language) ? yyjson_get_str(language) : "";

    yyjson_val * instructions = yyjson_obj_get(root, "instructions");
    req.instructions          = yyjson_is_str(instructions) ? yyjson_get_str(instructions) : "";

    yyjson_val * fmt = yyjson_obj_get(root, "response_format");
    req.format       = yyjson_is_str(fmt) ? yyjson_get_str(fmt) : "pcm";

    yyjson_val * speed = yyjson_obj_get(root, "speed");
    req.speed          = yyjson_is_num(speed) ? (float) yyjson_get_num(speed) : 1.0f;

    // Optional sampling overrides. A missing field keeps its unset
    // marker; a present field must be well typed and in domain.
    req.seed                  = -1;
    req.max_new_tokens        = -1;
    req.min_new_tokens        = -1;
    req.top_k                 = -1;
    req.temperature           = NAN;
    req.top_p                 = NAN;
    req.repetition_penalty    = NAN;
    req.subtalker_top_k       = -1;
    req.subtalker_temperature = NAN;
    req.subtalker_top_p       = NAN;

    auto opt_int = [&](const char * key, int64_t lo, int64_t hi, int64_t & out) -> bool {
        yyjson_val * v = yyjson_obj_get(root, key);
        if (!v) {
            return true;
        }
        if (!yyjson_is_int(v) || yyjson_get_sint(v) < lo || yyjson_get_sint(v) > hi) {
            err = std::string("'") + key + "' is out of domain";
            return false;
        }
        out = yyjson_get_sint(v);
        return true;
    };
    auto opt_num = [&](const char * key, double lo, double hi, float & out) -> bool {
        yyjson_val * v = yyjson_obj_get(root, key);
        if (!v) {
            return true;
        }
        if (!yyjson_is_num(v) || yyjson_get_num(v) < lo || yyjson_get_num(v) > hi) {
            err = std::string("'") + key + "' is out of domain";
            return false;
        }
        out = (float) yyjson_get_num(v);
        return true;
    };

    int64_t max_new   = -1;
    int64_t min_new   = -1;
    int64_t top_k     = -1;
    int64_t sub_top_k = -1;
    bool    ok = opt_int("seed", INT64_MIN, INT64_MAX, req.seed) && opt_int("max_new_tokens", 1, INT32_MAX, max_new) &&
              opt_int("min_new_tokens", 0, 4000, min_new) &&
              opt_int("top_k", 0, INT32_MAX, top_k) && opt_num("temperature", 0.0, FLT_MAX, req.temperature) &&
              opt_num("top_p", DBL_MIN, 1.0, req.top_p) &&
              opt_num("repetition_penalty", DBL_MIN, FLT_MAX, req.repetition_penalty) &&
              opt_int("subtalker_top_k", 0, INT32_MAX, sub_top_k) &&
              opt_num("subtalker_temperature", 0.0, FLT_MAX, req.subtalker_temperature) &&
              opt_num("subtalker_top_p", DBL_MIN, 1.0, req.subtalker_top_p);
    req.max_new_tokens  = (int) max_new;
    req.min_new_tokens  = (int) min_new;
    req.top_k           = (int) top_k;
    req.subtalker_top_k = (int) sub_top_k;

    if (!ok) {
        return false;
    }
    if (req.format != "pcm" && req.format != "wav") {
        err = "response_format must be 'pcm' or 'wav'";
        return false;
    }
    return true;
}

static bool tts_parse_request(const std::string & body, tts_request & req, std::string & err) {
    yyjson_doc * doc = yyjson_read(body.c_str(), body.size(), 0);
    if (!doc) {
        err = "request body is not valid JSON";
        return false;
    }
    yyjson_val * root = yyjson_doc_get_root(doc);
    if (!yyjson_is_obj(root)) {
        err = "request body must be a JSON object";
        yyjson_doc_free(doc);
        return false;
    }
    const bool ok = tts_parse_request_obj(root, req, err);
    yyjson_doc_free(doc);
    return ok;
}

// Map an ABI status to an HTTP code. The two ABIs share numeric values:
// -1 invalid params, -2 mode/instruct invalid -> client error ; the rest
// are server side failures.
// How many speech requests from a listener are being made right now. A book job (tts-jobs.h)
// does not start its next line while this is above zero, so reading along is not held up by a
// book being made in the background.
static std::atomic<int> g_tts_live_speech{ 0 };

struct tts_live_speech {
    tts_live_speech() { g_tts_live_speech.fetch_add(1, std::memory_order_acq_rel); }
    ~tts_live_speech() { g_tts_live_speech.fetch_sub(1, std::memory_order_acq_rel); }
    tts_live_speech(const tts_live_speech &)             = delete;
    tts_live_speech & operator=(const tts_live_speech &) = delete;
};

static int tts_status_to_http(int rc) {
    if (rc == 0) {
        return 200;
    }
    if (rc == -1 || rc == -2) {
        return 400;
    }
    return 502;
}

static void tts_handle_speech(const tts_backend & be, const httplib::Request & http_req, httplib::Response & res) {
    tts_request req;
    std::string err;
    if (!tts_parse_request(http_req.body, req, err)) {
        tts_json_error(res, 400, "invalid_request_error", err.c_str());
        return;
    }

    if (req.format == "wav") {
        // One-shot : collect the whole utterance, then emit a RIFF
        // file. The backend call blocks this connection thread; in
        // batch mode the chunks arrive from the ABI worker thread while
        // this thread waits inside qt_synthesize, so the plain append
        // stays single producer and the blocking return synchronizes.
        std::vector<float> buf;
        tts_sink           sink = [&buf](const float * s, int n) {
            buf.insert(buf.end(), s, s + n);
            return true;
        };
        std::string synth_err;
        int         rc;
        {
            tts_live_speech live;
            rc = be.synthesize(req, sink, synth_err);
        }
        if (rc != 0) {
            tts_json_error(res, tts_status_to_http(rc), "server_error",
                           synth_err.empty() ? "synthesis failed" : synth_err.c_str());
            return;
        }
        std::string wav = audio_encode_wav(buf.data(), (int) buf.size(), 24000, WAV_S16);
        res.set_content(std::move(wav), "audio/wav");
        return;
    }

    // Streaming : the synthesis runs on its own thread pushing s16le
    // bytes into a queue; the connection thread drains the queue into
    // the chunked sink. The decoupling keeps a slow client from
    // stalling the ABI worker (head of line blocking across the whole
    // batch), and a client disconnect flips client_gone so the next
    // chunk callback aborts generation and frees the GPU instead of
    // finishing a stream nobody reads. Backpressure is the utterance
    // itself: pending grows at most to the full PCM of one synthesis.
    //
    // The stream opens on the first chunk: a synthesis that fails
    // before producing audio gets the JSON error envelope with the
    // mapped status, like the wav path. A failure after the stream
    // started closes the connection without the terminating chunk, so
    // the client sees a transport error instead of a clean EOF.
    struct stream_state {
        std::mutex              mu;
        std::condition_variable cv;
        std::string             pending;
        bool                    done = false;
        int                     rc   = 0;
        std::string             err;
        std::atomic<bool>       client_gone{ false };
        std::thread             th;
    };

    auto st = std::make_shared<stream_state>();

    st->th = std::thread([&be, req, st]() {
        tts_sink push = [st](const float * s, int n) {
            if (st->client_gone.load(std::memory_order_acquire)) {
                return false;
            }
            std::string bytes;
            tts_append_s16le(bytes, s, n);
            std::lock_guard<std::mutex> lk(st->mu);
            st->pending += bytes;
            st->cv.notify_all();
            return true;
        };
        std::string synth_err;
        int         rc;
        {
            tts_live_speech live;
            rc = be.synthesize(req, push, synth_err);
        }
        std::lock_guard<std::mutex> lk(st->mu);
        st->rc   = rc;
        st->err  = synth_err;
        st->done = true;
        st->cv.notify_all();
    });

    {
        std::unique_lock<std::mutex> lk(st->mu);
        st->cv.wait(lk, [&] { return st->done || !st->pending.empty(); });
        if (st->pending.empty() && st->rc != 0) {
            const int rc = st->rc;
            err          = st->err;
            lk.unlock();
            st->th.join();
            tts_json_error(res, tts_status_to_http(rc), "server_error", err.empty() ? "synthesis failed" : err.c_str());
            return;
        }
    }

    res.set_header("Cache-Control", "no-cache");
    res.set_header("X-Accel-Buffering", "no");
    res.set_chunked_content_provider(
        "audio/pcm",
        [st](size_t, httplib::DataSink & sink) -> bool {
            std::string chunk;
            int         rc = 0;
            {
                std::unique_lock<std::mutex> lk(st->mu);
                st->cv.wait(lk, [&] { return st->done || !st->pending.empty(); });
                chunk.swap(st->pending);
                rc = st->rc;
            }
            if (!chunk.empty()) {
                if (!sink.write(chunk.data(), chunk.size())) {
                    st->client_gone.store(true, std::memory_order_release);
                    return false;
                }
                return true;
            }
            if (rc != 0) {
                return false;
            }
            sink.done();
            return true;
        },
        [st](bool) {
            st->client_gone.store(true, std::memory_order_release);
            if (st->th.joinable()) {
                st->th.join();
            }
        });
}

// Decode standard base64 (with optional padding) into out. Returns
// false on any character outside the alphabet.
static bool tts_b64_decode(const std::string & in, std::string & out) {
    static int8_t table[256];
    static bool   init = false;
    if (!init) {
        for (int i = 0; i < 256; i++) {
            table[i] = -1;
        }
        const char * alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < 64; i++) {
            table[(uint8_t) alpha[i]] = (int8_t) i;
        }
        init = true;
    }

    out.clear();
    out.reserve(in.size() / 4 * 3);
    uint32_t acc  = 0;
    int      bits = 0;
    for (char c : in) {
        if (c == '=' || c == '\n' || c == '\r') {
            continue;
        }
        int8_t v = table[(uint8_t) c];
        if (v < 0) {
            return false;
        }
        acc = (acc << 6) | (uint32_t) v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            out.push_back((char) ((acc >> bits) & 0xff));
        }
    }
    return true;
}

// Parse the POST /v1/audio/voices body: name plus either wav_b64 or the
// spk_b64 / rvq_b64 pair, ref_text optional (enables ICL clone mode).
static bool tts_parse_voice_upload(const std::string & body, tts_voice_upload & up, std::string & err) {
    yyjson_doc * doc = yyjson_read(body.c_str(), body.size(), 0);
    if (!doc) {
        err = "request body is not valid JSON";
        return false;
    }
    yyjson_val * root = yyjson_doc_get_root(doc);
    if (!yyjson_is_obj(root)) {
        err = "request body must be a JSON object";
        yyjson_doc_free(doc);
        return false;
    }

    yyjson_val * name = yyjson_obj_get(root, "name");
    if (!yyjson_is_str(name) || yyjson_get_len(name) == 0) {
        err = "'name' must be a non-empty string";
        yyjson_doc_free(doc);
        return false;
    }
    up.name = tts_voice_name(yyjson_get_str(name));

    yyjson_val * ref_text = yyjson_obj_get(root, "ref_text");
    up.ref_text           = yyjson_is_str(ref_text) ? yyjson_get_str(ref_text) : "";

    yyjson_val * wav = yyjson_obj_get(root, "wav_b64");
    yyjson_val * spk = yyjson_obj_get(root, "spk_b64");
    yyjson_val * rvq = yyjson_obj_get(root, "rvq_b64");

    const bool has_wav = yyjson_is_str(wav) && yyjson_get_len(wav) > 0;
    const bool has_spk = yyjson_is_str(spk) && yyjson_get_len(spk) > 0;
    const bool has_rvq = yyjson_is_str(rvq) && yyjson_get_len(rvq) > 0;

    const bool has_latents = has_spk && has_rvq;
    if (has_spk != has_rvq || has_wav == has_latents) {
        err = "provide either 'wav_b64' or both 'spk_b64' and 'rvq_b64'";
        yyjson_doc_free(doc);
        return false;
    }
    if ((has_wav && !tts_b64_decode(yyjson_get_str(wav), up.wav)) ||
        (has_spk && !tts_b64_decode(yyjson_get_str(spk), up.spk)) ||
        (has_rvq && !tts_b64_decode(yyjson_get_str(rvq), up.rvq))) {
        err = "invalid base64 payload";
        yyjson_doc_free(doc);
        return false;
    }
    yyjson_doc_free(doc);
    return true;
}

static void tts_handle_voice_register(const tts_backend &      be,
                                      const httplib::Request & http_req,
                                      httplib::Response &      res) {
    if (!be.register_voice) {
        tts_json_error(res, 501, "not_implemented", "this backend has no voice registry");
        return;
    }
    tts_voice_upload up;
    std::string      err;
    if (!tts_parse_voice_upload(http_req.body, up, err)) {
        tts_json_error(res, 400, "invalid_request_error", err.c_str());
        return;
    }
    if (!be.register_voice(up, err)) {
        tts_json_error(res, 400, "invalid_request_error", err.empty() ? "voice registration failed" : err.c_str());
        return;
    }
    std::string body = "{\"name\":\"" + up.name + "\",\"status\":\"registered\"}";
    res.set_content(body, "application/json");
}

static void tts_handle_voice_delete(const tts_backend &      be,
                                    const httplib::Request & http_req,
                                    httplib::Response &      res) {
    if (!be.remove_voice) {
        tts_json_error(res, 501, "not_implemented", "this backend has no voice registry");
        return;
    }
    const std::string name = tts_voice_name(http_req.matches[1].str().c_str());
    if (!be.remove_voice(name)) {
        tts_json_error(res, 404, "not_found_error", "no registered voice with this name");
        return;
    }
    res.set_content("{\"status\":\"deleted\"}", "application/json");
}

// Largest chat request passed to the director: a chapter excerpt with its
// instructions is a few tens of kilobytes.
static const size_t TTS_DIRECTOR_MAX_BODY = 512 * 1024;

// POST /v1/chat/completions: hand the request to the language model server on
// this machine and return its answer unchanged. The caller has already passed
// the pairing code and local-network checks.
static void tts_handle_director(const server_config & cfg, const httplib::Request & req, httplib::Response & res) {
    if (cfg.director_port <= 0) {
        tts_json_error(res, 404, "not_found_error", "this companion was started without the director");
        return;
    }
    if (req.body.size() > TTS_DIRECTOR_MAX_BODY) {
        tts_json_error(res, 413, "invalid_request_error", "the request is too large for the director");
        return;
    }
    httplib::Client cli("127.0.0.1", cfg.director_port);
    cli.set_connection_timeout(5);
    cli.set_write_timeout(30);
    // reading a long passage and writing the answer can take minutes on a processor
    cli.set_read_timeout(1800);
    httplib::Headers headers;
    if (!cfg.director_key.empty()) {
        headers.emplace("Authorization", "Bearer " + cfg.director_key);
    }
    httplib::Result out = cli.Post("/v1/chat/completions", headers, req.body, "application/json");
    if (!out) {
        tts_json_error(res, 503, "unavailable",
                       "the director is not running on this PC (see director.log in the companion folder)");
        return;
    }
    res.status = out->status;
    res.set_content(out->body, "application/json");
}

static void tts_handle_models(const tts_backend & be, const httplib::Request &, httplib::Response & res) {
    yyjson_mut_doc * doc  = yyjson_mut_doc_new(NULL);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);
    yyjson_mut_obj_add_str(doc, root, "object", "list");
    yyjson_mut_val * data = yyjson_mut_arr(doc);
    yyjson_mut_val * one  = yyjson_mut_obj(doc);
    yyjson_mut_obj_add_str(doc, one, "id", be.model_id.c_str());
    yyjson_mut_obj_add_str(doc, one, "object", "model");
    yyjson_mut_obj_add_str(doc, one, "owned_by", "local");
    yyjson_mut_arr_add_val(data, one);
    for (const std::string & id : be.extra_model_ids) {
        yyjson_mut_val * extra = yyjson_mut_obj(doc);
        yyjson_mut_obj_add_val(doc, extra, "id", yyjson_mut_strcpy(doc, id.c_str()));
        yyjson_mut_obj_add_str(doc, extra, "object", "model");
        yyjson_mut_obj_add_str(doc, extra, "owned_by", "local");
        yyjson_mut_arr_add_val(data, extra);
    }
    yyjson_mut_obj_add_val(doc, root, "data", data);
    char * json = yyjson_mut_write(doc, 0, NULL);
    res.set_content(json ? json : "{}", "application/json");
    if (json) {
        free(json);
    }
    yyjson_mut_doc_free(doc);
}

static void tts_handle_voices(const tts_backend & be, const httplib::Request &, httplib::Response & res) {
    yyjson_mut_doc * doc  = yyjson_mut_doc_new(NULL);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);
    yyjson_mut_val * arr = yyjson_mut_arr(doc);
    for (const std::string & v : be.voices) {
        yyjson_mut_val * one = yyjson_mut_obj(doc);
        yyjson_mut_obj_add_str(doc, one, "name", v.c_str());
        yyjson_mut_obj_add_str(doc, one, "kind", "speaker");
        yyjson_mut_arr_add_val(arr, one);
    }
    if (be.registered_voices) {
        for (const std::string & v : be.registered_voices()) {
            yyjson_mut_val * one = yyjson_mut_obj(doc);
            yyjson_mut_obj_add_val(doc, one, "name", yyjson_mut_strcpy(doc, v.c_str()));
            yyjson_mut_obj_add_str(doc, one, "kind", "registered");
            yyjson_mut_arr_add_val(arr, one);
        }
    }
    yyjson_mut_obj_add_val(doc, root, "voices", arr);
    char * json = yyjson_mut_write(doc, 0, NULL);
    res.set_content(json ? json : "{}", "application/json");
    if (json) {
        free(json);
    }
    yyjson_mut_doc_free(doc);
}

static void tts_handle_health(const httplib::Request &, httplib::Response & res) {
    res.set_content("{\"status\":\"ok\"}", "application/json");
}

#include "tts-jobs.h"

static int tts_server_run(const tts_backend & be, const server_config & cfg) {
    httplib::Server svr;
    g_svr = &svr;

    // per-operation socket idle timeouts. read is small (text in), write is
    // generous to cover a long streamed utterance without tripping on a slow
    // client.
    svr.set_read_timeout(60);
    svr.set_write_timeout(120);

    // reject oversized bodies. text plus an optional reference clip stays
    // well under this.
    svr.set_payload_max_length(32 * 1024 * 1024);

    // Nagle coalescing holds small packets back for tens of ms ; streamed
    // PCM chunks must leave the socket the moment they are written.
    svr.set_tcp_nodelay(true);

    // SO_REUSEADDR lets us rebind a port still in TIME_WAIT after a restart.
    // SO_REUSEPORT is deliberately not set : a second instance on the same
    // port then fails with EADDRINUSE instead of silently sharing the socket
    // and splitting traffic between two daemons.
    svr.set_socket_options([](socket_t sock) {
        int one = 1;
#ifdef _WIN32
        setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, (const char *) &one, sizeof(one));
#else
        setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
#endif
    });

    // Access control runs before any route. lan_only turns away clients from
    // outside the local network ; api_key demands the pairing code on every
    // route but the liveness probe.
    svr.set_pre_routing_handler([&cfg](const httplib::Request & req, httplib::Response & res) {
        if (cfg.lan_only && !tts_addr_is_local(req.remote_addr)) {
            qt_log(QT_LOG_WARN, "[Server] refused %s: not a local network address", req.remote_addr.c_str());
            tts_json_error(res, 403, "forbidden", "this server only answers the local network");
            return httplib::Server::HandlerResponse::Handled;
        }
        // Home use with the pairing code switched off (lan_only, no api_key): any
        // device on the network may use the server, but a web page from somewhere
        // else, open in a browser on that network, may not use it through that
        // browser. Browsers name the page a request comes from (Origin) and the
        // name the page used for this machine (Host); programs such as the phone
        // app send no Origin.
        if (cfg.lan_only && cfg.api_key.empty()) {
            const std::string host = req.get_header_value("Host");
            if (!tts_host_is_local_name(host)) {
                qt_log(QT_LOG_WARN, "[Server] refused a request for host %s: not a local name for this machine", host.c_str());
                tts_json_error(res, 403, "forbidden", "this server is reached by its local address");
                return httplib::Server::HandlerResponse::Handled;
            }
            if (req.has_header("Origin") && !tts_origin_is_own(req.get_header_value("Origin"), host)) {
                qt_log(QT_LOG_WARN, "[Server] refused a request made by a page from %s", req.get_header_value("Origin").c_str());
                tts_json_error(res, 403, "forbidden", "requests from other web pages are refused");
                return httplib::Server::HandlerResponse::Handled;
            }
        }
        // With a web page being served, reading its files and /health is open and
        // everything else needs the pairing code: any request that is not a plain
        // GET or HEAD, and any path with "/v1/" in it (the API), wherever in the
        // path that is. Without a web page, everything but /health needs it, as before.
        const bool page_read = (req.method == "GET" || req.method == "HEAD") && req.path.find("/v1/") == std::string::npos;
        const bool guarded   = cfg.web_root.empty() ? req.path != "/health" : !page_read;
        if (!cfg.api_key.empty() && req.method != "OPTIONS" && guarded) {
            const std::string prefix = "Bearer ";
            std::string       auth   = req.get_header_value("Authorization");
            bool ok = auth.size() > prefix.size() && auth.compare(0, prefix.size(), prefix) == 0 &&
                      tts_const_time_eq(auth.substr(prefix.size()), cfg.api_key);
            if (!ok) {
                res.set_header("WWW-Authenticate", "Bearer");
                tts_json_error(res, 401, "unauthorized", "missing or wrong pairing code");
                return httplib::Server::HandlerResponse::Handled;
            }
        }
        return httplib::Server::HandlerResponse::Unhandled;
    });

    // permissive CORS so a browser client can call the API directly. With a
    // pairing code in force, or in home use (lan_only), the server is not meant
    // for other sites' web pages, so no cross-origin access is offered.
    if (cfg.api_key.empty() && !cfg.lan_only) {
        svr.set_default_headers({
            { "Access-Control-Allow-Origin", "*" }
        });
    }
    svr.Options("/.*", [](const httplib::Request &, httplib::Response & res) {
        res.set_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        res.set_header("Access-Control-Allow-Headers", "Content-Type");
    });

    // The web page: plain files from one folder. cpp-httplib refuses paths that
    // climb out of it. The page may only load its own files and talk to this
    // server, whatever ends up inside it (see the Content-Security-Policy).
    if (!cfg.web_root.empty()) {
        const httplib::Headers page_headers = {
            { "Content-Security-Policy",
             "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; "
              "media-src 'self' blob:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'" },
            { "X-Content-Type-Options", "nosniff" },
            { "Referrer-Policy", "no-referrer" },
            { "Cross-Origin-Resource-Policy", "same-origin" },
            { "Cache-Control", "no-cache" }
        };
        if (!svr.set_mount_point("/", cfg.web_root, page_headers)) {
            qt_log(QT_LOG_ERROR, "[Server] FATAL: the web folder %s does not exist", cfg.web_root.c_str());
            return 1;
        }
    }

    svr.Post("/v1/audio/speech",
             [&be](const httplib::Request & req, httplib::Response & res) { tts_handle_speech(be, req, res); });
    svr.Get("/v1/models",
            [&be](const httplib::Request & req, httplib::Response & res) { tts_handle_models(be, req, res); });
    svr.Get("/v1/audio/voices",
            [&be](const httplib::Request & req, httplib::Response & res) { tts_handle_voices(be, req, res); });
    svr.Post("/v1/audio/voices",
             [&be](const httplib::Request & req, httplib::Response & res) { tts_handle_voice_register(be, req, res); });
    svr.Delete(R"(/v1/audio/voices/(.+))",
               [&be](const httplib::Request & req, httplib::Response & res) { tts_handle_voice_delete(be, req, res); });
    svr.Post("/v1/chat/completions",
             [&cfg](const httplib::Request & req, httplib::Response & res) { tts_handle_director(cfg, req, res); });
    svr.Get("/health", tts_handle_health);

    tts_jobs jobs;
    tts_jobs_start(jobs, be, cfg.jobs_dir);
    tts_jobs_routes(svr, jobs, be);

    signal(SIGINT, tts_on_signal);
    signal(SIGTERM, tts_on_signal);

    qt_log(QT_LOG_INFO, "[Server] model %s", be.model_id.c_str());
    qt_log(QT_LOG_INFO, "[Server] listening on %s:%d", cfg.host.c_str(), cfg.port);
    qt_log(QT_LOG_INFO, "[Server] pairing code %s, local network only %s", cfg.api_key.empty() ? "off" : "required",
           cfg.lan_only ? "on" : "off");
    if (!cfg.web_root.empty()) {
        qt_log(QT_LOG_INFO, "[Server] web reader served from %s", cfg.web_root.c_str());
    }
    if (cfg.director_port > 0) {
        qt_log(QT_LOG_INFO, "[Server] director requests go to 127.0.0.1:%d", cfg.director_port);
    }
    if (!cfg.jobs_dir.empty()) {
        qt_log(QT_LOG_INFO, "[Server] book jobs kept in %s", cfg.jobs_dir.c_str());
    }
    if (cfg.api_key.empty() && !tts_addr_is_local(cfg.host)) {
        qt_log(QT_LOG_WARN, cfg.lan_only
                   ? "[Server] no pairing code: every device on the local network can use this server"
                   : "[Server] listening beyond this machine without --api-key: anyone who can reach it can use it");
    }
    // Discovery only makes sense for a server other devices can reach.
    std::atomic<bool> discovery_stop{ false };
    std::thread       discovery_thread;
    if (cfg.discovery) {
        discovery_thread = std::thread(tts_discovery_loop, cfg, tts_discovery_reply(cfg, be), &discovery_stop);
    }
    const bool listened = svr.listen(cfg.host.c_str(), cfg.port);
    tts_jobs_stop(jobs);
    discovery_stop.store(true, std::memory_order_release);
    if (discovery_thread.joinable()) {
        discovery_thread.join();
    }
    if (!listened) {
        qt_log(QT_LOG_ERROR, "[Server] FATAL: cannot bind %s:%d", cfg.host.c_str(), cfg.port);
        return 1;
    }
    return 0;
}
