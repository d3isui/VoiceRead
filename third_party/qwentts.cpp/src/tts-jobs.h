#pragma once
// tts-jobs.h: book jobs (VoiceRead English fork). Included by tts-server.h.
//
// A phone hands over a whole book: the voices it uses and every line to speak, in order. This
// server then makes the lines by itself, one after another, and keeps the sound in a file. The
// phone need not stay: it asks how far the job has got whenever it likes and collects the lines
// that are ready, then deletes the job.
//
//   POST   /v1/jobs                {"title": "..."}                    -> {"id": "<32 hex digits>"}
//   POST   /v1/jobs/<id>/voices    the body of POST /v1/audio/voices   (a voice the lines use)
//   POST   /v1/jobs/<id>/lines     {"at": N, "lines": [ {speech request}, ... ], "last": bool}
//   GET    /v1/jobs/<id>           -> {"id","title","total","made","failed","sealed","state","problem","bytes"}
//   GET    /v1/jobs/<id>/audio?from=N   the finished lines from N on, as records (see below)
//   POST   /v1/jobs/<id>/resume    carry on with a job that stopped over a problem
//   DELETE /v1/jobs/<id>
//
// Who may use these is decided where every request is (the pairing code and the local network rule
// in tts_server_run), like the rest of /v1/. Beyond that, a job can only be read, added to or
// deleted by someone who has its id, which is 128 random bits; there is no route that lists jobs.
//
// "at" is the number of lines the job holds before this request. It makes sending a batch twice
// harmless: a batch the job already ends with, word for word, is answered as received, and anything
// else out of step is refused, so the line numbers on both sides cannot drift apart.
//
// Lines are made in order, so "made" lines are exactly numbers 0 .. made-1, and each is final:
// either its sound, or a mark that it could not be made. The audio route answers with records, one
// per line, each 12 bytes of header (line number, 1 = sound follows or 2 = could not be made,
// number of sound bytes; all 32 bit little endian) then the sound as 16 bit little endian mono at
// 24 kHz. One answer holds about 8 MB at most; ask again from the next number for more.
//
// Files, so that a restart of the PC carries on where it was: <jobs dir>/<id>/ holds title.txt,
// voice-<name>.json and lines-<n>.json (the requests as they arrived), sealed (all lines are in),
// audio.bin (the sound, end to end) and done.bin (one 20 byte record per made line). A book's
// words and sound therefore sit on this PC until the job is deleted; jobs are deleted by the phone
// when it has collected them, and by this server when they are 30 days old.
//
// A job stands aside for listeners: it does not start a line while a speech request is being made.

#include <algorithm>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <map>
#include <random>

static const size_t   TTS_JOB_MAX_JOBS       = 16;
static const size_t   TTS_JOB_MAX_LINES      = 400000;
static const size_t   TTS_JOB_MAX_BATCH_BODY = 8u * 1024u * 1024u;   // one POST .../lines
static const size_t   TTS_JOB_MAX_INPUT      = 20000;                // bytes of text in one line
static const size_t   TTS_JOB_MAX_VOICES     = 64;
static const size_t   TTS_JOB_BUNDLE_BYTES   = 8u * 1024u * 1024u;   // one GET .../audio
static const uint64_t TTS_JOB_MIN_FREE_BYTES = 1ull << 30;           // stop when the disk has less
static const int      TTS_JOB_FAILS_IN_A_ROW = 5;
static const int64_t  TTS_JOB_KEEP_SECONDS   = 30ll * 24 * 3600;

struct tts_job {
    std::string id;
    std::string title;
    std::string dir;
    int64_t     created = 0;

    std::vector<tts_request> lines;
    std::vector<uint8_t>     state;   // per line: 0 not made yet, 1 made, 2 could not be made
    std::vector<uint64_t>    offset;  // where the line's sound starts in audio.bin
    std::vector<uint32_t>    nbytes;
    size_t                   next           = 0;  // the next line to make; lines before it are final
    size_t                   failed         = 0;
    int                      fails_in_a_row = 0;
    int                      line_files     = 0;
    size_t                   voices         = 0;
    uint64_t                 audio_bytes    = 0;
    bool                     sealed         = false;
    std::string              problem;
    std::atomic<bool>        stopped{ false };
    std::atomic<bool>        removed{ false };
};

struct tts_jobs {
    std::mutex                                      mu;
    std::condition_variable                         cv;
    std::map<std::string, std::shared_ptr<tts_job>> by_id;
    std::vector<std::shared_ptr<tts_job>>           order;  // oldest first: the order they are made in
    std::string                                     root;   // empty = book jobs are off
    std::atomic<bool>                               stop{ false };
    std::thread                                     worker;
};

static int64_t tts_job_now(void) {
    return (int64_t) std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch())
        .count();
}

static bool tts_job_id_ok(const std::string & id) {
    if (id.size() != 32) {
        return false;
    }
    for (char c : id) {
        if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
            return false;
        }
    }
    return true;
}

// A voice name that is safe as part of a file name.
static bool tts_job_voice_name_ok(const std::string & name) {
    if (name.empty() || name.size() > 64) {
        return false;
    }
    for (char c : name) {
        if (!(std::isalnum((unsigned char) c) || c == '_' || c == '-')) {
            return false;
        }
    }
    return true;
}

static std::string tts_job_new_id(void) {
    std::random_device rd;
    static const char  hex[] = "0123456789abcdef";
    std::string        id;
    for (int i = 0; i < 4; i++) {
        uint32_t v = (uint32_t) rd();
        for (int k = 0; k < 8; k++) {
            id.push_back(hex[(v >> (k * 4)) & 0xF]);
        }
    }
    return id;
}

static bool tts_job_write_file(const std::string & path, const std::string & data) {
    const std::string tmp = path + ".new";
    {
        std::ofstream f(tmp, std::ios::binary | std::ios::trunc);
        if (!f) {
            return false;
        }
        f.write(data.data(), (std::streamsize) data.size());
        if (!f) {
            return false;
        }
    }
    std::error_code ec;
    std::filesystem::rename(tmp, path, ec);
    return !ec;
}

static bool tts_job_read_file(const std::string & path, std::string & out) {
    std::ifstream f(path, std::ios::binary);
    if (!f) {
        return false;
    }
    out.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    return true;
}

static void tts_job_put_u32(std::string & out, uint32_t v) {
    for (int i = 0; i < 4; i++) {
        out.push_back((char) ((v >> (8 * i)) & 0xFF));
    }
}

static void tts_job_put_u64(std::string & out, uint64_t v) {
    for (int i = 0; i < 8; i++) {
        out.push_back((char) ((v >> (8 * i)) & 0xFF));
    }
}

static uint32_t tts_job_get_u32(const unsigned char * p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

static uint64_t tts_job_get_u64(const unsigned char * p) {
    return (uint64_t) tts_job_get_u32(p) | ((uint64_t) tts_job_get_u32(p + 4) << 32);
}

// Reads the lines of one POST .../lines body. "at" and "last" are optional for the caller to use.
static bool tts_job_parse_lines(const std::string &        body,
                                std::vector<tts_request> & lines,
                                int64_t &                  at,
                                bool &                     last,
                                std::string &              err) {
    yyjson_doc * doc = yyjson_read(body.c_str(), body.size(), 0);
    if (!doc) {
        err = "request body is not valid JSON";
        return false;
    }
    yyjson_val * root = yyjson_doc_get_root(doc);
    yyjson_val * arr  = yyjson_is_obj(root) ? yyjson_obj_get(root, "lines") : NULL;
    if (!yyjson_is_arr(arr)) {
        err = "'lines' must be an array of speech requests";
        yyjson_doc_free(doc);
        return false;
    }
    yyjson_val * at_v = yyjson_obj_get(root, "at");
    at                = yyjson_is_int(at_v) ? yyjson_get_sint(at_v) : -1;
    last              = yyjson_is_true(yyjson_obj_get(root, "last"));

    size_t       idx, max;
    yyjson_val * item;
    yyjson_arr_foreach(arr, idx, max, item) {
        tts_request req;
        if (!tts_parse_request_obj(item, req, err)) {
            err = "line " + std::to_string(idx) + ": " + err;
            yyjson_doc_free(doc);
            return false;
        }
        if (req.input.size() > TTS_JOB_MAX_INPUT) {
            err = "line " + std::to_string(idx) + ": the text is too long for one line";
            yyjson_doc_free(doc);
            return false;
        }
        if (req.voice.empty()) {
            err = "line " + std::to_string(idx) + ": 'voice' is needed";
            yyjson_doc_free(doc);
            return false;
        }
        // a job line is made whole and kept; the caller's choice of stream or file does not apply
        req.format = "wav";
        req.model.clear();
        lines.push_back(std::move(req));
    }
    yyjson_doc_free(doc);
    return true;
}

static const char * tts_job_state(const tts_job & job) {
    if (job.stopped.load(std::memory_order_acquire)) {
        return "stopped";
    }
    if (job.next < job.lines.size()) {
        return "working";
    }
    return job.sealed ? "finished" : "waiting";
}

static std::string tts_job_status_json(const tts_job & job) {
    yyjson_mut_doc * doc  = yyjson_mut_doc_new(NULL);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);
    yyjson_mut_obj_add_val(doc, root, "id", yyjson_mut_strcpy(doc, job.id.c_str()));
    yyjson_mut_obj_add_val(doc, root, "title", yyjson_mut_strcpy(doc, job.title.c_str()));
    yyjson_mut_obj_add_uint(doc, root, "total", (uint64_t) job.lines.size());
    yyjson_mut_obj_add_uint(doc, root, "made", (uint64_t) job.next);
    yyjson_mut_obj_add_uint(doc, root, "failed", (uint64_t) job.failed);
    yyjson_mut_obj_add_bool(doc, root, "sealed", job.sealed);
    yyjson_mut_obj_add_str(doc, root, "state", tts_job_state(job));
    yyjson_mut_obj_add_val(doc, root, "problem", yyjson_mut_strcpy(doc, job.problem.c_str()));
    yyjson_mut_obj_add_uint(doc, root, "bytes", job.audio_bytes);
    char *      json = yyjson_mut_write(doc, 0, NULL);
    std::string out  = json ? json : "{}";
    if (json) {
        free(json);
    }
    yyjson_mut_doc_free(doc);
    return out;
}

// Puts a job found on disk back together. False when the folder is not a usable job.
static bool tts_job_load(const tts_backend & be, const std::string & dir, const std::string & id, tts_job & job) {
    std::string head;
    if (!tts_job_read_file(dir + "/title.txt", head)) {
        return false;
    }
    const size_t nl = head.find('\n');
    job.id          = id;
    job.dir         = dir;
    job.title       = head.substr(0, nl);
    job.created     = nl == std::string::npos ? 0 : (int64_t) atoll(head.c_str() + nl + 1);

    std::error_code ec;
    for (const auto & entry : std::filesystem::directory_iterator(dir, ec)) {
        const std::string name = entry.path().filename().string();
        if (name.rfind("voice-", 0) != 0 || name.size() < 12 || name.substr(name.size() - 5) != ".json") {
            continue;
        }
        std::string      body, err;
        tts_voice_upload up;
        if (tts_job_read_file(entry.path().string(), body) && tts_parse_voice_upload(body, up, err) && be.register_voice &&
            be.register_voice(up, err)) {
            job.voices++;
        } else {
            qt_log(QT_LOG_WARN, "[Jobs] %s: a voice could not be restored (%s)", id.c_str(), err.c_str());
        }
    }

    for (int n = 1;; n++) {
        char name[32];
        snprintf(name, sizeof(name), "/lines-%06d.json", n);
        std::string body, err;
        if (!tts_job_read_file(dir + name, body)) {
            break;
        }
        int64_t at   = -1;
        bool    last = false;
        if (!tts_job_parse_lines(body, job.lines, at, last, err)) {
            qt_log(QT_LOG_WARN, "[Jobs] %s: %s could not be read (%s)", id.c_str(), name + 1, err.c_str());
            return false;
        }
        job.line_files = n;
    }
    job.state.assign(job.lines.size(), 0);
    job.offset.assign(job.lines.size(), 0);
    job.nbytes.assign(job.lines.size(), 0);
    job.sealed = std::filesystem::exists(dir + "/sealed", ec);

    // replay what was made: the records are in line order, and each must lie inside the sound file
    uint64_t audio_size = 0;
    if (std::filesystem::exists(dir + "/audio.bin", ec)) {
        audio_size = (uint64_t) std::filesystem::file_size(dir + "/audio.bin", ec);
        if (ec) {
            audio_size = 0;
        }
    }
    std::string done;
    tts_job_read_file(dir + "/done.bin", done);
    size_t good = 0;
    for (size_t pos = 0; pos + 20 <= done.size(); pos += 20) {
        const unsigned char * p     = (const unsigned char *) done.data() + pos;
        const uint32_t        index = tts_job_get_u32(p);
        const uint32_t        flag  = tts_job_get_u32(p + 4);
        const uint64_t        off   = tts_job_get_u64(p + 8);
        const uint32_t        len   = tts_job_get_u32(p + 16);
        if (index != job.next || index >= job.lines.size() || (flag != 1 && flag != 2) || off != job.audio_bytes ||
            off + len > audio_size) {
            break;
        }
        job.state[index]  = (uint8_t) flag;
        job.offset[index] = off;
        job.nbytes[index] = len;
        job.audio_bytes  += len;
        job.next++;
        if (flag == 2) {
            job.failed++;
        }
        good = pos + 20;
    }
    // drop whatever a sudden stop left half written, so the two files agree again
    if (good != done.size()) {
        std::filesystem::resize_file(dir + "/done.bin", good, ec);
    }
    if (audio_size != job.audio_bytes && std::filesystem::exists(dir + "/audio.bin", ec)) {
        std::filesystem::resize_file(dir + "/audio.bin", job.audio_bytes, ec);
    }
    return true;
}

// Writes one made line to the job's files. Called with the jobs mutex held.
static bool tts_job_record(tts_job & job, size_t index, bool ok, const std::string & pcm) {
    const uint32_t len = ok ? (uint32_t) pcm.size() : 0;
    if (len > 0) {
        std::ofstream audio(job.dir + "/audio.bin", std::ios::binary | std::ios::app);
        audio.write(pcm.data(), (std::streamsize) pcm.size());
        audio.flush();
        if (!audio) {
            return false;
        }
    }
    std::string rec;
    tts_job_put_u32(rec, (uint32_t) index);
    tts_job_put_u32(rec, ok ? 1u : 2u);
    tts_job_put_u64(rec, job.audio_bytes);
    tts_job_put_u32(rec, len);
    std::ofstream done(job.dir + "/done.bin", std::ios::binary | std::ios::app);
    done.write(rec.data(), (std::streamsize) rec.size());
    done.flush();
    if (!done) {
        return false;
    }
    job.state[index]  = ok ? 1 : 2;
    job.offset[index] = job.audio_bytes;
    job.nbytes[index] = len;
    job.audio_bytes  += len;
    job.next          = index + 1;
    return true;
}

static std::shared_ptr<tts_job> tts_jobs_next(tts_jobs & jobs) {
    for (auto & job : jobs.order) {
        if (!job->stopped.load(std::memory_order_acquire) && job->next < job->lines.size()) {
            return job;
        }
    }
    return nullptr;
}

static void tts_jobs_work(tts_jobs * jobs, const tts_backend * be) {
    while (!jobs->stop.load(std::memory_order_acquire)) {
        std::shared_ptr<tts_job> job;
        size_t                   index = 0;
        tts_request              req;
        {
            std::unique_lock<std::mutex> lk(jobs->mu);
            jobs->cv.wait_for(lk, std::chrono::milliseconds(500), [&] {
                return jobs->stop.load(std::memory_order_acquire) || tts_jobs_next(*jobs) != nullptr;
            });
            if (jobs->stop.load(std::memory_order_acquire)) {
                break;
            }
            job = tts_jobs_next(*jobs);
            if (!job) {
                continue;
            }
            index = job->next;
            req   = job->lines[index];
        }

        // someone listening right now goes first
        while (!jobs->stop.load(std::memory_order_acquire) && g_tts_live_speech.load(std::memory_order_acquire) > 0) {
            std::this_thread::sleep_for(std::chrono::milliseconds(100));
        }
        if (jobs->stop.load(std::memory_order_acquire)) {
            break;
        }

        std::error_code ec;
        const auto      space = std::filesystem::space(jobs->root, ec);
        if (!ec && space.available < TTS_JOB_MIN_FREE_BYTES) {
            std::lock_guard<std::mutex> lk(jobs->mu);
            job->problem = "this PC's disk is nearly full";
            job->stopped.store(true, std::memory_order_release);
            qt_log(QT_LOG_WARN, "[Jobs] %s stopped: the disk is nearly full", job->id.c_str());
            continue;
        }

        std::string pcm;
        tts_sink    sink = [&](const float * s, int n) {
            if (jobs->stop.load(std::memory_order_acquire) || job->removed.load(std::memory_order_acquire)) {
                return false;
            }
            tts_append_s16le(pcm, s, n);
            return true;
        };
        std::string err;
        const int   rc = be->synthesize(req, sink, err);
        if (jobs->stop.load(std::memory_order_acquire)) {
            break;  // a line cut short by the server closing is made again next time
        }

        std::lock_guard<std::mutex> lk(jobs->mu);
        if (job->removed.load(std::memory_order_acquire)) {
            continue;
        }
        const bool ok = rc == 0 && !pcm.empty();
        if (!tts_job_record(*job, index, ok, pcm)) {
            job->problem = "this PC could not write the job's files";
            job->stopped.store(true, std::memory_order_release);
            continue;
        }
        if (ok) {
            job->fails_in_a_row = 0;
        } else {
            job->failed++;
            qt_log(QT_LOG_WARN, "[Jobs] %s line %zu could not be made: %s", job->id.c_str(), index,
                   err.empty() ? "no sound came out" : err.c_str());
            if (++job->fails_in_a_row >= TTS_JOB_FAILS_IN_A_ROW) {
                job->problem = err.empty() ? "several lines in a row produced no sound" : err;
                job->stopped.store(true, std::memory_order_release);
            }
        }
        if (job->next == job->lines.size() && job->sealed) {
            qt_log(QT_LOG_INFO, "[Jobs] %s finished: %zu lines, %zu could not be made", job->id.c_str(), job->lines.size(),
                   job->failed);
        }
    }
}

// Finds the jobs left on disk and starts the worker. With no folder given, book jobs stay off.
static void tts_jobs_start(tts_jobs & jobs, const tts_backend & be, const std::string & root) {
    if (root.empty()) {
        return;
    }
    std::error_code ec;
    std::filesystem::create_directories(root, ec);
    if (ec) {
        qt_log(QT_LOG_WARN, "[Jobs] the folder %s cannot be used, so book jobs are off", root.c_str());
        return;
    }
#ifndef _WIN32
    // the folder holds book text and sound: for this user only
    std::filesystem::permissions(root, std::filesystem::perms::owner_all, std::filesystem::perm_options::replace, ec);
#endif
    jobs.root = root;

    const int64_t now = tts_job_now();
    for (const auto & entry : std::filesystem::directory_iterator(root, ec)) {
        const std::string id = entry.path().filename().string();
        if (!entry.is_directory() || !tts_job_id_ok(id)) {
            continue;
        }
        auto job = std::make_shared<tts_job>();
        if (!tts_job_load(be, entry.path().string(), id, *job) || now - job->created > TTS_JOB_KEEP_SECONDS) {
            qt_log(QT_LOG_INFO, "[Jobs] removing %s (%s)", id.c_str(), job->created ? "older than 30 days" : "not a whole job");
            std::filesystem::remove_all(entry.path(), ec);
            continue;
        }
        qt_log(QT_LOG_INFO, "[Jobs] %s \"%s\": %zu of %zu lines made", id.c_str(), job->title.c_str(), job->next,
               job->lines.size());
        jobs.by_id[id] = job;
        jobs.order.push_back(job);
    }
    std::sort(jobs.order.begin(), jobs.order.end(),
              [](const std::shared_ptr<tts_job> & a, const std::shared_ptr<tts_job> & b) { return a->created < b->created; });
    jobs.worker = std::thread(tts_jobs_work, &jobs, &be);
}

static void tts_jobs_stop(tts_jobs & jobs) {
    jobs.stop.store(true, std::memory_order_release);
    jobs.cv.notify_all();
    if (jobs.worker.joinable()) {
        jobs.worker.join();
    }
}

static void tts_jobs_routes(httplib::Server & svr, tts_jobs & jobs, const tts_backend & be) {
    static const char * const ONE = R"(/v1/jobs/([0-9a-f]{32}))";

    // every route below starts the same way: book jobs must be on, and the job must exist
    auto find = [&jobs](const httplib::Request & req, httplib::Response & res) -> std::shared_ptr<tts_job> {
        if (jobs.root.empty()) {
            tts_json_error(res, 501, "not_implemented", "this server does not take book jobs");
            return nullptr;
        }
        const std::string id = req.matches.size() > 1 ? req.matches[1].str() : "";
        auto              it = jobs.by_id.find(id);
        if (!tts_job_id_ok(id) || it == jobs.by_id.end()) {
            tts_json_error(res, 404, "not_found", "no such book job");
            return nullptr;
        }
        return it->second;
    };

    svr.Post("/v1/jobs", [&jobs](const httplib::Request & req, httplib::Response & res) {
        if (jobs.root.empty()) {
            tts_json_error(res, 501, "not_implemented", "this server does not take book jobs");
            return;
        }
        std::string  title;
        yyjson_doc * doc = yyjson_read(req.body.c_str(), req.body.size(), 0);
        if (doc) {
            yyjson_val * t = yyjson_obj_get(yyjson_doc_get_root(doc), "title");
            if (yyjson_is_str(t)) {
                title = yyjson_get_str(t);
            }
            yyjson_doc_free(doc);
        }
        if (title.size() > 200) {
            title.resize(200);
        }
        for (char & c : title) {
            if (c == '\n' || c == '\r') {
                c = ' ';
            }
        }
        std::lock_guard<std::mutex> lk(jobs.mu);
        if (jobs.by_id.size() >= TTS_JOB_MAX_JOBS) {
            tts_json_error(res, 429, "too_many_jobs", "this PC already holds as many book jobs as it takes; collect or delete one");
            return;
        }
        auto job     = std::make_shared<tts_job>();
        job->id      = tts_job_new_id();
        job->title   = title;
        job->dir     = jobs.root + "/" + job->id;
        job->created = tts_job_now();
        std::error_code ec;
        std::filesystem::create_directories(job->dir, ec);
        if (ec || !tts_job_write_file(job->dir + "/title.txt", job->title + "\n" + std::to_string(job->created) + "\n")) {
            tts_json_error(res, 500, "server_error", "this PC could not create the job's folder");
            return;
        }
        jobs.by_id[job->id] = job;
        jobs.order.push_back(job);
        qt_log(QT_LOG_INFO, "[Jobs] %s created: \"%s\"", job->id.c_str(), job->title.c_str());
        res.set_content("{\"id\":\"" + job->id + "\"}", "application/json");
    });

    svr.Post(std::string(ONE) + "/voices", [&jobs, &be, find](const httplib::Request & req, httplib::Response & res) {
        tts_voice_upload up;
        std::string      err;
        if (!be.register_voice) {
            tts_json_error(res, 501, "not_implemented", "voice registration not supported by this server");
            return;
        }
        if (!tts_parse_voice_upload(req.body, up, err)) {
            tts_json_error(res, 400, "invalid_request_error", err.c_str());
            return;
        }
        if (!tts_job_voice_name_ok(up.name)) {
            tts_json_error(res, 400, "invalid_request_error", "a job's voice name may hold letters, digits, _ and - only");
            return;
        }
        // extracting a voice takes a while and is the engine's work, so it is done before the lock
        {
            std::lock_guard<std::mutex> lk(jobs.mu);
            auto                        job = find(req, res);
            if (!job) {
                return;
            }
            if (job->voices >= TTS_JOB_MAX_VOICES) {
                tts_json_error(res, 400, "invalid_request_error", "this job already has as many voices as a job takes");
                return;
            }
        }
        if (!be.register_voice(up, err)) {
            tts_json_error(res, 400, "invalid_request_error", err.c_str());
            return;
        }
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (!job) {
            return;
        }
        if (!tts_job_write_file(job->dir + "/voice-" + up.name + ".json", req.body)) {
            tts_json_error(res, 500, "server_error", "this PC could not keep the voice with the job");
            return;
        }
        job->voices++;
        res.set_content("{\"name\":\"" + up.name + "\"}", "application/json");
    });

    svr.Post(std::string(ONE) + "/lines", [&jobs, find](const httplib::Request & req, httplib::Response & res) {
        if (req.body.size() > TTS_JOB_MAX_BATCH_BODY) {
            tts_json_error(res, 413, "invalid_request_error", "too many lines in one request; send them in smaller batches");
            return;
        }
        std::vector<tts_request> lines;
        int64_t                  at   = -1;
        bool                     last = false;
        std::string              err;
        if (!tts_job_parse_lines(req.body, lines, at, last, err)) {
            tts_json_error(res, 400, "invalid_request_error", err.c_str());
            return;
        }
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (!job) {
            return;
        }
        const int64_t total = (int64_t) job->lines.size();
        if (at < 0) {
            at = total;
        }
        // a batch this job already ends with, word for word, is one that was sent twice
        bool have_already = at >= 0 && at + (int64_t) lines.size() == total && !lines.empty();
        for (size_t i = 0; have_already && i < lines.size(); i++) {
            const tts_request & kept = job->lines[(size_t) at + i];
            have_already             = kept.input == lines[i].input && kept.voice == lines[i].voice;
        }
        if (!have_already) {
            if (at != total || job->sealed) {
                tts_json_error(res, 409, "out_of_step",
                               job->sealed ? "this job already has all its lines" : "these lines do not follow the ones this job has");
                return;
            }
            if (job->lines.size() + lines.size() > TTS_JOB_MAX_LINES) {
                tts_json_error(res, 400, "invalid_request_error", "the job would have more lines than a job takes");
                return;
            }
            if (!lines.empty()) {
                char name[32];
                snprintf(name, sizeof(name), "/lines-%06d.json", job->line_files + 1);
                if (!tts_job_write_file(job->dir + name, req.body)) {
                    tts_json_error(res, 500, "server_error", "this PC could not keep the lines");
                    return;
                }
                job->line_files++;
                for (auto & line : lines) {
                    job->lines.push_back(std::move(line));
                }
                job->state.resize(job->lines.size(), 0);
                job->offset.resize(job->lines.size(), 0);
                job->nbytes.resize(job->lines.size(), 0);
            }
        }
        if (last && !job->sealed) {
            if (!tts_job_write_file(job->dir + "/sealed", "1\n")) {
                tts_json_error(res, 500, "server_error", "this PC could not keep the job");
                return;
            }
            job->sealed = true;
            qt_log(QT_LOG_INFO, "[Jobs] %s has all its lines: %zu", job->id.c_str(), job->lines.size());
        }
        jobs.cv.notify_all();
        res.set_content(tts_job_status_json(*job), "application/json");
    });

    svr.Get(ONE, [&jobs, find](const httplib::Request & req, httplib::Response & res) {
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (job) {
            res.set_content(tts_job_status_json(*job), "application/json");
        }
    });

    svr.Get(std::string(ONE) + "/audio", [&jobs, find](const httplib::Request & req, httplib::Response & res) {
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (!job) {
            return;
        }
        size_t from = 0;
        if (req.has_param("from")) {
            from = (size_t) strtoull(req.get_param_value("from").c_str(), NULL, 10);
        }
        std::string   body;
        std::ifstream audio;
        for (size_t i = from; i < job->next && body.size() < TTS_JOB_BUNDLE_BYTES; i++) {
            std::string sound;
            if (job->state[i] == 1 && job->nbytes[i] > 0) {
                if (!audio.is_open()) {
                    audio.open(job->dir + "/audio.bin", std::ios::binary);
                }
                sound.resize(job->nbytes[i]);
                audio.seekg((std::streamoff) job->offset[i]);
                audio.read(&sound[0], (std::streamsize) sound.size());
                if (!audio) {
                    tts_json_error(res, 500, "server_error", "this PC could not read the job's sound");
                    return;
                }
            }
            tts_job_put_u32(body, (uint32_t) i);
            tts_job_put_u32(body, sound.empty() ? 2u : 1u);
            tts_job_put_u32(body, (uint32_t) sound.size());
            body += sound;
        }
        res.set_content(std::move(body), "application/octet-stream");
    });

    svr.Post(std::string(ONE) + "/resume", [&jobs, find](const httplib::Request & req, httplib::Response & res) {
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (!job) {
            return;
        }
        job->problem.clear();
        job->fails_in_a_row = 0;
        job->stopped.store(false, std::memory_order_release);
        jobs.cv.notify_all();
        res.set_content(tts_job_status_json(*job), "application/json");
    });

    svr.Delete(ONE, [&jobs, find](const httplib::Request & req, httplib::Response & res) {
        std::lock_guard<std::mutex> lk(jobs.mu);
        auto                        job = find(req, res);
        if (!job) {
            return;
        }
        job->removed.store(true, std::memory_order_release);
        jobs.by_id.erase(job->id);
        for (size_t i = 0; i < jobs.order.size(); i++) {
            if (jobs.order[i] == job) {
                jobs.order.erase(jobs.order.begin() + (long) i);
                break;
            }
        }
        std::error_code ec;
        std::filesystem::remove_all(job->dir, ec);
        qt_log(QT_LOG_INFO, "[Jobs] %s deleted", job->id.c_str());
        res.set_content("{\"deleted\":true}", "application/json");
    });
}
