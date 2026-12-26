#pragma once
// English fork: compressed storage for cached speech ("VRO" = VoiceRead Opus).
//
// One cached line is one small file: a header, then the Opus packets with their
// lengths. Encoding and decoding are exact about length and position: the
// decoder returns precisely as many samples as went in, lined up with the
// original, so lines still join without gaps or clicks.
//
//   bytes 0..3    "VRO1"
//   u32           sample rate (8000, 12000, 16000, 24000 or 48000)
//   u32           number of samples in the original audio
//   u16           samples to drop from the start after decoding (encoder look-ahead)
//   u16           samples per packet
//   u32           number of packets
//   per packet    u16 length, then that many bytes
//
// All integers little endian. Mono only.

#include <opus.h>

#include <cstdint>
#include <cstring>
#include <vector>

namespace vro {

static const char MAGIC[4]            = { 'V', 'R', 'O', '1' };
static const int  HEADER_BYTES        = 20;
static const int  MAX_PACKET_BYTES    = 1500;
static const uint32_t MAX_SAMPLES     = 48000u * 60u * 30u;  // half an hour of one line is far beyond any real use

static inline void put_u16(std::vector<uint8_t> & out, uint32_t v) {
    out.push_back((uint8_t) (v & 0xff));
    out.push_back((uint8_t) ((v >> 8) & 0xff));
}
static inline void put_u32(std::vector<uint8_t> & out, uint32_t v) {
    put_u16(out, v & 0xffff);
    put_u16(out, (v >> 16) & 0xffff);
}
static inline uint32_t get_u16(const uint8_t * p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8);
}
static inline uint32_t get_u32(const uint8_t * p) {
    return get_u16(p) | (get_u16(p + 2) << 16);
}

static inline bool rate_ok(int sample_rate) {
    return sample_rate == 8000 || sample_rate == 12000 || sample_rate == 16000 || sample_rate == 24000 ||
           sample_rate == 48000;
}

// Encodes mono float audio. Returns false (and leaves out empty) when the
// sample rate is not one Opus takes or the encoder cannot be made.
static bool encode(const float * pcm, int n_samples, int sample_rate, int bitrate, std::vector<uint8_t> & out) {
    out.clear();
    if (!pcm || n_samples <= 0 || (uint32_t) n_samples > MAX_SAMPLES || !rate_ok(sample_rate)) {
        return false;
    }
    int           err = 0;
    OpusEncoder * enc = opus_encoder_create(sample_rate, 1, OPUS_APPLICATION_AUDIO, &err);
    if (err != OPUS_OK || !enc) {
        return false;
    }
    opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrate));
    opus_encoder_ctl(enc, OPUS_SET_VBR(1));
    opus_encoder_ctl(enc, OPUS_SET_VBR_CONSTRAINT(0));  // spend little on pauses, more where the voice needs it
    opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(9));
    opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    opus_int32 lookahead = 0;
    opus_encoder_ctl(enc, OPUS_GET_LOOKAHEAD(&lookahead));

    const int frame = sample_rate / 50;  // 20 ms
    // The decoder's output is delayed by the look-ahead, so that many extra
    // samples of silence go in at the end to push the last real samples out.
    const int64_t total_in = (int64_t) n_samples + lookahead;
    const int     packets  = (int) ((total_in + frame - 1) / frame);

    out.reserve((size_t) HEADER_BYTES + (size_t) packets * 96);
    out.insert(out.end(), MAGIC, MAGIC + 4);
    put_u32(out, (uint32_t) sample_rate);
    put_u32(out, (uint32_t) n_samples);
    put_u16(out, (uint32_t) lookahead);
    put_u16(out, (uint32_t) frame);
    put_u32(out, (uint32_t) packets);

    std::vector<float> buf((size_t) frame);
    unsigned char      packet[MAX_PACKET_BYTES];
    bool               ok = true;
    for (int i = 0; i < packets; i++) {
        const int64_t start = (int64_t) i * frame;
        for (int k = 0; k < frame; k++) {
            const int64_t at = start + k;
            float         v  = at < n_samples ? pcm[at] : 0.0f;
            if (!(v == v)) {
                v = 0.0f;  // NaN
            }
            buf[(size_t) k] = v > 1.0f ? 1.0f : (v < -1.0f ? -1.0f : v);
        }
        const opus_int32 len = opus_encode_float(enc, buf.data(), frame, packet, MAX_PACKET_BYTES);
        if (len < 0 || len > MAX_PACKET_BYTES) {
            ok = false;
            break;
        }
        put_u16(out, (uint32_t) len);
        out.insert(out.end(), packet, packet + len);
    }
    opus_encoder_destroy(enc);
    if (!ok) {
        out.clear();
    }
    return ok;
}

// Decodes a file made by encode(). Returns false on anything that is not a
// complete, well formed file; never reads outside data[0..size).
static bool decode(const uint8_t * data, size_t size, std::vector<float> & pcm, int & sample_rate) {
    pcm.clear();
    sample_rate = 0;
    if (!data || size < (size_t) HEADER_BYTES || std::memcmp(data, MAGIC, 4) != 0) {
        return false;
    }
    const uint32_t rate     = get_u32(data + 4);
    const uint32_t n        = get_u32(data + 8);
    const uint32_t pre_skip = get_u16(data + 12);
    const uint32_t frame    = get_u16(data + 14);
    const uint32_t packets  = get_u32(data + 16);
    if (!rate_ok((int) rate) || n == 0 || n > MAX_SAMPLES || frame != rate / 50) {
        return false;
    }
    // the packets must cover the audio plus what is dropped from the start
    const uint64_t decoded_total = (uint64_t) packets * frame;
    if (packets == 0 || decoded_total < (uint64_t) n + pre_skip || decoded_total > (uint64_t) n + pre_skip + frame) {
        return false;
    }
    int           err = 0;
    OpusDecoder * dec = opus_decoder_create((opus_int32) rate, 1, &err);
    if (err != OPUS_OK || !dec) {
        return false;
    }
    pcm.resize((size_t) n);
    std::vector<float> buf((size_t) frame);
    size_t             pos     = (size_t) HEADER_BYTES;
    uint64_t           written = 0;  // position in the decoded stream
    bool               ok      = true;
    for (uint32_t i = 0; i < packets; i++) {
        if (pos + 2 > size) {
            ok = false;
            break;
        }
        const uint32_t len = get_u16(data + pos);
        pos += 2;
        if (len > (uint32_t) MAX_PACKET_BYTES || pos + len > size) {
            ok = false;
            break;
        }
        const int got = opus_decode_float(dec, data + pos, (opus_int32) len, buf.data(), (int) frame, 0);
        pos += len;
        if (got != (int) frame) {
            ok = false;
            break;
        }
        for (uint32_t k = 0; k < frame; k++, written++) {
            if (written >= pre_skip && written - pre_skip < n) {
                pcm[(size_t) (written - pre_skip)] = buf[k];
            }
        }
    }
    opus_decoder_destroy(dec);
    if (!ok) {
        pcm.clear();
        return false;
    }
    sample_rate = (int) rate;
    return true;
}

}  // namespace vro
