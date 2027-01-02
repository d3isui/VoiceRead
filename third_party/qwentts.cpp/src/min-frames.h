#pragma once
// min-frames.h: the shortest a spoken line can be (VoiceRead English fork).
//
// Cloning a voice from a clip and its words, the model sometimes ends a very short line at once:
// a one word line came back as a single frame, 80 ms of sound, which is no word at all. (Measured
// on a phone: lines of 7 to 24 characters came back as 1 to 4 frames, where lines of 40 and more
// were whole.) The model is free to end a line whenever it draws its end-of-speech code, and for a
// line this short it draws it straight away.
//
// The guard is a floor no real reading goes under: the end-of-speech code cannot be drawn until
// the line has about 0.4 frames for each letter or digit, and never fewer than 3 frames (a quarter
// of a second) for a line that has any. Ordinary speech is about one frame a letter, so a line
// spoken properly is well past the floor by itself and is not changed by it.

#include <cstddef>

static inline int qt_min_frames_for_text(const char * text) {
    if (!text) {
        return 0;
    }
    // count what is spoken: letters and digits, and every character beyond ASCII (one per code point)
    int spoken = 0;
    for (const unsigned char * p = (const unsigned char *) text; *p; p++) {
        const unsigned char c = *p;
        if (c < 0x80) {
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                spoken++;
            }
        } else if ((c & 0xC0) != 0x80) {
            spoken++;
        }
    }
    if (spoken == 0) {
        return 0;
    }
    int frames = (spoken * 2 + 4) / 5;  // 0.4 a character, rounded
    if (frames < 3) {
        frames = 3;
    }
    if (frames > 400) {
        frames = 400;
    }
    return frames;
}
