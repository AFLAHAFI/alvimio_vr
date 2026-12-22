package com.alvimio.vision;

import android.view.Surface;

/** Runs with shell rights through Shizuku. Only shows and controls apps on our own hidden display. */
interface IPhoneService {
    void destroy() = 16777114;
    int open(in Surface surface, int w, int h, int dpi) = 1;
    String launch(String component) = 2;
    void touch(int action, float x, float y) = 3;
    void key(int code) = 4;
    boolean text(String s) = 5;
    void close() = 6;
}
