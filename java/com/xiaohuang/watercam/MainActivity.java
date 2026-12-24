package com.xiaohuang.watercam;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.util.DisplayMetrics;
import android.util.Range;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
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
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.util.Size;
import android.view.Display;
import android.view.GestureDetector;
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
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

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
    private TextView btnFlash, btnShare, btnSwitch, btnSettings;
    private ImageView confirmImage;
    private boolean confirmMode = false;
    private Bitmap confirmBitmap;
    private Uri lastSavedUri;
    private View btnShutter;
    private LinearLayout bottomBar, topBar, leftBar;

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
    private boolean flashAvailable = false;
    private boolean takingPhoto = false;
    private boolean opened = false;
    private boolean askedPerm = false;
    private long lastLocRefresh = 0;
    private boolean captureIsFront = false;
    private TextView titleText;

    /** 双指缩放：Camera2 光学/数码变焦，预览与拍照共用同一个倍率 */
    private TextView zoomBadge;
    private ScaleGestureDetector scaleDetector;
    private GestureDetector tapDetector;
    private float maxZoom = 1f;
    private volatile float zoomRatio = 1f;
    private Rect activeArray;

    private Prefs prefs;
    private LocationHelper locationHelper;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** GitHub 自动更新：静默检测，由用户决定是否下载安装 */
    private boolean updateChecking = false;
    private boolean updateDialogOpen = false;
    private DownloadManager updateDownloadMgr;
    private long updateDownloadId = -1;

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
        confirmImage = findViewById(R.id.confirmImage);
        bottomBar = findViewById(R.id.bottomBar);
        topBar = findViewById(R.id.topBar);
        leftBar = findViewById(R.id.leftBar);
        titleText = findViewById(R.id.titleText);
        zoomBadge = findViewById(R.id.zoomBadge);

        cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
        setupZoomGesture();

        btnShutter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (confirmMode) {
                    acceptConfirm();      // 确认态：这个按钮是「确认」
                } else {
                    takePhoto();
                }
            }
        });
        btnSwitch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (confirmMode) {
                    cancelConfirm();      // 确认态：这个按钮是「返回」，回到拍照界面
                    return;
                }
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
                if (isFront) {
                    toast("前置摄像头没有闪光灯", 1800);
                    return;
                }
                if (!flashAvailable) {
                    toast("这台手机没有闪光灯", 1800);
                    return;
                }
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

        displayManager = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, ui);
        }

        applyCardLayout();
        applyPinnedPlace();
        refreshWatermarkPreview();

        // 打开应用后台静默检查 GitHub 新版本，有新版才弹窗
        updateDownloadMgr = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        // Android 13+ 动态注册非系统广播必须声明导出属性，否则启动即 SecurityException
        IntentFilter downloadFilter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateReceiver, downloadFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(updateReceiver, downloadFilter);
        }
        checkUpdate(false);
    }

    /** 把已保存的常用厂区锁定交给定位模块 */
    private void applyPinnedPlace() {
        LocationHelper.PinnedPlace pin = null;
        if (prefs.pinAddr != null && prefs.pinAddr.length() > 0
                && prefs.pinLat != 0 && prefs.pinLon != 0) {
            pin = new LocationHelper.PinnedPlace();
            pin.lat = prefs.pinLat;
            pin.lon = prefs.pinLon;
            pin.radius = prefs.pinRadius > 0 ? prefs.pinRadius : 150;
            String cleaned = LocationHelper.cleanAddress(prefs.pinAddr);
            if (cleaned.length() > 0 && !cleaned.equals(prefs.pinAddr)) {
                prefs.pinAddr = cleaned;      // 旧版锁定的双厂区/镇名地址顺手修正
                prefs.save(this);
            }
            pin.address = prefs.pinAddr;
        }
        locationHelper.setPinned(pin);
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
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, ui);
            scheduleRelayout();
        }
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
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        closeCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(updateReceiver);
        } catch (Throwable ignored) {
        }
        if (bgThread != null) {
            bgThread.quitSafely();
            bgThread = null;
            bgHandler = null;
        }
    }

    @Override
    public void onBackPressed() {
        // 确认界面按返回键 = 返回拍照界面，不退出应用
        if (confirmMode) {
            cancelConfirm();
            return;
        }
        super.onBackPressed();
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
            Boolean hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            flashAvailable = hasFlash != null && hasFlash;
            if (isFront) flashOn = false;
            updateFlashIcon();

            activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            maxZoom = 1f;
            if (Build.VERSION.SDK_INT >= 30) {
                Range<Float> zr = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if (zr != null && zr.getUpper() != null) maxZoom = zr.getUpper();
            } else {
                Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                if (mz != null) maxZoom = mz;
            }
            if (maxZoom < 1f) maxZoom = 1f;
            zoomRatio = 1f;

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
        zoomRatio = 1f;
        maxZoom = 1f;
        activeArray = null;
        ui.removeCallbacks(hideZoomBadge);
        if (zoomBadge != null) zoomBadge.setVisibility(View.GONE);
        // 关相机时顺手把系统手电筒也关掉，避免退回后台还亮着
        try {
            if (cameraId != null) cameraManager.setTorchMode(cameraId, false);
        } catch (Throwable ignored) {
        }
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
    /** 按钮栏锚点：4:3 横屏画面按物理屏幕居中时，按钮继续用这个 root 居中锚点，位置不动 */
    private int buttonAnchorLeft = 0;
    private int lastVw = 0, lastVh = 0, lastRot = -1, lastTop = -1, lastBottom = -1;

    /** 沉浸模式：画面不再给工具条/按钮让位，铺满可用区域 */
    private final int INSET_TOP_DP = 0;
    private final int INSET_BOTTOM_DP = 0;

    private DisplayManager displayManager;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) {}
        @Override public void onDisplayRemoved(int displayId) {}
        @Override public void onDisplayChanged(int displayId) {
            if (displayId == Display.DEFAULT_DISPLAY) scheduleRelayout();
        }
    };

    private int displayRotation() {
        try {
            return getWindowManager().getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            return Surface.ROTATION_0;
        }
    }

    /**
     * 横屏时充电口（机身下端）在屏幕的哪一侧。
     * 自然竖屏充电口在下；向左横转（ROTATION_90）后充电口在右、前置摄像头在左；
     * 向右横转（ROTATION_270）后充电口在左、前置摄像头在右。
     * 快门始终贴充电口一侧，闪光 / 设置浮在前置摄像头一侧的画面里。
     */
    private boolean chargeOnRight() {
        return displayRotation() == Surface.ROTATION_90;
    }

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
        // 竖屏底部给按钮带留出的黑边高度（固定值，不再读 bottomBar 高度，避免互相牵动）；
        // 横屏按钮在侧边黑边，不用竖向预留
        int bottomReserve = portrait ? dp(100) : 0;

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
            // 竖构图的宽 / 高；底部给按钮栏留出黑边，按钮不压画面、不压水印
            float cw2h = 1f / ar;
            int availH = Math.max(dp(240), h - padTop - padBottom - insetTop - bottomReserve);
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
            int availH = Math.max(dp(240), h - padTop - padBottom - insetTop - bottomReserve);
            newLeft = (w - vw) / 2;
            newTop = padTop + insetTop + Math.max(0, (availH - vh) / 2);
            buttonAnchorLeft = newLeft;
        } else {
            newTop = (h - newViewH) / 2;
            if (prefs.aspect == 1) {
                // 16:9 横屏：画面贴向前置摄像头一侧，充电口一侧留出整条黑边放快门；
                // 闪光 / 设置随之浮进预览框，视线中心更自然
                newLeft = chargeOnRight() ? 0 : (w - newViewW);
            } else {
                newLeft = (w - newViewW) / 2;
            }
            buttonAnchorLeft = newLeft;
            if (prefs.aspect == 0) {
                // 4:3 横屏：按物理屏幕正中定位画面，而不是按 root 可用区居中
                // （横屏刘海会让 root 左侧偏移约 114px，导致画面偏向快门一侧）
                int[] loc = new int[2];
                root.getLocationOnScreen(loc);
                android.util.DisplayMetrics real = new android.util.DisplayMetrics();
                getWindowManager().getDefaultDisplay().getRealMetrics(real);
                newLeft = (real.widthPixels - newViewW) / 2 - loc[0];
            }
        }
        boolean rectChanged = newViewW != previewViewW || newViewH != previewViewH
                || newLeft != previewLeft || newTop != previewTop;
        previewViewW = newViewW;
        previewViewH = newViewH;
        previewLeft = newLeft;
        previewTop = newTop;

        if (vw == lastVw && vh == lastVh && rot == lastRot
                && insetTop == lastTop && bottomReserve == lastBottom) {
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
        lastBottom = bottomReserve;

        // 绝对定位到 previewLeft / previewTop：和 applyCardLayout 用同一套坐标，
        // 不受 FrameLayout CENTER+margin 在不同系统版本上的偏移影响
        int layLeft = newLeft + (newViewW - vw) / 2;
        int layTop = newTop + (newViewH - vh) / 2;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(vw, vh);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = layLeft - root.getPaddingLeft();
        lp.topMargin = layTop - root.getPaddingTop();
        textureView.setRotation(rot);
        textureView.setLayoutParams(lp);

        root.post(new Runnable() {
            @Override
            public void run() {
                applyCardLayout();
            }
        });
    }

    // ---------------- 双指缩放 ----------------

    private void setupZoomGesture() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                return !confirmMode && !takingPhoto && maxZoom > 1.01f;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                setZoom(zoomRatio * d.getScaleFactor(), true);
                return true;
            }
        });
        tapDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (confirmMode || maxZoom <= 1.01f) return false;
                // 双击画面：1.0× ↔ 2.0× 快速切换（精细变焦仍用双指捏合）
                setZoom(zoomRatio > 1.01f ? 1f : Math.min(2f, maxZoom), true);
                return true;
            }
        });
        textureView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (confirmMode || takingPhoto) return false;
                boolean handled = scaleDetector.onTouchEvent(ev);
                if (!scaleDetector.isInProgress() && ev.getPointerCount() == 1) {
                    handled |= tapDetector.onTouchEvent(ev);
                }
                return handled;
            }
        });
    }

    private void setZoom(float target, boolean showBadge) {
        float z = Math.max(1f, Math.min(maxZoom, target));
        zoomRatio = z;
        applyZoom();
        if (showBadge) showZoomBadge(z);
    }

    private final Runnable hideZoomBadge = new Runnable() {
        @Override
        public void run() {
            if (zoomBadge != null) zoomBadge.setVisibility(View.GONE);
        }
    };

    private void showZoomBadge(float z) {
        if (zoomBadge == null) return;
        zoomBadge.setText(z < 1.05f ? "1.0×" : String.format(Locale.US, "%.1f×", z));
        zoomBadge.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideZoomBadge);
        ui.postDelayed(hideZoomBadge, 1100);
    }

    /** 把 Camera2 变焦写进预览请求；拍照请求在 takePhoto() 里用同一倍率 */
    private void applyZoom() {
        final float z = zoomRatio;
        if (bgHandler == null) return;
        bgHandler().post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (previewBuilder == null || captureSession == null || cameraDevice == null) return;
                    if (Build.VERSION.SDK_INT >= 30) {
                        previewBuilder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z);
                    } else {
                        previewBuilder.set(CaptureRequest.SCALER_CROP_REGION, cropRegion(z));
                    }
                    captureSession.setRepeatingRequest(previewBuilder.build(), null, bgHandler());
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** API 24~29 用居中裁剪实现数码变焦 */
    private Rect cropRegion(float z) {
        if (activeArray == null || z <= 1.01f) return activeArray;
        int cw = Math.max(1, (int) (activeArray.width() / z));
        int ch = Math.max(1, (int) (activeArray.height() / z));
        int left = Math.max(activeArray.left, activeArray.centerX() - cw / 2);
        int top = Math.max(activeArray.top, activeArray.centerY() - ch / 2);
        return new Rect(left, top,
                Math.min(activeArray.right, left + cw),
                Math.min(activeArray.bottom, top + ch));
    }

    /** 给任意 CaptureRequest 设置当前变焦倍率 */
    private void applyZoomTo(CaptureRequest.Builder builder) {
        if (builder == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio);
        } else if (activeArray != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, cropRegion(zoomRatio));
        }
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
            builder.set(CaptureRequest.FLASH_MODE, flashOn && !isFront && flashAvailable
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            applyZoomTo(builder);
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
                            applyFlash();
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
        final boolean want = flashOn && !isFront && flashAvailable;
        if (bgHandler == null) bgHandler();
        bgHandler().post(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    if (previewBuilder != null && captureSession != null) {
                        previewBuilder.set(CaptureRequest.CONTROL_AE_MODE,
                                CaptureRequest.CONTROL_AE_MODE_ON);
                        previewBuilder.set(CaptureRequest.FLASH_MODE,
                                want ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
                        captureSession.setRepeatingRequest(previewBuilder.build(), null, bgHandler());
                        ok = true;
                    }
                } catch (Throwable ignored) {
                }
                // 兜底：部分机型预览请求里的 TORCH 不生效，直接调系统手电筒
                try {
                    if (cameraId != null) {
                        cameraManager.setTorchMode(cameraId, want);
                        ok = true;
                    }
                } catch (Throwable ignored) {
                }
                if (want && !ok) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast("闪光灯打不开，退出重进再试", 2200);
                        }
                    });
                }
            }
        });
    }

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
        if (takingPhoto) return;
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
            b.set(CaptureRequest.FLASH_MODE, flashOn && !isFront && flashAvailable
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            b.set(CaptureRequest.JPEG_ORIENTATION, getJpegOrientation());
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
            applyZoomTo(b);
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
                // 先不保存：进入确认态，原尺寸显示照片，快门=确认、翻转=返回
                final Bitmap pending = work;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        resetShutter();
                        enterConfirm(pending);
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
        // 用画面真实边界，而不是屏幕居中；横屏让开浮在画面上的闪光 / 设置栏
        int boxLeft = Math.max(0, previewLeft - root.getPaddingLeft());
        int boxRight = Math.max(0, rootW - (previewLeft + pw) - root.getPaddingRight());
        if (landscape) {
            if (chargeOnRight()) boxLeft = Math.max(boxLeft, dp(64));
            else boxRight = Math.max(boxRight, dp(64));
        }

        // 预览水印按照片同样的 3% 底边距贴住画面底边，做到所见即所得
        int visualH = previewViewH > 0 ? previewViewH : ph;
        int pictureBottom = previewTop + visualH;
        int bottomInset = Math.max(side, (int) (visualH * 0.03f));
        int bottomPad = Math.max(0, rootH - pictureBottom - root.getPaddingBottom()) + bottomInset;
        if (!landscape) {
            int barH = (bottomBar != null && bottomBar.getHeight() > 0)
                    ? bottomBar.getHeight() : dp(120);
            // landscape bar is MATCH_PARENT, so right after rotating back its
            // height is still the whole screen; that would push the card away
            if (barH > rootH / 3) barH = dp(120);
            // 只有按钮栏真正压进画面时才抬高水印，留 10dp 呼吸间距；
            // 按钮落在黑边里时水印保持贴画面底边，和照片位置完全一致
            int barTop = (bottomBar != null && bottomBar.getHeight() > 0)
                    ? bottomBar.getTop() : rootH - barH;
            if (barTop < pictureBottom) {
                bottomPad = Math.max(bottomPad, (rootH - barTop) + dp(10));
            }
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
            lp.rightMargin = boxRight + side;
        } else {
            gravity |= Gravity.CENTER_HORIZONTAL;
            lp.leftMargin = 0;
            lp.rightMargin = 0;
        }
        lp.gravity = gravity;
        target.setLayoutParams(lp);

        wmCard.setVisibility((punch || confirmMode) ? View.GONE : View.VISIBLE);
        wmPunch.setVisibility((punch && !confirmMode) ? View.VISIBLE : View.GONE);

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
        layoutConfirmImage();
    }

    private void styleRecordCardBg() {
        // 整块水印垫 50% 黑底，标题条压在上面
        wmCard.setBackgroundColor(0x66000000);
    }

    /** 打卡卡片：40% 黑底 + 左侧主色竖条，与照片水印完全一致的预览 */
    private void stylePunchCardBg(int main, int barW, int cardW) {
        if (wmPunch == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x66000000);
        GradientDrawable bar = new GradientDrawable();
        bar.setColor(main);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{bg, bar});
        ld.setLayerInset(1, 0, 0, Math.max(0, cardW - barW), 0);
        wmPunch.setBackground(ld);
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
            wmAddr.setMaxLines(6);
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
        int main = prefs.theme == 1 ? 0xFF2F6BFF : 0xFFF26A21;
        int barW = Math.max(2, (int) (cardW * 0.006f));
        stylePunchCardBg(main, barW, cardW);

        float rowPx = cardW * 0.030f;
        int padX = Math.max(1, (int) (cardW * 0.015f));
        int padY = (int) (rowPx * 0.62f);
        wmPunch.setPadding(padX, padY, padX, padY);
        int contentW = Math.max(10, cardW - padX * 2);

        float tagText = rowPx * 1.28f;
        applyTagStyle(punchTagText, tagText, main);
        applyTagStyle(pProject, tagText, main);
        pProject.setMaxWidth((int) (cardW * 0.34f));
        if (punchTagText != null) {
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) punchTagText.getLayoutParams();
            lp.rightMargin = (int) (rowPx * 0.5f);
            punchTagText.setLayoutParams(lp);
        }

        pClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 1.95f);
        // 日期空间按卡片宽度走，小卡自动缩一号，不和右上角工程名挤在一起
        int dateMax = (int) (cardW * 0.30f);
        float dateSize = dateMax < rowPx * 8.2f ? rowPx * 0.72f : rowPx * 0.85f;
        pDate.setTextSize(TypedValue.COMPLEX_UNIT_PX, dateSize);
        pDate.setMaxWidth(dateMax);
        pWeather.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);
        pLon.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);
        pAddr.setTextSize(TypedValue.COMPLEX_UNIT_PX, rowPx * 0.86f);
        // 地址/天气/经纬度不越出卡片，长地址自动换行，与照片保持一致
        pWeather.setMaxWidth(contentW);
        pLon.setMaxWidth(contentW);
        pAddr.setMaxWidth(contentW);
        pAddr.setSingleLine(false);
        pAddr.setMaxLines(8);
        pAddr.setEllipsize(null);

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
            // 确认态不显示闪光/设置（保留占位，避免布局跳动）
            leftBar.setVisibility(confirmMode ? View.INVISIBLE : View.VISIBLE);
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

    /** 竖屏顶栏：闪光和设置之间留 4dp，紧凑不挤 */
    private void setTopBarMargin(View v) {
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        mp.leftMargin = 0;
        mp.topMargin = 0;
        mp.bottomMargin = 0;
        mp.rightMargin = (v == btnFlash) ? dp(2) : 0;
        v.setLayoutParams(mp);
    }

    private void setSideMargin(View v) {
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        mp.leftMargin = 0;
        mp.rightMargin = 0;
        mp.topMargin = dp(6);
        mp.bottomMargin = 0;
        v.setLayoutParams(mp);
    }

    private void restyleBarButton(View v, boolean inBar) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        lp.width = dp(44);
        lp.height = dp(44);
        v.setLayoutParams(lp);
    }

    private void updateFlashIcon() {
        if (btnFlash == null) return;
        boolean usable = flashAvailable && !isFront;
        int color = !usable ? 0x80FFFFFF : (flashOn ? uiMainColor() : 0xFFFFFFFF);
        btnFlash.setCompoundDrawableTintList(ColorStateList.valueOf(color));
        btnFlash.setTextColor(color);
    }

    /** 竖屏：底部一排；横屏：竖排贴充电口一侧黑边，快门永远在充电口这边 */
    private void tuneBottomBar(boolean landscape) {
        if (bottomBar == null) return;
        FrameLayout.LayoutParams blp;
        boolean right = landscape && chargeOnRight();
        if (landscape) {
            // 横屏：按钮栏占满充电口一侧的整条黑边，快门自然落在「屏幕边缘 ↔ 预览画面」正中
            int rootW = root.getWidth();
            int blackW = right
                    ? rootW - (buttonAnchorLeft + previewViewW)
                    : buttonAnchorLeft;
            if (blackW < dp(76)) blackW = dp(76);
            blp = new FrameLayout.LayoutParams(blackW, FrameLayout.LayoutParams.MATCH_PARENT,
                    right ? Gravity.END : Gravity.START);
            bottomBar.setOrientation(LinearLayout.VERTICAL);
            bottomBar.setBackgroundResource(right ? R.drawable.bg_side_fade_right : R.drawable.bg_side_fade_left);
            bottomBar.setPadding(0, 0, 0, 0);
        } else {
            // 竖屏：按钮栏占满「预览底边 ↔ 屏幕底边」这条黑边，快门在黑边正中，
            // 既贴不到屏幕下沿，也压不到画面和水印
            int rootH = root.getHeight();
            int picBottom = previewTop + previewViewH;
            int blackH = rootH - picBottom - root.getPaddingBottom();
            if (blackH < dp(76)) blackH = dp(76);
            blp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, blackH,
                    Gravity.TOP | Gravity.START);
            blp.topMargin = Math.max(0, picBottom - root.getPaddingTop());
            bottomBar.setOrientation(LinearLayout.HORIZONTAL);
            bottomBar.setBackgroundResource(R.drawable.bg_bottom_fade);
            bottomBar.setPadding(0, 0, 0, 0);
        }
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setLayoutParams(blp);

        // 闪光 / 设置：横屏贴前置摄像头一侧，16:9 时浮进预览框内
        if (leftBar != null) {
            if (landscape) {
                FrameLayout.LayoutParams llp = (FrameLayout.LayoutParams) leftBar.getLayoutParams();
                llp.gravity = right ? Gravity.START : Gravity.END;
                llp.leftMargin = 0;
                llp.rightMargin = 0;
                leftBar.setLayoutParams(llp);
                leftBar.setBackgroundResource(right ? R.drawable.bg_side_fade_left : R.drawable.bg_side_fade_right);
            } else {
                leftBar.setBackgroundColor(0x00000000);
            }
        }

        // 顶栏：紧贴状态栏、整条铺满；横屏时让开充电口一侧的快门按钮栏
        if (topBar != null) {
            topBar.setPadding(dp(14) + (landscape && !right ? dp(64) : 0), dp(4), dp(10), dp(4));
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
                // 拍照按钮两种比例下统一放大，横竖屏都好按
                setViewSize(b, dp(76));
            } else if (b instanceof TextView) {
                // 翻转 / 分享同步放大，配合更大的字号更容易辨认
                ViewGroup.LayoutParams lp = b.getLayoutParams();
                lp.width = dp(62);
                lp.height = dp(54);
                b.setLayoutParams(lp);
            }
            ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) b.getLayoutParams();
            if (landscape) {
                mp.leftMargin = 0;
                mp.rightMargin = 0;
                // 横屏是右侧竖排：翻转/分享离快门再远一些，别挨太近误触
                if (b == btnSwitch) {
                    mp.topMargin = dp(2);
                    mp.bottomMargin = dp(22);
                } else if (b == btnShare) {
                    mp.topMargin = dp(22);
                    mp.bottomMargin = dp(2);
                } else {
                    mp.topMargin = 0;
                    mp.bottomMargin = 0;
                }
            } else {
                mp.leftMargin = shutter ? dp(24) : 0;
                mp.rightMargin = shutter ? dp(24) : 0;
                mp.topMargin = 0;
                mp.bottomMargin = 0;
            }
            b.setLayoutParams(mp);
        }
        // 底栏尺寸确定后再校正一次取景框，保证按钮永远落在黑边里（参数不变会自动停止）
        if (!landscape && root != null) {
            root.post(new Runnable() {
                @Override
                public void run() {
                    fitPreviewView();
                }
            });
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

        final EditText etPinAddr = dialog.findViewById(R.id.etPinAddr);
        final TextView pinHint = dialog.findViewById(R.id.pinHint);
        final RadioGroup rgStyle = dialog.findViewById(R.id.rgStyle);
        final RadioGroup rgTheme = dialog.findViewById(R.id.rgTheme);
        final RadioGroup rgSize = dialog.findViewById(R.id.rgSize);
        final RadioGroup rgPos = dialog.findViewById(R.id.rgPos);
        final RadioGroup rgAspect = dialog.findViewById(R.id.rgAspect);
        final CheckBox cbLandscape = dialog.findViewById(R.id.cbLandscape);
        final CheckBox cbSeconds = dialog.findViewById(R.id.cbSeconds);
        final CheckBox cbConfirm = dialog.findViewById(R.id.cbConfirm);
        TextView authorText = dialog.findViewById(R.id.authorText);
        String ver = "";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        if (authorText != null) {
            authorText.setText(ver == null || ver.isEmpty()
                    ? "软件作者：王占晶  ·  世耀工程专用"
                    : "软件作者：王占晶  ·  世耀工程专用  ·  v" + ver);
        }
        TextView btnCheckUpdate = dialog.findViewById(R.id.btnCheckUpdate);
        if (btnCheckUpdate != null) {
            btnCheckUpdate.setText("检查新版本（当前 v" + ver + "）");
            btnCheckUpdate.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dialog.dismiss();
                    checkUpdate(true);
                }
            });
        }

        String cleanPin = LocationHelper.cleanAddress(prefs.pinAddr);
        etPinAddr.setText(cleanPin);
        etPinAddr.setSelection(cleanPin.length());
        final String pinDefaultHint = "站在厂区里点「锁定」，以后附近 150 米内拍照固定用上面的地址，不再飘到隔壁厂区；走出范围自动恢复实时定位。";
        if (prefs.pinAddr != null && prefs.pinAddr.length() > 0 && prefs.pinLat != 0 && prefs.pinLon != 0) {
            pinHint.setText("已锁定（附近 " + prefs.pinRadius + " 米内固定用此地址）：" + cleanPin);
        } else {
            pinHint.setText(pinDefaultHint);
        }

        rgStyle.check(prefs.style == 1 ? R.id.rbPunch : R.id.rbRecord);
        rgTheme.check(prefs.theme == 1 ? R.id.rbBlue : R.id.rbOrange);
        final int origStyle = prefs.style;
        final int origTheme = prefs.theme;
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

        // 常用厂区锁定：把当前坐标和准确地址固定下来，挡住 GPS 漂移
        dialog.findViewById(R.id.btnPinHere).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!locationHelper.hasFix) {
                    Toast.makeText(MainActivity.this, "还没定位成功，请稍等几秒再点", Toast.LENGTH_SHORT).show();
                    return;
                }
                String addr = etPinAddr.getText().toString().trim();
                if (addr.length() == 0) addr = locationHelper.address;
                if (addr.length() == 0) {
                    Toast.makeText(MainActivity.this, "还没取到地址，请先在上面填准确地址", Toast.LENGTH_SHORT).show();
                    return;
                }
                prefs.pinAddr = addr;
                prefs.pinLat = locationHelper.lat;
                prefs.pinLon = locationHelper.lon;
                prefs.pinRadius = 150;
                prefs.save(MainActivity.this);
                applyPinnedPlace();
                pinHint.setText("已锁定（附近 150 米内固定用此地址）：" + addr);
                Toast.makeText(MainActivity.this, "已锁定常用厂区，附近 150 米内不再漂移", Toast.LENGTH_SHORT).show();
            }
        });

        dialog.findViewById(R.id.btnPinClear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.pinAddr = "";
                prefs.pinLat = 0;
                prefs.pinLon = 0;
                prefs.pinRadius = 150;
                prefs.save(MainActivity.this);
                applyPinnedPlace();
                etPinAddr.setText("");
                pinHint.setText(pinDefaultHint);
                locationHelper.refreshNow();
                Toast.makeText(MainActivity.this, "已清除锁定，恢复实时定位", Toast.LENGTH_SHORT).show();
            }
        });

        // 配色即时生效：点一下橙色，水印和整个设置界面马上跟着变
        rgTheme.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                prefs.theme = checkedId == R.id.rbBlue ? 1 : 0;
                styleDialogTheme(dialog);
                applyCardLayout();
                refreshWatermarkPreview();
            }
        });

        dialog.findViewById(R.id.btnCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 取消就把刚才点的样式、大小和配色退回去
                prefs.style = origStyle;
                prefs.theme = origTheme;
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
        styleDialogTheme(dialog);
        Window window = dialog.getWindow();
        if (window != null) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            boolean land = dm.widthPixels > dm.heightPixels;
            int w = land ? Math.min((int) (dm.widthPixels * 0.92f), dp(460))
                    : (int) (dm.widthPixels * 0.92f);
            int h = (int) (dm.heightPixels * (land ? 0.90f : 0.86f));
            window.setLayout(w, h);
        }
    }

    /** 全局主色：蓝(默认) / 橙 */
    private int uiMainColor() {
        return prefs != null && prefs.theme == 1 ? 0xFF2F6BFF : 0xFFF26A21;
    }

    private int uiTitleStartColor() {
        return prefs != null && prefs.theme == 1 ? 0xFF2F7BFF : 0xFFF97316;
    }

    private int uiTitleEndColor() {
        return prefs != null && prefs.theme == 1 ? 0xFF1B4FD6 : 0xFFE2570A;
    }

    /** 设置界面跟随全局配色：标题条、主按钮、单选/复选全部换色 */
    private void styleDialogTheme(Dialog dialog) {
        if (dialog == null) return;
        int main = uiMainColor();
        View title = dialog.findViewById(R.id.dlgTitle);
        if (title != null) {
            GradientDrawable g = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{uiTitleStartColor(), uiTitleEndColor()});
            float r = 20f * getResources().getDisplayMetrics().density;
            g.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            title.setBackground(g);
        }
        int[] primaryIds = new int[]{R.id.btnPinHere, R.id.btnSave, R.id.btnUpdateNow};
        for (int id : primaryIds) {
            View v = dialog.findViewById(id);
            if (v != null) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(main);
                g.setCornerRadius(12f * getResources().getDisplayMetrics().density);
                v.setBackground(g);
            }
        }
        ColorStateList tint = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{main, 0xFFB4BCC8});
        View content = dialog.getWindow() != null ? dialog.getWindow().getDecorView() : null;
        if (content != null) tintChecks(content, tint);
    }

    private void tintChecks(View v, ColorStateList tint) {
        if (v instanceof CompoundButton) {
            ((CompoundButton) v).setButtonTintList(tint);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tintChecks(g.getChildAt(i), tint);
        }
    }

    // ---------------- 拍照确认：照片和取景一样大，按钮就地切换 ----------------

    /** 进入确认态：照片按取景画面原尺寸显示；快门变确认、翻转变返回 */
    private void enterConfirm(final Bitmap photo) {
        if (photo == null || photo.isRecycled()) return;
        if (confirmImage == null) {
            photo.recycle();
            return;
        }
        if (confirmBitmap != null && confirmBitmap != photo && !confirmBitmap.isRecycled()) {
            confirmImage.setImageBitmap(null);
            confirmBitmap.recycle();
        }
        confirmBitmap = photo;
        confirmMode = true;
        confirmImage.setImageBitmap(photo);
        applyConfirmButtons();
        applyCardLayout();
        if (hintView != null) hintView.setVisibility(View.GONE);
    }

    /** 退出确认态，恢复拍照界面（不负责回收位图） */
    private void leaveConfirm() {
        confirmMode = false;
        if (confirmImage != null) {
            confirmImage.setImageBitmap(null);
            confirmImage.setVisibility(View.GONE);
        }
        applyConfirmButtons();
        applyCardLayout();
        refreshWatermarkPreview();
    }

    /** 确认：保存并分享 */
    private void acceptConfirm() {
        if (!confirmMode || confirmBitmap == null) return;
        final Bitmap photo = confirmBitmap;
        confirmBitmap = null;
        // 保存期间先锁住快门，避免连点又触发拍照
        if (btnShutter != null) btnShutter.setEnabled(false);
        leaveConfirm();
        saveAndShare(photo);
    }

    /** 返回：丢掉这张照片，回到取景画面重新拍 */
    private void cancelConfirm() {
        if (!confirmMode) return;
        final Bitmap photo = confirmBitmap;
        confirmBitmap = null;
        leaveConfirm();
        if (photo != null && !photo.isRecycled()) photo.recycle();
        toast("已返回，重新拍一张", 1600);
    }

    /** 确认态按钮：快门=确认（绿勾），翻转=返回（箭头）；其余按钮隐藏但保留占位，位置不跳 */
    private void applyConfirmButtons() {
        if (btnSwitch == null || btnShutter == null) return;
        if (confirmMode) {
            btnSwitch.setText("返回");
            btnSwitch.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_back, 0, 0);
            btnShutter.setBackgroundResource(R.drawable.btn_confirm);
            if (btnShare != null) btnShare.setVisibility(View.INVISIBLE);
            if (btnFlash != null) btnFlash.setVisibility(View.INVISIBLE);
            if (btnSettings != null) btnSettings.setVisibility(View.INVISIBLE);
        } else {
            btnSwitch.setText("翻转");
            btnSwitch.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_camera_flip, 0, 0);
            btnShutter.setBackgroundResource(R.drawable.btn_shutter);
            if (btnShare != null) btnShare.setVisibility(View.VISIBLE);
            if (btnFlash != null) btnFlash.setVisibility(View.VISIBLE);
            if (btnSettings != null) btnSettings.setVisibility(View.VISIBLE);
        }
        if (leftBar != null) {
            boolean landscape = root != null && root.getWidth() > root.getHeight();
            leftBar.setVisibility(landscape ? (confirmMode ? View.INVISIBLE : View.VISIBLE) : View.GONE);
        }
    }

    /** 确认照片铺在和取景画面完全相同的区域，不缩小、不裁切 */
    private void layoutConfirmImage() {
        if (confirmImage == null) return;
        if (!confirmMode) {
            confirmImage.setVisibility(View.GONE);
            return;
        }
        if (root == null) return;
        int w = previewViewW, h = previewViewH, left = previewLeft, top = previewTop;
        // 取景框可能旋转过，用它的实际中心算可视区域，保证和预览严丝合缝
        if (textureView != null && textureView.getWidth() > 0 && textureView.getHeight() > 0
                && previewViewW > 0 && previewViewH > 0) {
            int cx = textureView.getLeft() + textureView.getWidth() / 2;
            int cy = textureView.getTop() + textureView.getHeight() / 2;
            left = cx - previewViewW / 2;
            top = cy - previewViewH / 2;
        }
        if (w <= 0 || h <= 0) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) confirmImage.getLayoutParams();
        lp.width = w;
        lp.height = h;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = Math.max(0, left - root.getPaddingLeft());
        lp.topMargin = Math.max(0, top - root.getPaddingTop());
        lp.rightMargin = 0;
        lp.bottomMargin = 0;
        confirmImage.setLayoutParams(lp);
        confirmImage.setVisibility(View.VISIBLE);
    }

    /** 点确认后：存相册 → 打开分享 */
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
                        resetShutter();     // 保存结束，放开快门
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

    // ---------------- GitHub 自动更新：检测与安装分离，决定权归用户 ----------------

    private String currentVersionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** manual=true 时主动检查并反馈结果；false 为打开应用时静默检查 */
    private void checkUpdate(final boolean manual) {
        if (updateChecking || updateDialogOpen) return;
        updateChecking = true;
        final String current = currentVersionName();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final UpdateChecker.Release rel = UpdateChecker.fetchLatest();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        updateChecking = false;
                        if (isFinishing() || isDestroyed()) return;
                        if (rel == null) {
                            if (manual) toast("检查更新失败，请检查网络后重试", 2500);
                            return;
                        }
                        if (UpdateChecker.compareVersion(rel.version, current) <= 0) {
                            if (manual) toast("已经是最新版本 v" + current, 2200);
                            return;
                        }
                        if (!manual && prefs.ignoreVersion != null
                                && prefs.ignoreVersion.equals(rel.tag)) {
                            return;
                        }
                        showUpdateDialog(rel, current);
                    }
                });
            }
        }).start();
    }

    private void showUpdateDialog(final UpdateChecker.Release rel, String current) {
        if (updateDialogOpen || isFinishing()) return;
        updateDialogOpen = true;
        final Dialog dialog = new Dialog(this, R.style.AppDialog);
        dialog.setContentView(R.layout.dialog_update);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                updateDialogOpen = false;
            }
        });

        ((TextView) dialog.findViewById(R.id.dlgTitle)).setText("发现新版本 v" + rel.version);
        String sub = "当前 v" + current + "  →  新版 v" + rel.version;
        if (rel.publishedAt != null && rel.publishedAt.length() >= 10) {
            sub += "  ·  " + rel.publishedAt.substring(0, 10);
        }
        ((TextView) dialog.findViewById(R.id.updateSub)).setText(sub);
        ((TextView) dialog.findViewById(R.id.updateNotes)).setText(
                rel.notes.isEmpty() ? "优化了界面与稳定性" : rel.notes);

        dialog.findViewById(R.id.btnUpdateNow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
                startUpdateDownload(rel);
            }
        });
        dialog.findViewById(R.id.btnUpdateLater).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.findViewById(R.id.btnIgnoreVersion).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.ignoreVersion = rel.tag;
                prefs.save(MainActivity.this);
                dialog.dismiss();
            }
        });

        dialog.show();
        styleDialogTheme(dialog);
        Window window = dialog.getWindow();
        if (window != null) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            boolean land = dm.widthPixels > dm.heightPixels;
            int w = land ? Math.min((int) (dm.widthPixels * 0.80f), dp(460))
                    : (int) (dm.widthPixels * 0.90f);
            int h = (int) (dm.heightPixels * (land ? 0.88f : 0.72f));
            window.setLayout(w, h);
        }
    }

    /** 仅在用户点「立即更新」后调用系统下载管理器，不自动安装 */
    private void startUpdateDownload(UpdateChecker.Release rel) {
        if (updateDownloadMgr == null) {
            updateDownloadMgr = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        }
        if (updateDownloadMgr == null) {
            toast("系统下载服务不可用", 2500);
            return;
        }
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(rel.apkUrl));
            req.setTitle("世耀工程相机 v" + rel.version);
            req.setDescription("正在下载新版本安装包");
            req.setMimeType("application/vnd.android.package-archive");
            req.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI
                    | DownloadManager.Request.NETWORK_MOBILE);
            req.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                    "shiyao-watercam-v" + rel.version + ".apk");
            updateDownloadId = updateDownloadMgr.enqueue(req);
            toast("已开始下载 v" + rel.version + "，完成后会提示安装", 3000);
        } catch (Throwable t) {
            toast("下载失败，请检查网络或到 GitHub 手动下载", 3000);
        }
    }

    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id < 0 || id != updateDownloadId || updateDownloadMgr == null) return;
            updateDownloadId = -1;
            DownloadManager.Query query = new DownloadManager.Query();
            query.setFilterById(id);
            Cursor c = updateDownloadMgr.query(query);
            if (c == null) return;
            try {
                if (c.moveToFirst()) {
                    int status = c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS));
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        Uri uri = updateDownloadMgr.getUriForDownloadedFile(id);
                        if (uri != null) installApk(uri);
                    } else {
                        toast("更新包下载失败，请重试或手动下载", 3000);
                    }
                }
            } finally {
                c.close();
            }
        }
    };

    /** 拉起系统安装器，最终是否安装仍由用户在系统弹窗里确认 */
    private void installApk(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable t) {
            toast("无法打开安装器，请在手机「下载」目录手动安装 APK", 3500);
        }
    }
}
