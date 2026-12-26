// English fork: JNI bridge for compressed storage of cached speech (see vro_codec.h).
// Lives in its own small library so the app's main process can use it without
// loading the speech engine.
#include "vro_codec.h"

#include <jni.h>

#include <vector>

extern "C" {

// Returns the encoded file, or null when the audio cannot be encoded.
JNIEXPORT jbyteArray JNICALL Java_com_voiceread_tts_OpusCodec_nativeEncode(JNIEnv *   env,
                                                                            jobject /*thiz*/,
                                                                            jfloatArray pcm,
                                                                            jint        sample_rate,
                                                                            jint        bitrate) {
    if (!pcm) {
        return nullptr;
    }
    const jsize n = env->GetArrayLength(pcm);
    if (n <= 0) {
        return nullptr;
    }
    std::vector<float> in((size_t) n);
    env->GetFloatArrayRegion(pcm, 0, n, in.data());
    std::vector<uint8_t> out;
    if (!vro::encode(in.data(), (int) n, (int) sample_rate, (int) bitrate, out) || out.empty()) {
        return nullptr;
    }
    jbyteArray result = env->NewByteArray((jsize) out.size());
    if (!result) {
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, (jsize) out.size(), (const jbyte *) out.data());
    return result;
}

// Returns the decoded audio, or null when the bytes are not a complete file.
JNIEXPORT jfloatArray JNICALL Java_com_voiceread_tts_OpusCodec_nativeDecode(JNIEnv * env,
                                                                             jobject /*thiz*/,
                                                                             jbyteArray data) {
    if (!data) {
        return nullptr;
    }
    const jsize n = env->GetArrayLength(data);
    if (n <= 0) {
        return nullptr;
    }
    std::vector<uint8_t> in((size_t) n);
    env->GetByteArrayRegion(data, 0, n, (jbyte *) in.data());
    std::vector<float> pcm;
    int                rate = 0;
    if (!vro::decode(in.data(), in.size(), pcm, rate) || pcm.empty()) {
        return nullptr;
    }
    jfloatArray result = env->NewFloatArray((jsize) pcm.size());
    if (!result) {
        return nullptr;
    }
    env->SetFloatArrayRegion(result, 0, (jsize) pcm.size(), pcm.data());
    return result;
}

}  // extern "C"
