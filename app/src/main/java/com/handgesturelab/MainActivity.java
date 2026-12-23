package com.handgesturelab;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Size;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.Button;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.graphics.Color;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Rebuild after restoring the previous silver-ring detection thresholds.
public class MainActivity extends AppCompatActivity {
    private static final int CAMERA_REQUEST = 7;
    private PreviewView previewView;
    private HandOverlay overlay;
    private TextView statusText;
    private LinearLayout gatePanel;
    private TextView gateStatusText;
    private Button gateButton;
    private volatile boolean precheckComplete = false;
    private boolean gateHandSeen = false;
    private int ringStableFrames = 0;
    private String lastGateMessage = "";
    private HandLandmarker landmarker;
    private ExecutorService cameraExecutor;
    // Reuse one camera-frame bitmap instead of allocating and recycling it on every frame.
    private Bitmap reusableBitmap;
    private int[] clahePixels;
    private int cachedRotationDegrees = -1;
    private ImageProcessingOptions cachedImageOptions;

    private boolean keepScreenAwake = false;
    private boolean fistsArmed = false;
    private boolean rectangleVisible = false;
    private int fistStableFrames = 0;
    private int openStableFrames = 0;
    private static final int GESTURE_STABLE_FRAMES = 6;
    private volatile boolean frontCamera = false;
    private ProcessCameraProvider cameraProvider;
    private Preview cameraPreview;
    private ImageAnalysis cameraAnalysis;
    private GestureDetector swipeDetector;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        cameraExecutor = Executors.newSingleThreadExecutor();
        buildScreen();
        askKeepScreenAwakeOnce();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) startCamera();
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
    }

    private void buildScreen() {
        // Keep status updates available internally, but show no text over or below the camera.
        statusText = new TextView(this);

        FrameHolder holder = new FrameHolder(this);
        holder.setBackgroundColor(Color.BLACK);

        // Keep the actual camera viewport at portrait 3:4, centered on screen.
        AspectFrame cameraFrame = new AspectFrame(this);
        cameraFrame.setBackgroundColor(Color.BLACK);
        android.widget.FrameLayout.LayoutParams cameraFrameParams =
                new android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        holder.addView(cameraFrame, cameraFrameParams);

        previewView = new PreviewView(this);
        previewView.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        cameraFrame.addView(previewView, new ViewGroup.LayoutParams(-1, -1));

        overlay = new HandOverlay(this);
        cameraFrame.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
        swipeDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onFling(MotionEvent start, MotionEvent end, float velocityX, float velocityY) {
                float dx = end.getX() - start.getX();
                float dy = end.getY() - start.getY();
                if (Math.abs(dy) > dp(70) && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                    switchCamera();
                    return true;
                }
                return false;
            }
        });
        overlay.setOnTouchListener((view, event) -> {
            swipeDetector.onTouchEvent(event);
            return true;
        });

        // Initial hand-and-ring confirmation gate. The hand detector enables the
        // button; the user visually confirms the silver ring before the scan begins.
        gatePanel = new LinearLayout(this);
        gatePanel.setOrientation(LinearLayout.VERTICAL);
        gatePanel.setPadding(dp(22), dp(20), dp(22), dp(20));
        GradientDrawable gateBackground = new GradientDrawable();
        gateBackground.setColor(0xEE171522);
        gateBackground.setCornerRadius(dp(22));
        gatePanel.setBackground(gateBackground);

        TextView gateTitle = new TextView(this);
        gateTitle.setText("بررسی دست و انگشتر");
        gateTitle.setTextColor(Color.WHITE);
        gateTitle.setTextSize(21);
        gateTitle.setGravity(Gravity.CENTER);
        gatePanel.addView(gateTitle, new LinearLayout.LayoutParams(-1, -2));

        TextView gateDescription = new TextView(this);
        gateDescription.setText("دست راستت را جلوی دوربین بگیر؛ انگشتر نقره‌ای باید در انگشت حلقه، کنار انگشت کوچک باشد. بعد از بررسی، شروع اسکن را بزن.");
        gateDescription.setTextColor(0xFFE0DDEB);
        gateDescription.setTextSize(14);
        gateDescription.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams descriptionParams = new LinearLayout.LayoutParams(-1, -2);
        descriptionParams.topMargin = dp(10);
        gatePanel.addView(gateDescription, descriptionParams);

        gateStatusText = new TextView(this);
        gateStatusText.setText("دست راست و انگشتر نقره‌ای را روبه‌روی دوربین بگیر...");
        gateStatusText.setTextColor(0xFFFFD66B);
        gateStatusText.setTextSize(14);
        gateStatusText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = dp(12);
        gatePanel.addView(gateStatusText, statusParams);

        // The scan starts automatically after a stable silver-ring detection.
        gateButton = new Button(this);
        gateButton.setVisibility(android.view.View.GONE);

        android.widget.FrameLayout.LayoutParams gateParams =
                new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        gateParams.setMargins(dp(14), 0, dp(14), dp(18));
        // Keep the ring precheck logic, but do not display its text panel.
        gatePanel.setVisibility(android.view.View.GONE);
        holder.addView(gatePanel, gateParams);

        keepScreenAwake = getPreferences(MODE_PRIVATE).getBoolean("keep_screen_awake", false);
        if (keepScreenAwake) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        setContentView(holder);
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }


    private void askKeepScreenAwakeOnce() {
        android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        if (prefs.contains("keep_screen_awake")) return;

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("روشن ماندن صفحه")
                .setMessage("می‌خواهی هنگام استفاده از برنامه، صفحه گوشی خاموش نشود؟")
                .setPositiveButton("بله", (dialog, which) -> {
                    prefs.edit().putBoolean("keep_screen_awake", true).apply();
                    keepScreenAwake = true;
                    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                })
                .setNegativeButton("خیر", (dialog, which) -> {
                    prefs.edit().putBoolean("keep_screen_awake", false).apply();
                    keepScreenAwake = false;
                    getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                })
                .setOnCancelListener(dialog ->
                        prefs.edit().putBoolean("keep_screen_awake", false).apply())
                .show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private static class FrameHolder extends android.widget.FrameLayout {
        FrameHolder(android.content.Context c) { super(c); }
    }

    // Measures the camera viewport to an exact portrait 3:4 ratio and centers it.
    private static class AspectFrame extends android.widget.FrameLayout {
        AspectFrame(android.content.Context c) { super(c); }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int availableWidth = MeasureSpec.getSize(widthMeasureSpec);
            int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
            int width = Math.min(availableWidth, availableHeight * 3 / 4);
            int height = width * 4 / 3;
            if (height > availableHeight) {
                height = availableHeight;
                width = height * 3 / 4;
            }
            int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            int exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            super.onMeasure(exactWidth, exactHeight);
            setMeasuredDimension(width, height);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_REQUEST && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else statusText.setText("دسترسی دوربین داده نشد.");
    }

    private void startCamera() {
        try {
            // Try GPU acceleration first; fall back to CPU if this device/runtime cannot initialize it.
            // Trigger build after correcting the MediaPipe delegate import.
            // Build trigger for the GPU delegate test.
            try {
                BaseOptions gpuBase = BaseOptions.builder()
                        .setModelAssetPath("hand_landmarker.task")
                        .setDelegate(Delegate.GPU)
                        .build();
                HandLandmarker.HandLandmarkerOptions gpuOptions = HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(gpuBase)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(2)
                        .build();
                landmarker = HandLandmarker.createFromOptions(this, gpuOptions);
            } catch (Exception gpuError) {
                BaseOptions cpuBase = BaseOptions.builder()
                        .setModelAssetPath("hand_landmarker.task")
                        .setDelegate(Delegate.CPU)
                        .build();
                HandLandmarker.HandLandmarkerOptions cpuOptions = HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(cpuBase)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(2)
                        .build();
                landmarker = HandLandmarker.createFromOptions(this, cpuOptions);
            }
        } catch (Exception e) {
            statusText.setText("مدل تشخیص بارگذاری نشد.");
            return;
        }

        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                cameraProvider = provider;
                // Preview use case is created in bindSelectedCamera() so the front
                // camera can request a higher preview resolution without changing analysis.
                cameraPreview = null;

                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(640, 480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();

                analysis.setAnalyzer(cameraExecutor, this::analyze);
                cameraAnalysis = analysis;
                bindSelectedCamera();
                statusText.setText("دوربین فعال؛ دست را نشان بده.");
            } catch (Exception e) {
                statusText.setText("راه‌اندازی دوربین ناموفق بود.");
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindSelectedCamera() {
        if (cameraProvider == null || cameraAnalysis == null) return;
        cameraProvider.unbindAll();

        CameraSelector selector = frontCamera
                ? CameraSelector.DEFAULT_FRONT_CAMERA
                : CameraSelector.DEFAULT_BACK_CAMERA;

        // Request a higher 4:3 preview stream from the selfie camera.
        // Keep the analysis stream at 640x480 to preserve hand-tracking speed.
        Size previewSize = frontCamera
                ? new Size(1280, 960)
                : new Size(640, 480);

        cameraPreview = new Preview.Builder()
                .setTargetResolution(previewSize)
                .build();
        cameraPreview.setSurfaceProvider(previewView.getSurfaceProvider());

        cameraProvider.bindToLifecycle(this, selector, cameraPreview, cameraAnalysis);
        overlay.clear();
    }

    private void switchCamera() {
        if (cameraProvider == null) return;
        frontCamera = !frontCamera;
        try {
            bindSelectedCamera();
        } catch (Exception e) {
            frontCamera = !frontCamera;
            try { bindSelectedCamera(); } catch (Exception ignored) { }
        }
    }

    private void analyze(ImageProxy image) {
        try {
            int width = image.getWidth();
            int height = image.getHeight();
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            buffer.rewind();

            // Reuse the same pixel buffer between frames; recreate it only if camera dimensions change.
            if (reusableBitmap == null || reusableBitmap.isRecycled()
                    || reusableBitmap.getWidth() != width || reusableBitmap.getHeight() != height) {
                if (reusableBitmap != null && !reusableBitmap.isRecycled()) reusableBitmap.recycle();
                reusableBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            reusableBitmap.copyPixelsFromBuffer(buffer);

            // Enhance local luminance only on the analysis bitmap. The visible camera preview is untouched.
            int pixelCount = width * height;
            if (clahePixels == null || clahePixels.length != pixelCount) {
                clahePixels = new int[pixelCount];
            }
            // Keep original camera colors during silver-ring precheck; CLAHE can alter
            // the brightness and color balance used by the ring heuristic.
            // Enable CLAHE only after the ring has been confirmed.
            if (precheckComplete) {
                ClaheFilter.apply(reusableBitmap, clahePixels);
            }

            // Let MediaPipe handle rotation internally, avoiding a second full-frame bitmap copy.
            int rotation = image.getImageInfo().getRotationDegrees();
            if (cachedImageOptions == null || cachedRotationDegrees != rotation) {
                cachedImageOptions = ImageProcessingOptions.builder()
                        .setRotationDegrees(rotation)
                        .build();
                cachedRotationDegrees = rotation;
            }

            MPImage mpImage = new BitmapImageBuilder(reusableBitmap).build();
            long timestamp = SystemClock.elapsedRealtime();
            HandLandmarkerResult result = landmarker.detectForVideo(mpImage, cachedImageOptions, timestamp);
            int processedWidth = (rotation == 90 || rotation == 270) ? height : width;
            int processedHeight = (rotation == 90 || rotation == 270) ? width : height;
            List<List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>> detectedHands =
                    result.landmarks();

            boolean anyHandDetected = !detectedHands.isEmpty();
            boolean silverRingFound = false;
            if (!precheckComplete) {
                for (int h = 0; h < detectedHands.size(); h++) {
                    if (isPhysicalRightHand(result, h)
                            && detectSilverRing(reusableBitmap, detectedHands.get(h), rotation)) {
                        silverRingFound = true;
                        break;
                    }
                }

                if (silverRingFound) ringStableFrames++;
                else ringStableFrames = 0;

                String gateMessage;
                if (!anyHandDetected) {
                    gateMessage = "دست راست را داخل کادر دوربین قرار بده.";
                } else if (silverRingFound) {
                    gateMessage = "انگشتر نقره‌ای تشخیص داده شد؛ ثابت نگه دار...";
                } else {
                    gateMessage = "دست راست را نشان بده و انگشتر را در دید دوربین قرار بده.";
                }

                if (!gateMessage.equals(lastGateMessage)) {
                    lastGateMessage = gateMessage;
                    runOnUiThread(() -> {
                        if (!precheckComplete && gateStatusText != null) {
                            gateStatusText.setText(gateMessage);
                        }
                    });
                }

                // Ten consecutive frames reduce accidental starts from reflections.
                if (ringStableFrames >= 10) {
                    precheckComplete = true;
                    runOnUiThread(() -> {
                        if (gatePanel != null) gatePanel.setVisibility(android.view.View.GONE);
                    });
                    fistsArmed = false;
                    fistStableFrames = 0;
                    openStableFrames = 0;
                    rectangleVisible = false;
                } else {
                    overlay.clear();
                    return;
                }
            }

            boolean found = detectedHands.size() >= 2;

            if (!detectedHands.isEmpty()) {
                ArrayList<List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>> hands =
                        new ArrayList<>(detectedHands);
                Collections.sort(hands, (left, right) -> {
                    float lx = (left.get(4).x() + left.get(8).x()) * 0.5f;
                    float rx = (right.get(4).x() + right.get(8).x()) * 0.5f;
                    if (frontCamera) { lx = 1f - lx; rx = 1f - rx; }
                    return Float.compare(lx, rx);
                });

                int visibleHands = Math.min(2, hands.size());
                float[] points = new float[visibleHands * 42];
                for (int h = 0; h < visibleHands; h++) {
                    List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm = hands.get(h);
                    for (int i = 0; i < 21; i++) {
                        float x = lm.get(i).x();
                        points[h * 42 + i * 2] = frontCamera ? 1f - x : x;
                        points[h * 42 + i * 2 + 1] = lm.get(i).y();
                    }
                }

                if (found) {
                    boolean bothFists = isFist(hands.get(0)) && isFist(hands.get(1));
                    boolean bothOpen = isOpenHand(hands.get(0)) && isOpenHand(hands.get(1));

                    // Rectangle gesture remains exclusive to two detected hands.
                    if (bothFists) {
                        fistStableFrames++;
                        openStableFrames = 0;
                        if (fistStableFrames >= GESTURE_STABLE_FRAMES) {
                            fistsArmed = true;
                        }
                    } else {
                        fistStableFrames = 0;
                        if (fistsArmed && bothOpen) {
                            openStableFrames++;
                            if (openStableFrames >= GESTURE_STABLE_FRAMES) {
                                rectangleVisible = !rectangleVisible;
                                fistsArmed = false;
                                openStableFrames = 0;
                            }
                        } else {
                            openStableFrames = 0;
                        }
                    }
                } else {
                    fistsArmed = false;
                    fistStableFrames = 0;
                    openStableFrames = 0;
                    rectangleVisible = false;
                }

                overlay.setPoints(points, processedWidth, processedHeight, rectangleVisible);
            } else {
                fistsArmed = false;
                fistStableFrames = 0;
                openStableFrames = 0;
                overlay.clear();
            }
        } catch (Exception e) {
            runOnUiThread(() -> statusText.setText("خطا در پردازش تصویر."));
        } finally {
            image.close();
        }
    }


    // MediaPipe handedness assumes mirrored input. CameraX analysis frames are
    // unmirrored, so invert its label to identify the user's physical right hand.
    private boolean isPhysicalRightHand(HandLandmarkerResult result, int handIndex) {
        try {
            List<List<com.google.mediapipe.tasks.components.containers.Category>> labels =
                    result.handedness();
            if (labels == null || handIndex >= labels.size() || labels.get(handIndex).isEmpty()) return false;
            String label = labels.get(handIndex).get(0).categoryName();
            return "Left".equalsIgnoreCase(label);
        } catch (Exception ignored) {
            return false;
        }
    }

    // Silver-ring visual heuristic on the proximal ring-finger segment (landmarks 13-14).
    private boolean detectSilverRing(
            Bitmap bitmap,
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm,
            int rotation) {
        if (bitmap == null || lm == null || lm.size() < 21) return false;

        float[] p13 = mapToBitmap(lm.get(13).x(), lm.get(13).y(), rotation,
                bitmap.getWidth(), bitmap.getHeight());
        float[] p14 = mapToBitmap(lm.get(14).x(), lm.get(14).y(), rotation,
                bitmap.getWidth(), bitmap.getHeight());
        float[] p17 = mapToBitmap(lm.get(17).x(), lm.get(17).y(), rotation,
                bitmap.getWidth(), bitmap.getHeight());

        float dx = p14[0] - p13[0];
        float dy = p14[1] - p13[1];
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        float wx = p17[0] - p13[0];
        float wy = p17[1] - p13[1];
        float fingerWidth = (float) Math.sqrt(wx * wx + wy * wy);
        if (length < 7f || fingerWidth < 3f) return false;

        float ux = dx / length;
        float uy = dy / length;
        float cx = p13[0] + dx * 0.38f;
        float cy = p13[1] + dy * 0.38f;
        float halfLength = length * 0.16f;
        float halfWidth = fingerWidth * 0.30f;

        int left = Math.max(0, (int) Math.floor(cx - halfLength - halfWidth));
        int right = Math.min(bitmap.getWidth() - 1, (int) Math.ceil(cx + halfLength + halfWidth));
        int top = Math.max(0, (int) Math.floor(cy - halfLength - halfWidth));
        int bottom = Math.min(bitmap.getHeight() - 1, (int) Math.ceil(cy + halfLength + halfWidth));

        int examined = 0;
        int silverLike = 0;
        for (int y = top; y <= bottom; y++) {
            for (int x = left; x <= right; x++) {
                float rx = x - cx;
                float ry = y - cy;
                float along = rx * ux + ry * uy;
                float across = -rx * uy + ry * ux;
                if (Math.abs(along) > halfLength || Math.abs(across) > halfWidth) continue;

                int color = bitmap.getPixel(x, y);
                int red = Color.red(color);
                int green = Color.green(color);
                int blue = Color.blue(color);
                int brightest = Math.max(red, Math.max(green, blue));
                int darkest = Math.min(red, Math.min(green, blue));
                examined++;
                if (darkest >= 85 && brightest >= 135
                        && brightest - darkest <= 48
                        && (red + green + blue) / 3 >= 125) silverLike++;
            }
        }
        return examined >= 12 && silverLike >= 4
                && silverLike / (float) examined >= 0.09f;
    }

    // Convert rotated MediaPipe coordinates to the original CameraX bitmap.
    private float[] mapToBitmap(float nx, float ny, int rotation, int width, int height) {
        if (rotation == 90) return new float[]{ny * width, (1f - nx) * height};
        if (rotation == 180) return new float[]{(1f - nx) * width, (1f - ny) * height};
        if (rotation == 270) return new float[]{(1f - ny) * width, nx * height};
        return new float[]{nx * width, ny * height};
    }

    // Toggle the rectangle only after the two-hand fist -> open-hand sequence.
    private boolean isFist(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm) {
        if (lm == null || lm.size() < 21) return false;
        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        // A fist is valid only when ALL four fingers are folded, not merely three.
        for (int[] finger : fingers) {
            if (distance(lm, 0, finger[0]) >= distance(lm, 0, finger[1]) * 0.98f) {
                return false;
            }
        }
        // The thumb must also fold inward toward the palm.
        boolean thumbFolded = distance(lm, 4, 5) < distance(lm, 3, 5) * 1.18f
                && distance(lm, 4, 0) < distance(lm, 3, 0) * 1.12f;
        return thumbFolded;
    }

    private boolean isOpenHand(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm) {
        if (lm == null || lm.size() < 21) return false;
        int[][] fingers = {{8, 6}, {12, 10}, {16, 14}, {20, 18}};
        // Require all four fingers to be extended before completing the gesture.
        for (int[] finger : fingers) {
            if (distance(lm, 0, finger[0]) <= distance(lm, 0, finger[1]) * 1.10f) {
                return false;
            }
        }
        return distance(lm, 4, 0) > distance(lm, 3, 0) * 1.05f;
    }

    private float distance(
            List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark> lm,
            int a, int b) {
        float dx = lm.get(a).x() - lm.get(b).x();
        float dy = lm.get(a).y() - lm.get(b).y();
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (landmarker != null) landmarker.close();
        if (reusableBitmap != null && !reusableBitmap.isRecycled()) {
            reusableBitmap.recycle();
            reusableBitmap = null;
        }
        clahePixels = null;
    }
}
