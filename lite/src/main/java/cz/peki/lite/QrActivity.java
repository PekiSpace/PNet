package cz.peki.lite;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Čtečka QR kódů: náhled kamery a rozpoznání přímo v telefonu (knihovna ZXing, nic se nikam neposílá).
 * Výsledek vrátí jako extra „text“.
 */
@SuppressWarnings("deprecation")
public class QrActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int REQ_CAMERA = 1;
    private Camera camera;
    private SurfaceView surface;
    private HandlerThread worker;
    private Handler decoder;
    private volatile boolean busy, done;
    private final MultiFormatReader reader = new MultiFormatReader();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        root.addView(new Frame(this), new FrameLayout.LayoutParams(-1, -1));
        TextView hint = Ui.text(this, "Namiř na QR kód", 16, Ui.TEXT);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        hl.bottomMargin = Ui.dp(this, 120);
        root.addView(hint, hl);
        TextView close = Ui.text(this, "Zavřít", 16, Ui.TEXT);
        close.setGravity(Gravity.CENTER);
        close.setBackground(Ui.edged(this, Ui.RAL7021, Ui.dp(this, 22)));
        close.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Ui.dp(this, 140), Ui.dp(this, 46), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cl.bottomMargin = Ui.dp(this, 48);
        root.addView(close, cl);
        setContentView(root);
        surface.getHolder().addCallback(this);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req != REQ_CAMERA) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) {
            if (surface.getHolder().getSurface().isValid()) start(surface.getHolder());
        } else {
            Toast.makeText(this, "Bez kamery QR kód nepřečtu", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        worker = new HandlerThread("qr");
        worker.start();
        decoder = new Handler(worker.getLooper());
        if (surface.getHolder().getSurface().isValid()) start(surface.getHolder());
    }

    @Override
    protected void onPause() {
        stop();
        if (worker != null) worker.quitSafely();
        super.onPause();
    }

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        start(h);
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        stop();
    }

    private void start(SurfaceHolder h) {
        if (camera != null || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int id = 0;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                    id = i;
                    break;
                }
            }
            Camera.getCameraInfo(id, info);
            camera = Camera.open(id);
            int rot = getWindowManager().getDefaultDisplay().getRotation();
            int deg = rot == Surface.ROTATION_90 ? 90 : rot == Surface.ROTATION_180 ? 180 : rot == Surface.ROTATION_270 ? 270 : 0;
            camera.setDisplayOrientation((info.orientation - deg + 360) % 360);
            Camera.Parameters p = camera.getParameters();
            if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            } else if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            // náhled kolem 1280×720 stačí a dekóduje se rychle
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) {
                if (s.width * s.height <= 1280 * 720 && (best == null || s.width * s.height > best.width * best.height)) best = s;
            }
            if (best != null) p.setPreviewSize(best.width, best.height);
            camera.setParameters(p);
            camera.setPreviewDisplay(h);
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            stop();
            Toast.makeText(this, "Kamera nejde spustit", Toast.LENGTH_SHORT).show();
        }
    }

    private void stop() {
        if (camera == null) return;
        try {
            camera.setPreviewCallback(null);
            camera.stopPreview();
            camera.release();
        } catch (Exception ignored) {
        }
        camera = null;
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        if (busy || done || decoder == null) return;
        Camera.Size size;
        try {
            size = cam.getParameters().getPreviewSize();
        } catch (Exception e) {
            return;
        }
        busy = true;
        int w = size.width, h = size.height;
        decoder.post(() -> {
            try {
                PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
                Result r = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(src)));
                if (r != null && r.getText() != null && !done) {
                    done = true;
                    String text = r.getText();
                    runOnUiThread(() -> {
                        setResult(RESULT_OK, new Intent().putExtra("text", text));
                        finish();
                    });
                }
            } catch (Exception ignored) {
            } finally {
                reader.reset();
                busy = false;
            }
        });
    }

    /** Ztmavení kolem čtverce, do kterého se míří. */
    private static final class Frame extends View {
        private final Paint dim = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG);

        Frame(Activity a) {
            super(a);
            dim.setColor(0x99000000);
            line.setColor(0xFFFFFFFF);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(Ui.dp(a, 2));
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) * 0.7f;
            float l = (getWidth() - s) / 2, t = (getHeight() - s) / 2.4f;
            c.drawRect(0, 0, getWidth(), t, dim);
            c.drawRect(0, t + s, getWidth(), getHeight(), dim);
            c.drawRect(0, t, l, t + s, dim);
            c.drawRect(l + s, t, getWidth(), t + s, dim);
            c.drawRoundRect(new RectF(l, t, l + s, t + s), Ui.dp(getContext(), 18), Ui.dp(getContext(), 18), line);
        }
    }
}
