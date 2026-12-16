package com.xiaohuang.watercam;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.util.Size;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {

    private static final int REQ_PERM = 101;
    private static final SparseIntArray ORIENTATIONS = new SparseIntArray();

    static {
        ORIENTATIONS.append(Surface.ROTATION_0, 0);
        ORIENTATIONS.append(Surface.ROTATION_90, 90);
        ORIENTATIONS.append(Surface.ROTATION_180, 180);
        ORIENTATIONS.append(Surface.ROTATION_270, 270);
    }

    private FrameLayout root;
    private TextureView textureView;
    private View wmCard, wmPunch;
    private TextView pClock, pDate, pWeather, pLon, pAddr, pProject, punchTagText;
    private LinearLayout wmContent;
    private TextView wmTitle, wmWeather, wmLon, wmLat, wmAddr, wmProject, wmTime;
    private TextView hintView;
    private IconBtn btnFlash, btnShare, btnSwitch, btnSettings;
    private Uri lastSavedUri;
    private View btnShutter;
    private LinearLayout bottomBar, topBar, leftBar;

    // ---- 确认态：拍完就地确认，取景画面尺寸与位置都不变 ----
    private ImageView confirmShot;
    private LinearLayout confirmBar;
    private View btnRetake, btnConfirm, btnShareNow;
    private Bitmap pendingShot;
    private boolean confirming = false;

    // ---- 双指变焦 ----
    private ScaleGestureDetector scaleDetector;
    private TextView zoomBadge;
    private float maxZoom = 1f, curZoom = 1f;
    private Rect activeArray;
    private Rect currentCrop;
    private long lastTapTime = 0;

    private CameraManager cameraManager;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewBuilder;
    private ImageReader imageReader;
    private HandlerThread bgThread;
    private Handler bgHandler;

    private Size previewSize;
    private Size captureSize;
    private String cameraId;
    private int sensorOrientation = 90;
    private boolean isFront = false;
    private boolean flashOn = false;
    private boolean takingPhoto = false;
    private boolean opened = false;
    private boolean askedPerm = false;
    private long lastLocRefresh = 0;
    private boolean captureIsFront = false;
    private TextView titleText;

    private Prefs prefs;
    private LocationHelper locationHelper;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable clock = new Runnable() {
        @Override
        public void run() {
            refreshWatermarkPreview();
            // 每 45 秒重新取一次位置，走动换地方时地址会跟着变
            long now = System.currentTimeMillis();
            if (lastLocRefresh != 0 && now - lastLocRefresh > 45000L) {
                lastLocRefresh = now;
                locationHelper.refreshNow();
            }
            ui.postDelayed(this, 1000);
        }
    };

    private final LocationHelper.Listener locListener = new LocationHelper.Listener() {
        @Override
        public void onUpdated() {
            refreshWatermarkPreview();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        prefs = Prefs.load(this);
        isFront = prefs.frontCamera;
        locationHelper = new LocationHelper(this);
        applyOrientation();

        root = findViewById(R.id.root);
        textureView = findViewById(R.id.preview);
        wmCard = findViewById(R.id.wmCard);
        wmPunch = findViewById(R.id.wmPunch);
        punchTagText = findViewById(R.id.punchTagText);
        pClock = findViewById(R.id.pClock);
        pDate = findViewById(R.id.pDate);
        pWeather = findViewById(R.id.pWeather);
        pLon = findViewById(R.id.pLon);
        pAddr = findViewById(R.id.pAddr);
        pProject = findViewById(R.id.pProject);
        wmContent = findViewById(R.id.wmContent);
        wmTitle = findViewById(R.id.wmTitle);
        wmWeather = findViewById(R.id.wmWeather);
        wmLon = findViewById(R.id.wmLon);
        wmLat = findViewById(R.id.wmLat);
        wmAddr = findViewById(R.id.wmAddr);
        wmProject = findViewById(R.id.wmProject);
        wmTime = findViewById(R.id.wmTime);
        hintView = findViewById(R.id.hint);
        btnShutter = findViewById(R.id.btnShutter);
        btnSwitch = findViewById(R.id.btnSwitch);
        btnFlash = findViewById(R.id.btnFlash);
        btnSettings = findViewById(R.id.btnSettings);
        btnShare = findViewById(R.id.btnShare);
        bottomBar = findViewById(R.id.bottomBar);
        topBar = findViewById(R.id.topBar);
        leftBar = findViewById(R.id.leftBar);
        titleText = findViewById(R.id.titleText);
        confirmShot = findViewById(R.id.confirmShot);
        confirmBar = findViewById(R.id.confirmBar);
        btnRetake = findViewById(R.id.btnRetake);
        btnConfirm = findViewById(R.id.btnConfirm);
        btnShareNow = findViewById(R.id.btnShareNow);
        zoomBadge = findViewById(R.id.zoomBadge);

        cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);

        // 双指缩放：取景物上捏合变焦，双击复位到 1x
        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        if (maxZoom <= 1.01f) return false;
                        setZoom(curZoom * d.getScaleFactor(), true);
                        return true;
                    }
                });
        textureView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (confirming) return true;
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    long now = System.currentTimeMillis();
                    if (now - lastTapTime < 260 && curZoom > 1.01f) {
                        setZoom(1f, true);         // 双击回到原始视野
                        lastTapTime = 0;
                        return true;
                    }
                    lastTapTime = now;
                }
                scaleDetector.onTouchEvent(e);
                return true;
            }
        });

        btnRetake.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                discardShot();
            }
        });
        btnConfirm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmSave(false);
            }
        });
        btnShareNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmSave(true);
            }
        });

        btnShutter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                takePhoto();
            }
        });
        btnSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                isFront = !isFront;
                prefs.frontCamera = isFront;
                prefs.save(MainActivity.this);
                closeCamera();
                openCamera();
            }
        });
        btnFlash.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flashOn = !flashOn;
                updateFlashIcon();
                applyFlash();
            }
        });
        btnShare.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareLastPhoto();
            }
        });
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettings();
            }
        });

        // 屏幕尺寸真变了（转屏、分屏）就重排取景框，不碰相机，画面不黑
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                if ((r - l) == (or - ol) && (b - t) == (ob - ot)) return;
                fitPreviewView();
            }
        });

        applyCardLayout();
        refreshWatermarkPreview();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 转屏不重建 Activity：相机、定位、设置一律保持，只重排界面
        scheduleRelayout();
    }

    /**
     * 转屏后布局要过一两帧才稳定（底栏从竖排变横排、根视图重新 measure），
     * 所以连着校正几次，保证取景框和水印都落在正确位置。
     */
    private void scheduleRelayout() {
        if (root == null) return;
        final Runnable fix = new Runnable() {
            @Override
            public void run() {
                lastVw = 0;
                lastVh = 0;
                lastRot = -1;
                fitPreviewView();
                applyCardLayout();
                refreshWatermarkPreview();
            }
        };
        root.post(fix);
        root.postDelayed(fix, 80);
        root.postDelayed(fix, 260);
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastLocRefresh = System.currentTimeMillis();
        ui.post(clock);
        // 从后台回来强制重设一次取景尺寸，避免画面被拉伸
        lastVw = 0;
        lastVh = 0;
        lastRot = -1;
        textureView.setSurfaceTextureListener(this);

        if (!askedPerm && (!hasCameraPermission() || !hasLocationPermission())) {
            askedPerm = true;
            requestNeededPermissions();
        }
        if (hasCameraPermission() && textureView.isAvailable()) {
            openCamera();
        }
        if (hasLocationPermission()) {
            locationHelper.start(locListener);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(clock);
        closeCamera();
    }

    // ---------------- 权限 ----------------

    private void applyOrientation() {
        try {
            setRequestedOrientation(prefs.allowLandscape
                    ? ActivityInfo.SCREEN_ORIENTATION_SENSOR
                    : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Throwable ignored) {
        }
    }

    private boolean hasCameraPermission() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasStoragePermission() {
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNeededPermissions() {
        List<String> need = new ArrayList<>();
        if (!hasCameraPermission()) need.add(Manifest.permission.CAMERA);
        if (!hasLocationPermission()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT < 29 && !hasStoragePermission()) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;
        if (hasCameraPermission()) {
            if (textureView.isAvailable()) openCamera();
        } else {
            toast("没有相机权限，没法拍照。请到系统设置里允许权限后重开。", 4000);
        }
        if (hasLocationPermission()) {
            locationHelper.start(locListener);
        } else {
            toast("没给定位权限，经纬度和地址会显示 --，其他照常", 3500);
        }
    }

    // ---------------- 相机 ----------------

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        if (hasCameraPermission()) openCamera();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        fitPreviewView();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        closeCamera();
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
    }

    private String findCameraId(boolean front) {
        try {
            for (String id : cameraManager.getCameraIdList()) {
                CameraCharacteristics ch = cameraManager.getCameraCharacteristics(id);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == (front
                        ? CameraCharacteristics.LENS_FACING_FRONT
                        : CameraCharacteristics.LENS_FACING_BACK)) {
                    return id;
                }
            }
            String[] ids = cameraManager.getCameraIdList();
            return ids.length > 0 ? ids[0] : null;
        } catch (CameraAccessException e) {
            return null;
        }
    }

    private void openCamera() {
        if (opened || cameraDevice != null) return;
        if (!hasCameraPermission()) return;
        try {
            String id = findCameraId(isFront);
            if (id == null) {
                toast("这台手机没找到摄像头。", 3000);
                return;
            }
            cameraId = id;
            CameraCharacteristics ch = cameraManager.getCameraCharacteristics(id);
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so == null ? 90 : so;
            Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
            isFront = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;

            // 变焦能力：最大数码变焦倍数 + 传感器有效区域
            Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            maxZoom = (mz == null || mz < 1f) ? 1f : mz;
            activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            curZoom = 1f;
            currentCrop = null;

            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                toast("这台相机的参数读不出来。", 3000);
                return;
            }
            previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture.class));
            captureSize = chooseCaptureSize(map.getOutputSizes(ImageFormat.JPEG));

            imageReader = ImageReader.newInstance(captureSize.getWidth(), captureSize.getHeight(),
                    ImageFormat.JPEG, 2);
            imageReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    Image image = null;
                    try {
                        image = reader.acquireNextImage();
                        if (image == null) return;
                        ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                        byte[] data = new byte[buffer.remaining()];
                        buffer.get(data);
                        processPhoto(data, getJpegOrientation());
                    } catch (Throwable t) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                resetShutter();
                                toast("拍照失败：" + t.getClass().getSimpleName(), 3000);
                            }
                        });
                    } finally {
                        if (image != null) image.close();
                    }
                }
            }, bgHandler());

            cameraManager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    opened = true;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            fitPreviewView();
                            ui.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    startPreviewSession();
                                }
                            }, 120);
                        }
                    });
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                    opened = false;
                }

                @Override
                public void onError(CameraDevice camera, final int error) {
                    camera.close();
                    cameraDevice = null;
                    opened = false;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("相机出错（错误码 " + error + "），退出重进试试。", 3500);
                        }
                    });
                }
            }, bgHandler());
        } catch (Throwable t) {
            toast("打开相机失败：" + t.getClass().getSimpleName(), 3000);
        }
    }

    private Handler bgHandler() {
        if (bgHandler == null) {
            bgThread = new HandlerThread("cam-bg");
            bgThread.start();
            bgHandler = new Handler(bgThread.getLooper());
        }
        return bgHandler;
    }

    private void closeCamera() {
        opened = false;
        try {
            if (captureSession != null) {
                captureSession.close();
                captureSession = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (cameraDevice != null) {
                cameraDevice.close();
                cameraDevice = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (imageReader != null) {
                imageReader.close();
                imageReader = null;
            }
        } catch (Throwable ignored) {
        }
        previewBuilder = null;
    }

    private Size choosePreviewSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(1280, 720);
        Size best = null;
        double bestScore = -1;
        for (Size s : sizes) {
            int longSide = Math.max(s.getWidth(), s.getHeight());
            if (longSide > 1920) continue;
            double r = (double) longSide / Math.min(s.getWidth(), s.getHeight());
            double ratioScore = 1.0 - Math.min(1.0, Math.abs(r - prefs.aspectRatio()) * 2.0);
            double sizeScore = Math.min(1.0, Math.sqrt((double) s.getWidth() * s.getHeight()) / 1440.0);
            double score = ratioScore * 2.2 + sizeScore;
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        if (best == null) best = sizes[0];
        return best;
    }

    private Size chooseCaptureSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(1920, 1080);
        Size best = null;
        long bestArea = -1;
        for (Size s : sizes) {
            int longSide = Math.max(s.getWidth(), s.getHeight());
            if (longSide > 4200) continue;
            double ratio = (double) longSide / Math.min(s.getWidth(), s.getHeight());
            if (Math.abs(ratio - prefs.aspectRatio()) > 0.04) continue;
            long area = (long) s.getWidth() * s.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = s;
            }
        }
        if (best == null) {
            for (Size s : sizes) {
                long area = (long) s.getWidth() * s.getHeight();
                if (area > bestArea) {
                    bestArea = area;
                    best = s;
                }
            }
        }
        return best;
    }

    private int previewViewW = 0;
    private int previewViewH = 0;
    private int previewLeft = 0, previewTop = 0;
    private int lastVw = 0, lastVh = 0, lastRot = -1, lastTop = -1, lastBottom = -1;

    /** 沉浸模式：画面不再给工具条/按钮让位，铺满可用区域 */
    private final int INSET_TOP_DP = 0;
    private final int INSET_BOTTOM_DP = 0;

    /**
     * 画面按比例铺满可用区域（沉浸模式，不再为按钮让位）；
     * 横屏时旋转 90 度，铺在屏幕中间。
     */
    private void fitPreviewView() {
        if (previewSize == null || root == null) return;
        int w = root.getWidth();
        int h = root.getHeight();
        if (w <= 0 || h <= 0) return;

        int padTop = root.getPaddingTop();
        int padBottom = root.getPaddingBottom();
        boolean portrait = h >= w;

        float ar = prefs.aspectRatio();
        // 相机给不出目标比例时，按它实际能给的比例显示，宁可比例差一点也不要拉长
        if (previewSize != null) {
            float pr = (float) Math.max(previewSize.getWidth(), previewSize.getHeight())
                    / Math.min(previewSize.getWidth(), previewSize.getHeight());
            if (Math.abs(pr - ar) > 0.05f) ar = pr;
        }

        int insetTop = portrait ? dp(INSET_TOP_DP) : 0;
        int insetBottom = portrait ? dp(INSET_BOTTOM_DP) : 0;

        int displayRot;
        try {
            displayRot = getWindowManager().getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            displayRot = Surface.ROTATION_0;
        }
        int rot;
        switch (displayRot) {
            case Surface.ROTATION_90:
                rot = 270;
                break;
            case Surface.ROTATION_180:
                rot = 180;
                break;
            case Surface.ROTATION_270:
                rot = 90;
                break;
            default:
                rot = 0;
                break;
        }

        int vw, vh;
        if (portrait) {
            // 竖构图的宽 / 高
            float cw2h = 1f / ar;
            int availH = Math.max(dp(240), h - padTop - padBottom - insetTop - insetBottom);
            if (w / (float) availH > cw2h) {
                vh = availH;
                vw = (int) (vh * cw2h);
            } else {
                vw = w;
                vh = (int) (vw / cw2h);
            }
        } else {
            vw = h;
            vh = (int) (vw * ar);
        }

        // 可视区域坐标每次都按当前根尺寸重算：转屏后即便取景框尺寸没变，
        // 画面在屏幕上的位置也可能变了，水印要跟着走
        int newViewW = portrait ? vw : vh;
        int newViewH = portrait ? vh : vw;
        int newLeft, newTop;
        if (portrait) {
            int availH = Math.max(dp(240), h - padTop - padBottom - insetTop - insetBottom);
            newLeft = (w - vw) / 2;
            newTop = padTop + insetTop + Math.max(0, (availH - vh) / 2);
        } else {
            newLeft = (w - newViewW) / 2;
            newTop = (h - newViewH) / 2;
        }
        boolean rectChanged = newViewW != previewViewW || newViewH != previewViewH
                || newLeft != previewLeft || newTop != previewTop;
        previewViewW = newViewW;
        previewViewH = newViewH;
        previewLeft = newLeft;
        previewTop = newTop;

        if (vw == lastVw && vh == lastVh && rot == lastRot
                && insetTop == lastTop && insetBottom == lastBottom) {
            if (rectChanged) {
                root.post(new Runnable() {
                    @Override
                    public void run() {
                        applyCardLayout();
                    }
                });
            }
            return;
        }
        lastVw = vw;
        lastVh = vh;
        lastRot = rot;
        lastTop = insetTop;
        lastBottom = insetBottom;

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(vw, vh);
        lp.gravity = Gravity.CENTER;
        lp.topMargin = insetTop;
        lp.bottomMargin = insetBottom;
        textureView.setRotation(rot);
        textureView.setLayoutParams(lp);

        root.post(new Runnable() {
            @Override
            public void run() {
                applyCardLayout();
            }
        });
    }

    private void startPreviewSession() {
        if (cameraDevice == null) return;
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null || previewSize == null) return;
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface surface = new Surface(st);

            final CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(surface);
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.FLASH_MODE, flashOn && !isFront
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            applyCropRegion(builder);
            previewBuilder = builder;

            if (captureSession != null) {
                captureSession.close();
                captureSession = null;
            }
            List<Surface> targets = new ArrayList<>();
            targets.add(surface);
            if (imageReader != null) targets.add(imageReader.getSurface());
            cameraDevice.createCaptureSession(targets,
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null) return;
                            captureSession = session;
                            try {
                                session.setRepeatingRequest(builder.build(), null, bgHandler());
                            } catch (Throwable ignored) {
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    toast("预览启动失败，退出重进试试。", 3000);
                                }
                            });
                        }
                    }, bgHandler());
        } catch (Throwable t) {
            toast("预览出错：" + t.getClass().getSimpleName(), 3000);
        }
    }

    private void applyFlash() {
        if (previewBuilder == null || captureSession == null) return;
        try {
            previewBuilder.set(CaptureRequest.FLASH_MODE, flashOn && !isFront
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            captureSession.setRepeatingRequest(previewBuilder.build(), null, bgHandler());
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 双指变焦 ----------------

    /** 按当前倍率算裁切区域；相机不支持变焦时返回 null */
    private Rect cropForZoom() {
        if (activeArray == null || curZoom <= 1.001f) return null;
        int w = activeArray.width();
        int h = activeArray.height();
        float ratio = 1f / Math.min(curZoom, maxZoom);
        int dw = Math.round(w * ratio / 2f);
        int dh = Math.round(h * ratio / 2f);
        int cx = activeArray.centerX();
        int cy = activeArray.centerY();
        return new Rect(cx - dw, cy - dh, cx + dw, cy + dh);
    }

    private void applyCropRegion(CaptureRequest.Builder b) {
        if (b == null || activeArray == null) return;
        Rect crop = cropForZoom();
        currentCrop = crop;
        if (crop != null) {
            try {
                b.set(CaptureRequest.SCALER_CROP_REGION, crop);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 改变倍率：预览与快门走同一块裁切，所见即所得 */
    private void setZoom(float zoom, boolean showBadge) {
        if (activeArray == null) return;
        float nz = Math.max(1f, Math.min(maxZoom, zoom));
        if (Math.abs(nz - curZoom) < 0.01f) return;
        curZoom = nz;
        if (previewBuilder != null && captureSession != null) {
            try {
                applyCropRegion(previewBuilder);
                captureSession.setRepeatingRequest(previewBuilder.build(), null, bgHandler());
            } catch (Throwable ignored) {
            }
        }
        if (showBadge) showZoomBadge();
    }

    private void showZoomBadge() {
        if (zoomBadge == null) return;
        zoomBadge.setText(String.format(java.util.Locale.US, "%.1fx", curZoom));
        zoomBadge.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideZoom);
        ui.postDelayed(hideZoom, 900);
    }

    private final Runnable hideZoom = new Runnable() {
        @Override
        public void run() {
            if (zoomBadge != null) zoomBadge.setVisibility(View.GONE);
        }
    };

    private int getJpegOrientation() {
        int deviceOrientation;
        try {
            deviceOrientation = ORIENTATIONS.get(getWindowManager().getDefaultDisplay().getRotation());
        } catch (Throwable t) {
            deviceOrientation = 0;
        }
        if (isFront) {
            return (sensorOrientation + deviceOrientation) % 360;
        }
        return (sensorOrientation - deviceOrientation + 360) % 360;
    }

    private void takePhoto() {
        if (takingPhoto || confirming) return;
        if (captureSession == null || cameraDevice == null) {
            toast("相机还没准备好", 1500);
            return;
        }
        takingPhoto = true;
        captureIsFront = isFront;
        try {
            final CaptureRequest.Builder b = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(imageReader.getSurface());
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.FLASH_MODE, flashOn && !isFront
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            b.set(CaptureRequest.JPEG_ORIENTATION, getJpegOrientation());
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
            // 成片跟着预览一起放大，所见即所得
            if (currentCrop != null) {
                try {
                    b.set(CaptureRequest.SCALER_CROP_REGION, currentCrop);
                } catch (Throwable ignored) {
                }
            }
            captureSession.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
            }, bgHandler());
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    resetShutter();
                }
            }, 1500);
        } catch (Throwable t) {
            resetShutter();
            toast("拍照失败：" + t.getClass().getSimpleName(), 3000);
        }
    }

    private void resetShutter() {
        takingPhoto = false;
        if (btnShutter != null) btnShutter.setEnabled(true);
    }

    // ---------------- 照片处理 ----------------

    private void processPhoto(byte[] data, int fallbackOrientation) {
        try {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, probe);
            int sample = 1;
            int maxSide = Math.max(probe.outWidth, probe.outHeight);
            while (maxSide / sample > 3000) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap src = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (src == null) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        resetShutter();
                        toast("照片解码失败", 2000);
                    }
                });
                return;
            }

            int deg = exifDegrees(data, fallbackOrientation);
            Bitmap rotated = src;
            if (deg != 0) {
                Matrix m = new Matrix();
                m.postRotate(deg);
                rotated = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
                if (rotated != src) src.recycle();
            }

            // 前置自拍：照片按预览那样做水平镜像
            if (captureIsFront) {
                Matrix fm = new Matrix();
                fm.postScale(-1, 1, rotated.getWidth() / 2f, rotated.getHeight() / 2f);
                Bitmap mirrored = Bitmap.createBitmap(rotated, 0, 0,
                        rotated.getWidth(), rotated.getHeight(), fm, true);
                if (mirrored != rotated) rotated.recycle();
                rotated = mirrored;
            }

            Bitmap work = rotated;
            if (!work.isMutable()) {
                work = rotated.copy(Bitmap.Config.ARGB_8888, true);
                rotated.recycle();
            }

            WatermarkRenderer.draw(work, prefs, locationHelper);

            if (prefs.confirmShot) {
                // 先不保存：等用户点 ✓
                final Bitmap pending = work;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        resetShutter();
                        showConfirm(pending);
                    }
                });
                return;
            }

            final Uri uri = saveToGallery(work);
            work.recycle();

            ui.post(new Runnable() {
                @Override
                public void run() {
                    resetShutter();
                    if (uri != null) {
                        lastSavedUri = uri;
                        if (btnShare != null) {
                            btnShare.setEnabled(true);
                            btnShare.setAlpha(1f);
                        }
                        toast("已保存 · 点右下「分享微信」可发送", 2200);
                    } else {
                        toast(Build.VERSION.SDK_INT < 29 && !hasStoragePermission()
                                ? "保存失败：缺存储权限，去设置里打开"
                                : "保存失败，请重试", 3000);
                    }
                }
            });
        } catch (Throwable t) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    resetShutter();
                    toast("处理照片出错（内存不足或被占用）", 2500);
                }
            });
        }
    }

    /** 读 EXIF 方向；如果机器没写 EXIF，用按传感器算出来的角度兜底 */
    private int exifDegrees(byte[] data, int fallback) {
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(data));
            String raw = exif.getAttribute(ExifInterface.TAG_ORIENTATION);
            if (raw == null) return fallback;
            int o = Integer.parseInt(raw.trim());
            if (o == ExifInterface.ORIENTATION_ROTATE_90) return 90;
            if (o == ExifInterface.ORIENTATION_ROTATE_180) return 180;
            if (o == ExifInterface.ORIENTATION_ROTATE_270) return 270;
            return 0;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private Uri saveToGallery(Bitmap bmp) {
        try {
            String name = "WM_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date()) + ".jpg";
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000);
            if (Build.VERSION.SDK_INT >= 29) {
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/水印相机");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
            }
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return null;
            OutputStream os = getContentResolver().openOutputStream(uri);
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, os);
            os.flush();
            os.close();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
            }
            return uri;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 水印预览 / 设置 ----------------

    private void refreshWatermarkPreview() {
        if (wmTime == null) return;
        String[] vals = WatermarkRenderer.values(prefs, locationHelper);
        wmTitle.setText(prefs.title == null || prefs.title.trim().isEmpty() ? "施工记录" : prefs.title.trim());
        wmWeather.setText(vals[0]);
        wmLon.setText(vals[1]);
        wmLat.setText(vals[2]);
        wmAddr.setText(vals[3]);
        wmProject.setText(vals[4]);
        // 时间永远取最后一项，以后加行也不会串位
        if (wmTime != null) wmTime.setText(vals[vals.length - 1]);
        if (pClock != null) pClock.setText(WatermarkRenderer.clockText(prefs));
        if (pDate != null) pDate.setText(WatermarkRenderer.dateText());
        if (pWeather != null) pWeather.setText(vals[0]);
        if (pLon != null) pLon.setText("经度 " + vals[1] + "   ·   纬度 " + vals[2]);
        if (pAddr != null) pAddr.setText(vals[3]);
        if (pProject != null) pProject.setText(vals[4]);
    }

    /** 预览卡片按照片比例缩放，贴在画面左下 / 居中 / 右下，做到所见即所得 */
    private void applyCardLayout() {
        if (wmCard == null || wmContent == null || root == null || wmPunch == null) return;
        int rootW = root.getWidth();
        int rootH = root.getHeight();
        if (rootW <= 0 || rootH <= 0) {
            root.post(new Runnable() {
                @Override
                public void run() {
                    applyCardLayout();
                }
            });
            return;
        }
        boolean landscape = rootW > rootH;
        boolean punch = prefs.style == 1;
        View target = punch ? wmPunch : wmCard;

        int pw = previewViewW > 0 ? previewViewW : rootW;
        int ph = previewViewH > 0 ? previewViewH : (int) (pw * prefs.aspectRatio());

        float baseRatio = punch
                ? Math.min(0.98f, prefs.cardRatio() * 1.12f)
                : prefs.cardRatio();
        float landFactor = 1f;
        if (landscape) landFactor = (prefs.aspect == 1 ? 0.68f : 0.82f);
        float ratio = baseRatio * landFactor;
        int cardW = (int) (pw * ratio);
        int side = (int) (pw * 0.005f);   // 贴边约 5 像素
        // 用画面真实边界，而不是屏幕居中：画面现在被上下工具条挤过位置了
        int boxLeft = Math.max(0, previewLeft - root.getPaddingLeft());

        int bottomPad = Math.max(0, rootH - (previewTop + ph) - root.getPaddingBottom()) + side;
        if (!landscape) {
            int barH = (bottomBar != null && bottomBar.getHeight() > 0)
                    ? bottomBar.getHeight() : dp(120);
            // landscape bar is MATCH_PARENT, so right after rotating back its
            // height is still the whole screen; that would push the card away
            if (barH > rootH / 3) barH = dp(120);
            bottomPad = Math.max(bottomPad, barH + dp(8));
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) target.getLayoutParams();
        lp.width = cardW;
        lp.topMargin = 0;
        lp.bottomMargin = bottomPad;
        int gravity = Gravity.BOTTOM;
        if (prefs.pos == 0) {
            gravity |= Gravity.START;
            lp.leftMargin = boxLeft + side;
            lp.rightMargin = 0;
        } else if (prefs.pos == 2) {
            gravity |= Gravity.END;
            lp.leftMargin = 0;
            lp.rightMargin = boxLeft + side;
        } else {
            gravity |= Gravity.CENTER_HORIZONTAL;
            lp.leftMargin = 0;
            lp.rightMargin = 0;
        }
        lp.gravity = gravity;
        target.setLayoutParams(lp);

        wmCard.setVisibility(punch ? View.GONE : View.VISIBLE);
        wmPunch.setVisibility(punch ? View.VISIBLE : View.GONE);

        // 和照片一致：完全不透明
        wmCard.setAlpha(1f);
        wmPunch.setAlpha(1f);

        if (punch) {
            layoutPunchCard(cardW);
        } else {
            layoutRecordCard(cardW);
        }

        updateBrandBar();
        arrangeSideButtons(landscape);
        tuneBottomBar(landscape);
        arrangeConfirmBar(landscape);
        // 确认态里把预览水印藏掉：照片上已经烧录过水印了
        if (confirming) {
            wmCard.setVisibility(View.GONE);
            wmPunch.setVisibility(View.GONE);
        }
    }

    /** 确认条摆位：竖屏在底部一条，横屏改成右侧一列，跟快门条保持一致 */
    private void arrangeConfirmBar(boolean landscape) {
        if (confirmBar == null) return;
        if (landscape) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    dp(72), FrameLayout.LayoutParams.MATCH_PARENT);
            lp.gravity = Gravity.END;
            confirmBar.setOrientation(LinearLayout.VERTICAL);
            confirmBar.setPadding(0, dp(8), 0, dp(8));
            confirmBar.setBackgroundResource(R.drawable.bg_side_fade_right);
            confirmBar.setLayoutParams(lp);
            if (btnRetake instanceof IconBtn) ((IconBtn) btnRetake).setCompact(true);
            if (btnShareNow instanceof IconBtn) ((IconBtn) btnShareNow).setCompact(true);
            tuneConfirmCircle(56);
            if (btnRetake != null) {
                LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) btnRetake.getLayoutParams();
                p.topMargin = dp(4);
                p.bottomMargin = dp(4);
                btnRetake.setLayoutParams(p);
            }
            if (btnShareNow != null) {
                LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) btnShareNow.getLayoutParams();
                p.topMargin = dp(4);
                p.bottomMargin = dp(4);
                btnShareNow.setLayoutParams(p);
            }
        } else {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM;
            confirmBar.setOrientation(LinearLayout.HORIZONTAL);
            confirmBar.setPadding(0, dp(14), 0, dp(30));
            confirmBar.setBackgroundResource(R.drawable.bg_bottom_fade);
            confirmBar.setLayoutParams(lp);
            if (btnRetake instanceof IconBtn) ((IconBtn) btnRetake).setCompact(false);
            if (btnShareNow instanceof IconBtn) ((IconBtn) btnShareNow).setCompact(false);
            tuneConfirmCircle(74);
            if (btnRetake != null) {
                LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) btnRetake.getLayoutParams();
                p.topMargin = 0;
                p.bottomMargin = 0;
                btnRetake.setLayoutParams(p);
            }
            if (btnShareNow != null) {
                LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) btnShareNow.getLayoutParams();
                p.topMargin = 0;
                p.bottomMargin = 0;
                btnShareNow.setLayoutParams(p);
            }
        }
        setConfirmBarVisible(confirming);
        positionConfirmShot();
    }

    private void tuneConfirmCircle(int sizeDp) {
        if (btnConfirm == null) return;
        View circle = btnConfirm.findViewById(R.id.btnConfirmCircle);
        if (circle != null) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) circle.getLayoutParams();
            p.width = dp(sizeDp);
            p.height = dp(sizeDp);
            circle.setLayoutParams(p);
        }
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) btnConfirm.getLayoutParams();
        lp.leftMargin = dp(26);
        lp.rightMargin = dp(26);
        btnConfirm.setLayoutParams(lp);
    }

    private void setConfirmBarVisible(boolean on) {
        if (confirmBar != null) confirmBar.setVisibility(on ? View.VISIBLE : View.GONE);
        if (confirmShot != null) confirmShot.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** 冻结帧正好压在取景框上：尺寸、位置、比例都和实时预览一致 */
    private void positionConfirmShot() {
        if (confirmShot == null) return;
        int w = previewViewW > 0 ? previewViewW : ViewGroup.LayoutParams.MATCH_PARENT;
        int h = previewViewH > 0 ? previewViewH : ViewGroup.LayoutParams.MATCH_PARENT;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        if (previewViewW > 0) {
            lp.leftMargin = Math.max(0, previewLeft - root.getPaddingLeft());
            lp.topMargin = Math.max(0, previewTop - root.getPaddingTop());
        }
        confirmShot.setLayoutParams(lp);
    }

    private void styleRecordCardBg() {
        // 整块水印垫 50% 黑底，标题条压在上面
        wmCard.setBackgroundColor(0x66000000);
    }

    private void stylePunchCardBg() {
        wmPunch.setBackgroundColor(0x66000000);
    }

    private void layoutRecordCard(int cardW) {
        styleRecordCardBg();
        float rowPx = cardW * 0.0345f;
        int padX = Math.max(1, (int) (cardW * 0.012f));
        wmContent.setPadding(padX, (int) (rowPx * 0.18f), padX, (int) (rowPx * 0.30f));

        int padTB = Math.max(1, (int) (rowPx * 0.29f));
        wmTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 1.18f);
        wmTitle.setPadding(wmTitle.getPaddingLeft(), padTB, wmTitle.getPaddingRight(), padTB);
        wmTitle.setShadowLayer(rowPx * 0.35f, 0, rowPx * 0.06f, 0xCC000000);

        // 标题条颜色跟着配色走，不能写死在布局里，否则选蓝色预览还是橙的
        GradientDrawable titleBg = new GradientDrawable();
        titleBg.setShape(GradientDrawable.RECTANGLE);
        titleBg.setColor(prefs.theme == 1 ? 0xFF1B4FD6 : 0xFFE2570A);
        wmTitle.setBackground(titleBg);

        // 地址行允许换行完整显示，别被挤成一行截断
        if (wmAddr != null) {
            wmAddr.setSingleLine(false);
            wmAddr.setMaxLines(4);
            wmAddr.setEllipsize(null);
        }
        int labelW = (int) (rowPx * 6.6f);
        int rowPad = Math.max(1, (int) (rowPx * 0.07f));
        for (int i = 0; i < wmContent.getChildCount(); i++) {
            View v = wmContent.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout row = (LinearLayout) v;
            row.setPadding(0, rowPad, 0, rowPad);
            for (int j = 0; j < row.getChildCount(); j++) {
                View child = row.getChildAt(j);
                if (!(child instanceof TextView)) continue;
                TextView tv = (TextView) child;
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx);
                tv.setShadowLayer(rowPx * 0.55f, 0, rowPx * 0.09f, 0xE6000000);
                if (j == 0) {
                    tv.setSingleLine(true);
                    tv.setEllipsize(null);
                    LinearLayout.LayoutParams p0 = (LinearLayout.LayoutParams) tv.getLayoutParams();
                    p0.width = labelW;
                    tv.setLayoutParams(p0);
                }
            }
        }
    }

    /** 主色圆角标签（打卡 / 工程名共用） */
    private void applyTagStyle(TextView tv, float tagText, int color) {
        if (tv == null) return;
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, tagText);
        tv.setTextColor(0xFFFFFFFF);
        int px = (int) (tagText * 0.55f);
        int py = (int) (tagText * 0.22f);
        tv.setPadding(px, py, px, py);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(color);
        bg.setCornerRadius(tagText * 0.42f);
        tv.setBackground(bg);
    }

    /** 左上角品牌竖条跟随配色 */
    private void updateBrandBar() {
        if (titleText == null) return;
        int color = prefs.theme == 1 ? 0xFF2F6BFF : 0xFFF26A21;
        try {
            android.graphics.drawable.Drawable d =
                    getResources().getDrawable(R.drawable.bg_brand_bar);
            d.setTint(color);
            titleText.setCompoundDrawablesWithIntrinsicBounds(d, null, null, null);
        } catch (Throwable ignored) {
        }
    }

    private void layoutPunchCard(int cardW) {
        stylePunchCardBg();

        float rowPx = cardW * 0.030f;
        int padX = Math.max(1, (int) (cardW * 0.015f));
        int padY = (int) (rowPx * 0.62f);
        wmPunch.setPadding(padX, padY, padX, padY);

        int main = prefs.theme == 1 ? 0xFF2F6BFF : 0xFFF26A21;

        float tagText = rowPx * 1.28f;
        applyTagStyle(punchTagText, tagText, main);
        applyTagStyle(pProject, tagText, main);
        if (punchTagText != null) {
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) punchTagText.getLayoutParams();
            lp.rightMargin = (int) (rowPx * 0.5f);
            punchTagText.setLayoutParams(lp);
        }

        pClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 1.95f);
        pDate.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.85f);
        pWeather.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);
        pLon.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);
        pAddr.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);

        int gap = (int) (rowPx * 0.20f);
        setTopMargin(pWeather, (int) (gap * 0.9f));
        setTopMargin(pLon, (int) (gap * 0.35f));
        setTopMargin(pAddr, (int) (gap * 0.7f));

        LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) pClock.getLayoutParams();
        clp.leftMargin = (int) (rowPx * 0.5f);
        pClock.setLayoutParams(clp);

        // 日期紧跟时间后面，与照片保持同一间距
        LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) pDate.getLayoutParams();
        dlp.leftMargin = (int) (rowPx * 0.45f);
        dlp.rightMargin = (int) (rowPx * 0.30f);
        pDate.setLayoutParams(dlp);
    }

    private void setTopMargin(View v, int px) {
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        mp.topMargin = px;
        v.setLayoutParams(mp);
    }

    /** 横屏时把闪光、设置挪到左侧竖栏，右手管拍摄，左手管开关 */
    private void arrangeSideButtons(boolean landscape) {
        if (btnFlash == null || btnSettings == null || topBar == null || leftBar == null) return;
        if (landscape) {
            leftBar.setVisibility(View.VISIBLE);
            if (btnFlash.getParent() != leftBar) {
                topBar.removeView(btnFlash);
                topBar.removeView(btnSettings);
                restyleBarButton(btnFlash, true);
                restyleBarButton(btnSettings, true);
                leftBar.addView(btnFlash);
                leftBar.addView(btnSettings);
                setSideMargin(btnFlash);
                setSideMargin(btnSettings);
            }
        } else {
            leftBar.setVisibility(View.GONE);
            if (btnFlash.getParent() == leftBar) {
                leftBar.removeView(btnFlash);
                leftBar.removeView(btnSettings);
                restyleBarButton(btnFlash, false);
                restyleBarButton(btnSettings, false);
                topBar.addView(btnFlash);
                topBar.addView(btnSettings);
                setTopBarMargin(btnFlash);
                setTopBarMargin(btnSettings);
            }
        }
        updateFlashIcon();
    }

    /** 竖屏顶栏：闪光和设置之间留 18dp，别挤在一起 */
    private void setTopBarMargin(View v) {
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        mp.leftMargin = 0;
        mp.topMargin = 0;
        mp.bottomMargin = 0;
        mp.rightMargin = (v == btnFlash) ? dp(18) : 0;
        v.setLayoutParams(mp);
    }

    private void setSideMargin(View v) {
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        mp.leftMargin = 0;
        mp.rightMargin = 0;
        mp.topMargin = dp(16);
        mp.bottomMargin = 0;
        v.setLayoutParams(mp);
    }

    private void restyleBarButton(View v, boolean inBar) {
        // 带文字的按钮自己管尺寸，横屏侧栏用紧凑版
        if (v instanceof IconBtn) {
            ((IconBtn) v).setCompact(inBar);
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (inBar) {
            lp.width = dp(50);
            lp.height = dp(50);
        } else {
            lp.width = dp(42);
            lp.height = dp(42);
        }
        v.setLayoutParams(lp);
        if (v instanceof ImageView) {
            int pad = inBar ? dp(12) : dp(9);
            ((ImageView) v).setPadding(pad, pad, pad, pad);
        }
    }

    private void updateFlashIcon() {
        if (btnFlash == null) return;
        // 开：图标与边框变琥珀色、按钮底色点亮；关：恢复白色
        btnFlash.setIconTint(flashOn ? 0xFFF59E0B : 0xFFFFFFFF);
        btnFlash.setActivated(flashOn);
    }

    /** 竖屏：底部一排；横屏：竖排贴右侧黑边，完全不挡画面 */
    private void tuneBottomBar(boolean landscape) {
        if (bottomBar == null) return;
        FrameLayout.LayoutParams blp;
        if (landscape) {
            // 横屏：右侧一列，靠渐隐背景托住按钮，不再压一块实心色
            blp = new FrameLayout.LayoutParams(dp(72), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END);
            bottomBar.setOrientation(LinearLayout.VERTICAL);
            bottomBar.setBackgroundResource(R.drawable.bg_side_fade_right);
            bottomBar.setPadding(0, 0, 0, 0);
        } else {
            // 竖屏：底部一条，背景自下而上渐隐，画面不再被生硬的色块切断
            blp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            bottomBar.setOrientation(LinearLayout.HORIZONTAL);
            bottomBar.setBackgroundResource(R.drawable.bg_bottom_fade);
            bottomBar.setPadding(0, dp(14), 0, dp(30));
        }
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setLayoutParams(blp);

        // 左侧栏（横屏放闪光/设置）同样用渐隐，避免压住画面
        if (leftBar != null) {
            if (landscape) {
                leftBar.setBackgroundResource(R.drawable.bg_side_fade_left);
            } else {
                leftBar.setBackgroundColor(0x00000000);
            }
        }

        // 顶栏：紧贴状态栏、整条铺满；横屏时让开左侧按钮栏
        if (topBar != null) {
            topBar.setPadding(dp(14), dp(4), dp(10), dp(4));
            try {
                FrameLayout.LayoutParams tlp = (FrameLayout.LayoutParams) topBar.getLayoutParams();
                tlp.leftMargin = 0;
                tlp.topMargin = 0;
                tlp.gravity = Gravity.TOP;
                topBar.setLayoutParams(tlp);
            } catch (Throwable ignored) {
            }
        }
        if (titleText != null) {
            // 标题吃满中间，两个按钮靠右
            LinearLayout.LayoutParams tp = (LinearLayout.LayoutParams) titleText.getLayoutParams();
            tp.weight = 1;
            tp.width = 0;
            tp.rightMargin = 0;
            titleText.setLayoutParams(tp);
        }

        View[] btns = new View[]{btnFlash, btnSwitch, btnShutter, btnShare, btnSettings};
        for (View b : btns) {
            if (b == null) continue;
            if (b.getParent() != bottomBar) continue;
            boolean shutter = (b == btnShutter);
            if (shutter) {
                setViewSize(b, landscape ? dp(56) : dp(74));
            } else if (b instanceof IconBtn) {
                ((IconBtn) b).setCompact(landscape);
            } else {
                setViewSize(b, landscape ? dp(50) : dp(60));
                if (b instanceof ImageView) {
                    int pad = Math.round((landscape ? dp(50) : dp(60)) * 0.25f);
                    ((ImageView) b).setPadding(pad, pad, pad, pad);
                }
            }
            ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) b.getLayoutParams();
            if (landscape) {
                mp.leftMargin = 0;
                mp.rightMargin = 0;
                mp.topMargin = dp(14);
                mp.bottomMargin = 0;
            } else {
                mp.leftMargin = shutter ? dp(26) : 0;
                mp.rightMargin = shutter ? dp(26) : 0;
                mp.topMargin = 0;
                mp.bottomMargin = 0;
            }
            b.setLayoutParams(mp);
        }
    }

    private void setViewSize(View v, int size) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        lp.width = size;
        lp.height = size;
        v.setLayoutParams(lp);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showSettings() {
        final Dialog dialog = new Dialog(this, R.style.AppDialog);
        dialog.setContentView(R.layout.dialog_settings);

        final EditText etTitle = dialog.findViewById(R.id.etTitle);
        final EditText etProject = dialog.findViewById(R.id.etProject);
        final EditText etAddr = dialog.findViewById(R.id.etAddr);
        final RadioGroup rgStyle = dialog.findViewById(R.id.rgStyle);
        final RadioGroup rgTheme = dialog.findViewById(R.id.rgTheme);
        final RadioGroup rgSize = dialog.findViewById(R.id.rgSize);
        final RadioGroup rgPos = dialog.findViewById(R.id.rgPos);
        final RadioGroup rgAspect = dialog.findViewById(R.id.rgAspect);
        final CheckBox cbLandscape = dialog.findViewById(R.id.cbLandscape);
        final CheckBox cbSeconds = dialog.findViewById(R.id.cbSeconds);
        final CheckBox cbConfirm = dialog.findViewById(R.id.cbConfirm);
        TextView authorText = dialog.findViewById(R.id.authorText);
        if (authorText != null) {
            String ver = "";
            try {
                ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Throwable ignored) {
            }
            authorText.setText(ver == null || ver.isEmpty()
                    ? "软件作者：王占晶  ·  世耀工程专用"
                    : "软件作者：王占晶  ·  世耀工程专用  ·  v" + ver);
        }

        etProject.setText(prefs.project);
        etProject.setSelection(etProject.getText().length());
        etTitle.setText(prefs.title);
        etTitle.setSelection(etTitle.getText().length());
        etAddr.setText(prefs.addrExtra);
        etAddr.setSelection(etAddr.getText().length());

        rgStyle.check(prefs.style == 1 ? R.id.rbPunch : R.id.rbRecord);
        rgTheme.check(prefs.theme == 1 ? R.id.rbBlue : R.id.rbOrange);
        final int origStyle = prefs.style;
        final int origRecord = prefs.sizeRecord;
        final int origPunch = prefs.sizePunch;
        int startSize = prefs.style == 1 ? prefs.sizePunch : prefs.sizeRecord;
        rgSize.check(startSize == 1 ? R.id.rbMid : startSize == 2 ? R.id.rbBig : R.id.rbSmall);
        rgPos.check(prefs.pos == 1 ? R.id.rbPosMid : prefs.pos == 2 ? R.id.rbRight : R.id.rbLeft);
        rgAspect.check(prefs.aspect == 1 ? R.id.rb169 : R.id.rb43);
        cbLandscape.setChecked(prefs.allowLandscape);
        cbSeconds.setChecked(prefs.showSeconds);
        cbConfirm.setChecked(prefs.confirmShot);

        // 施工记录和打卡各存一个大小：点大小写当前样式，切样式时大小跟着跳
        rgSize.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                int sz = checkedId == R.id.rbMid ? 1 : checkedId == R.id.rbBig ? 2 : 0;
                if (rgStyle.getCheckedRadioButtonId() == R.id.rbPunch) {
                    prefs.sizePunch = sz;
                } else {
                    prefs.sizeRecord = sz;
                }
                applyCardLayout();
                refreshWatermarkPreview();
            }
        });

        rgStyle.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.style = checkedId == R.id.rbPunch ? 1 : 0;
                int sz = prefs.style == 1 ? prefs.sizePunch : prefs.sizeRecord;
                rgSize.check(sz == 1 ? R.id.rbMid : sz == 2 ? R.id.rbBig : R.id.rbSmall);
                applyCardLayout();
                refreshWatermarkPreview();
            }
        });

        dialog.findViewById(R.id.btnCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 取消就把刚才点的样式和大小退回去
                prefs.style = origStyle;
                prefs.sizeRecord = origRecord;
                prefs.sizePunch = origPunch;
                applyCardLayout();
                refreshWatermarkPreview();
                dialog.dismiss();
            }
        });

        dialog.findViewById(R.id.btnSave).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.title = etTitle.getText().toString().trim();
                prefs.project = etProject.getText().toString().trim();
                prefs.addrExtra = etAddr.getText().toString().trim();
                int prevAspect = prefs.aspect;
                prefs.aspect = rgAspect.getCheckedRadioButtonId() == R.id.rb169 ? 1 : 0;
                boolean aspectChanged = prevAspect != prefs.aspect;
                prefs.allowLandscape = cbLandscape.isChecked();
                prefs.showSeconds = cbSeconds.isChecked();
                prefs.confirmShot = cbConfirm.isChecked();
                int cp = rgPos.getCheckedRadioButtonId();
                prefs.pos = cp == R.id.rbPosMid ? 1 : cp == R.id.rbRight ? 2 : 0;
                prefs.style = rgStyle.getCheckedRadioButtonId() == R.id.rbPunch ? 1 : 0;
                prefs.theme = rgTheme.getCheckedRadioButtonId() == R.id.rbBlue ? 1 : 0;
                int checked = rgSize.getCheckedRadioButtonId();
                int chosenSize = checked == R.id.rbMid ? 1 : checked == R.id.rbBig ? 2 : 0;
                if (prefs.style == 1) {
                    prefs.sizePunch = chosenSize;
                } else {
                    prefs.sizeRecord = chosenSize;
                }
                prefs.size = chosenSize;
                prefs.save(MainActivity.this);
                dialog.dismiss();

                applyOrientation();
                if (aspectChanged) {
                    // 比例变了，相机输出尺寸也要跟着换，否则画面会被拉长
                    lastRot = -1;
                    closeCamera();
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            openCamera();
                        }
                    }, 400);
                } else {
                    fitPreviewView();
                }
                applyCardLayout();
                refreshWatermarkPreview();
            }
        });

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            window.setLayout((int) (dm.widthPixels * 0.92f), (int) (dm.heightPixels * 0.86f));
        }
    }

    /** 拍完先看：全屏预览，点 ✓ 才保存并分享，点 × 直接丢弃 */
    /**
     * 拍完就地确认：不弹窗、不转场。
     * 冻结帧按取景框原位铺上，底部快门原位变「确认」，左边「重拍」右边「分享」。
     */
    private void showConfirm(final Bitmap photo) {
        if (photo == null) return;
        if (pendingShot != null && pendingShot != photo) {
            pendingShot.recycle();
        }
        pendingShot = photo;
        confirming = true;

        if (confirmShot != null) confirmShot.setImageBitmap(photo);
        // 预览水印先藏起来，照片上已经烧录过了，不然会看到两层
        if (wmCard != null) wmCard.setVisibility(View.GONE);
        if (wmPunch != null) wmPunch.setVisibility(View.GONE);
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        if (zoomBadge != null) zoomBadge.setVisibility(View.GONE);

        boolean landscape = root != null && root.getWidth() > root.getHeight();
        arrangeConfirmBar(landscape);
        positionConfirmShot();
        setConfirmBarVisible(true);
        confirmShot.bringToFront();
        confirmBar.bringToFront();
    }

    /** 退出确认态，回到取景界面 */
    private void exitConfirm() {
        confirming = false;
        if (confirmShot != null) {
            confirmShot.setImageBitmap(null);
            confirmShot.setVisibility(View.GONE);
        }
        setConfirmBarVisible(false);
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
        applyCardLayout();
    }

    /** 左键「重拍」：丢掉这张，马上可以按快门 */
    private void discardShot() {
        Bitmap b = pendingShot;
        pendingShot = null;
        exitConfirm();
        if (b != null) b.recycle();
        toast("已丢弃，重新拍一张", 1600);
    }

    /** 中键「确认」 / 右键「分享」 */
    private void confirmSave(final boolean share) {
        final Bitmap photo = pendingShot;
        if (photo == null) {
            exitConfirm();
            return;
        }
        pendingShot = null;
        exitConfirm();
        if (share) {
            saveAndShare(photo);
        } else {
            saveOnly(photo);
        }
    }

    /** 点确认后：只存相册 */
    private void saveOnly(final Bitmap photo) {
        toast("正在保存…", 1200);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Uri uri = saveToGallery(photo);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        photo.recycle();
                        if (uri != null) {
                            lastSavedUri = uri;
                            if (btnShare != null) {
                                btnShare.setEnabled(true);
                                btnShare.setAlpha(1f);
                            }
                            toast("已保存 · 点「分享」可发微信", 2000);
                        } else {
                            toast(Build.VERSION.SDK_INT < 29 && !hasStoragePermission()
                                    ? "保存失败：缺存储权限，去设置里打开"
                                    : "保存失败，请重试", 3000);
                        }
                    }
                });
            }
        }).start();
    }

    /** 点对勾后：存相册 → 打开分享 */
    private void saveAndShare(final Bitmap photo) {
        toast("正在保存…", 1200);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Uri uri = saveToGallery(photo);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        photo.recycle();
                        if (uri != null) {
                            lastSavedUri = uri;
                            if (btnShare != null) {
                                btnShare.setEnabled(true);
                                btnShare.setAlpha(1f);
                            }
                            shareLastPhoto();
                        } else {
                            toast(Build.VERSION.SDK_INT < 29 && !hasStoragePermission()
                                    ? "保存失败：缺存储权限，去设置里打开"
                                    : "保存失败，请重试", 3000);
                        }
                    }
                });
            }
        }).start();
    }

    /** 调系统分享面板，选微信就能发给群 */
    private void shareLastPhoto() {
        if (lastSavedUri == null) {
            toast("先拍一张照片", 1500);
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("image/jpeg");
            intent.putExtra(Intent.EXTRA_STREAM, lastSavedUri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "分享照片到"));
        } catch (Throwable t) {
            toast("没找到可分享的应用", 2000);
        }
    }

    @Override
    public void onBackPressed() {
        // 确认态下按返回 = 重拍（不保存）
        if (confirming) {
            discardShot();
            return;
        }
        super.onBackPressed();
    }

    private void toast(String msg, int ms) {
        if (hintView == null) return;
        hintView.setText(msg);
        hintView.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideHint);
        ui.postDelayed(hideHint, ms);
    }

    private final Runnable hideHint = new Runnable() {
        @Override
        public void run() {
            if (hintView != null) hintView.setVisibility(View.GONE);
        }
    };
}
