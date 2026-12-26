package com.lite.yt480;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/**
 * Giao diện cho box cũ: thanh nút và con trỏ do Android vẽ, hoạt động kể cả khi script trong trang bị lỗi.
 */
class TvSimple {
    private final WebView web;
    private final LinearLayout bar;
    private final View cursor;
    private final String js;
    private final String maxQ;
    private final Handler ui = new Handler();
    private final int barH, size;
    private float x = -1, y = -1;
    private boolean fullscreen = false;
    /** Kết quả lần chạy script gần nhất, hiện trong Cài đặt để chẩn đoán. */
    String status = "chưa chạy";

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            inject();
            ui.postDelayed(this, 2000);
        }
    };

    TvSimple(Activity a, FrameLayout root, WebView w, String script, String quality) {
        web = w;
        js = script;
        maxQ = quality;
        float d = a.getResources().getDisplayMetrics().density;
        barH = (int) (48 * d);
        size = (int) (28 * d);

        ((FrameLayout.LayoutParams) web.getLayoutParams()).topMargin = barH;

        bar = new LinearLayout(a);
        bar.setBackgroundColor(Color.rgb(24, 24, 24));
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barH));

        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path arrow = new Path();
        arrow.moveTo(0, 0);
        arrow.lineTo(0, size * 0.9f);
        arrow.lineTo(size * 0.25f, size * 0.68f);
        arrow.lineTo(size * 0.65f, size * 0.65f);
        arrow.close();
        cursor = new View(a) {
            @Override
            protected void onDraw(Canvas c) {
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(Color.YELLOW);
                c.drawPath(arrow, fill);
                fill.setStyle(Paint.Style.STROKE);
                fill.setStrokeWidth(3);
                fill.setColor(Color.BLACK);
                c.drawPath(arrow, fill);
            }
        };
        root.addView(cursor, new FrameLayout.LayoutParams(size, size));
    }

    void addButton(String text, View.OnClickListener l) {
        Button b = new Button(bar.getContext());
        b.setText(text);
        b.setFocusable(false);
        b.setOnClickListener(l);
        bar.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    void start() {
        stop();
        ui.post(loop);
    }

    void stop() {
        ui.removeCallbacks(loop);
    }

    void inject() {
        web.evaluateJavascript(js + "('" + maxQ + "')", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                status = v == null || "null".equals(v) ? "lỗi" : v.replace("\"", "");
                setFullscreen("fs".equals(status));
            }
        });
    }

    private void setFullscreen(boolean on) {
        if (on == fullscreen) return;
        fullscreen = on;
        bar.setVisibility(on ? View.GONE : View.VISIBLE);
        cursor.setVisibility(on ? View.GONE : View.VISIBLE);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) web.getLayoutParams();
        p.topMargin = on ? 0 : barH;
        web.setLayoutParams(p);
    }

    private void video(String action) {
        web.evaluateJavascript("(function(){var v=document.getElementsByTagName('video')[0];if(v){" + action + "}})()", null);
    }

    /** Trả về true nếu đã xử lý phím. */
    boolean key(KeyEvent e) {
        int k = e.getKeyCode();
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER
                || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A;
        boolean playKey = k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        boolean left = k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_MEDIA_REWIND;
        boolean right = k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
        boolean up = k == KeyEvent.KEYCODE_DPAD_UP, down = k == KeyEvent.KEYCODE_DPAD_DOWN;
        if (!(ok || playKey || left || right || up || down)) return false;
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;

        if (fullscreen || playKey) {
            if (ok || playKey) video("if(v.paused)v.play();else v.pause();");
            else if (left) video("v.currentTime-=10;");
            else if (right) video("v.currentTime+=10;");
            return true;
        }
        if (ok) {
            if (e.getRepeatCount() == 0) click();
            return true;
        }
        move(left ? -1 : right ? 1 : 0, up ? -1 : down ? 1 : 0, e.getRepeatCount());
        return true;
    }

    private void move(int dx, int dy, int repeat) {
        View root = (View) cursor.getParent();
        int w = root.getWidth(), h = root.getHeight();
        if (x < 0) {
            x = w / 2f;
            y = h / 2f;
        }
        float step = w / 40f * (1 + Math.min(repeat, 8) / 3f);
        x = Math.max(0, Math.min(w - 4, x + dx * step));
        float ny = y + dy * step;
        // Chạm mép trên/dưới thì cuộn trang
        if (ny > h - size) web.scrollBy(0, h / 4);
        else if (dy < 0 && ny < barH && web.getScrollY() > 0) {
            web.scrollBy(0, -Math.min(h / 4, web.getScrollY()));
            ny = y;
        }
        y = Math.max(0, Math.min(h - size, ny));
        cursor.setTranslationX(x);
        cursor.setTranslationY(y);
    }

    private void click() {
        if (x < 0) {
            move(0, 0, 0);
            return;
        }
        if (y < barH) {
            int i = (int) (x * bar.getChildCount() / bar.getWidth());
            if (i >= 0 && i < bar.getChildCount()) bar.getChildAt(i).performClick();
            return;
        }
        long t = SystemClock.uptimeMillis();
        MotionEvent a = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y - barH, 0);
        MotionEvent b = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y - barH, 0);
        web.dispatchTouchEvent(a);
        web.dispatchTouchEvent(b);
        a.recycle();
        b.recycle();
    }
}
