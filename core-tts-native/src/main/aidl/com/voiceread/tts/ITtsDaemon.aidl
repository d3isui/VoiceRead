package com.voiceread.tts;

import com.voiceread.tts.ITtsStreamCallback;

interface ITtsDaemon {
    boolean ensureModelLoaded(String talkerGgufPath, String codecGgufPath);
    boolean ensureFastModelLoaded(String fastModelDir);
    boolean ensureCustomVitsLoaded(String modelDir, String engineType);
    int getActiveSampleRate();
    boolean extractVoiceLatents(String refWav24kPath, String outSpkEmbPath, String outRefCodesPath);
    void synthesizeStream(
        String text,
        String langCode,
        String spkEmbPath,
        String refCodesPath,
        String refText,
        String fallbackWav24kPath,
        int maxTokens,
        float repPenalty,
        ITtsStreamCallback callback
    );
    void synthesizeStreamWithSpeed(
        String text,
        String langCode,
        String spkEmbPath,
        String refCodesPath,
        String refText,
        String fallbackWav24kPath,
        int maxTokens,
        float repPenalty,
        float speed,
        ITtsStreamCallback callback
    );
    void synthesizeStreamWithSpeedAndSpeaker(
        String text,
        String langCode,
        String spkEmbPath,
        String refCodesPath,
        String refText,
        String fallbackWav24kPath,
        int maxTokens,
        float repPenalty,
        float speed,
        int speakerId,
        ITtsStreamCallback callback
    );
    int getActiveSpeakerCount();
    boolean isBertCustomVitsActive();
    void cancelCurrent();
    void releaseAndKill();
    String getLastError();
    String getEngineInfo();
    boolean ensureRemoteLoaded(String address, String pairingCode);
    // English fork: how freely the voice is sampled (its temperature) for the lines made from now on
    void setExpression(float temperature);
    // English fork: where the time of the last line went (the phone's Qwen engine only; empty otherwise)
    String lastPerf();
}
