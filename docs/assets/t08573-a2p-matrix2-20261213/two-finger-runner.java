package t08573.test;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

public class Runner extends Instrumentation {
    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private static MotionEvent make(int action, int count, float[] xs, float[] ys, long down, long time) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = xs[i];
            coords[i].y = ys[i];
            coords[i].pressure = 1.0f;
            coords[i].size = 1.0f;
        }
        return MotionEvent.obtain(down, time, action, count, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            UiAutomation ua = getUiAutomation();
            long down = SystemClock.uptimeMillis();
            long t = down;
            float x1 = 1500, x2 = 1800, yStart = 950, yEnd = 450;
            float[] xs1 = {x1}; float[] ys1 = {yStart};
            ua.injectInputEvent(make(MotionEvent.ACTION_DOWN, 1, xs1, ys1, down, t), true);
            Thread.sleep(50);
            t = SystemClock.uptimeMillis();
            float[] xs2 = {x1, x2}; float[] ys2 = {yStart, yStart};
            ua.injectInputEvent(make(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, xs2, ys2, down, t), true);
            int steps = 30;
            for (int i = 1; i <= steps; i++) {
                Thread.sleep(16);
                t = SystemClock.uptimeMillis();
                float y = yStart + (yEnd - yStart) * i / steps;
                float[] xs = {x1, x2}; float[] ys = {y, y};
                ua.injectInputEvent(make(MotionEvent.ACTION_MOVE, 2, xs, ys, down, t), true);
            }
            t = SystemClock.uptimeMillis();
            ua.injectInputEvent(make(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, xs2, new float[]{yEnd, yEnd}, down, t), true);
            Thread.sleep(30);
            t = SystemClock.uptimeMillis();
            float[] xsUp = {x1}; float[] ysUp = {yEnd};
            ua.injectInputEvent(make(MotionEvent.ACTION_UP, 1, xsUp, ysUp, down, t), true);
            result.putString("result", "two-finger scroll injected");
            finish(0, result);
        } catch (Throwable e) {
            result.putString("result", e.toString());
            finish(1, result);
        }
    }
}

