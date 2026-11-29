package com.munim.freeform;

import android.view.MotionEvent;
import android.view.Surface;

// Runs inside the Shizuku user service process (shell privileges).
interface IFreeformService {
    // Reserved by Shizuku: called when the service is replaced or removed.
    void destroy() = 16777114;

    void exit() = 1;

    // Creates a virtual display that renders into the given surface. Returns the display id.
    int createDisplay(String name, int width, int height, int dpi, in Surface surface) = 2;

    void resizeDisplay(int displayId, int width, int height, int dpi) = 3;

    void releaseDisplay(int displayId) = 4;

    // Starts an activity ("package/class") on the display. Returns the output of "am start".
    String startApp(String component, int displayId) = 5;

    oneway void injectMotion(in MotionEvent event, int displayId) = 6;

    oneway void injectKey(int keyCode, int displayId) = 7;
}
