package com.gs8.navtbox;

import android.app.Activity;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;

/**
 * Полноэкранное окно с видимой поверхностью для AA-карты Yango. Отдаём её поверхность
 * хосту (YangoHost.updateDisplaySurface) — навигатор рисует сюда свою автомобильную карту.
 * Жесты (тап/скролл/флинг/зум) пробрасываем обратно в навигатор — карта управляема.
 */
public class NavSurfaceActivity extends Activity implements SurfaceHolder.Callback {

    private GestureDetector mGd;
    private ScaleGestureDetector mSgd;
    private int mDpi = 160;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        mDpi = dm.densityDpi;

        SurfaceView sv = new SurfaceView(this);
        sv.getHolder().addCallback(this);
        setContentView(sv);

        mGd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(MotionEvent e) { YangoHost.fwdClick(e.getX(), e.getY()); return true; }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) { YangoHost.fwdScroll(dx, dy); return true; }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) { YangoHost.fwdFling(vx, vy); return true; }
        });
        mSgd = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) { YangoHost.fwdScale(d.getFocusX(), d.getFocusY(), d.getScaleFactor()); return true; }
        });
        sv.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                mSgd.onTouchEvent(e);
                mGd.onTouchEvent(e);
                return true;
            }
        });
    }

    @Override public void surfaceCreated(SurfaceHolder h) {}
    @Override public void surfaceChanged(SurfaceHolder h, int fmt, int w, int ht) {
        YangoHost.updateDisplaySurface(h.getSurface(), w, ht, mDpi);
    }
    @Override public void surfaceDestroyed(SurfaceHolder h) {
        YangoHost.updateDisplaySurface(null, 0, 0, 0);
    }
}
