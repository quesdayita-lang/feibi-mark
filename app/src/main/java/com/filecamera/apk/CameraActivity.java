package com.filecamera.apk;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.MediaActionSound;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;
import androidx.exifinterface.media.ExifInterface;


import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.lang.ref.WeakReference;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class CameraActivity extends AppCompatActivity {

    // region --- 常量和成员变量 ---
    private static final String TAG = "CameraActivity";
    
    private static final int REQUEST_PERMISSIONS = 101;
    private static final long LOCATION_TIMEOUT_MS = 5000L;
    // GPS 优先策略：GPS 定位在此时间窗口内仍有效时，忽略网络定位结果
    private static final long GPS_PRIORITY_TIMEOUT_MS = 15000L;
    private static final int MAX_WATERMARK_LINE_WIDTH_DP = 260;
    private static final String[] REQUIRED_PERMISSIONS = {
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
    };
    private volatile boolean isActivityResumed = false;
    /** 页面跳转的节流时间戳（防连点误开两个页面） */
    private long lastNavMs = 0;
    // 视图控件
    private TextureView previewView;
    private View previewContainer;
    private ImageButton captureButton;
    private LinearLayout watermarkContainer;
    private ImageButton flashButton;
    private ImageButton exitButton;
    // 顶栏的本次拍摄计数
    private TextView sessionCountText;
    private int sessionShotCount = 0;
    // 变焦按钮（显示当前倍数；点击展开/收起上方变焦浮层）
    private TextView zoomButton;
    // 变焦档位：横排小纸片，常驻画面右下角
    private LinearLayout zoomPanel;
    private LinearLayout zoomOptionsRow;
    private boolean zoomDockOpen = false;
    private final List<Float> availableZoomRatios = new ArrayList<>();
    /**
     * 变焦档位固定三档：广角 0.5x / 标准 1x / 长焦 2x。
     *
     * <p>设备做不到 0.5x 时（多数机器的逻辑相机下限是 0.6x），点它会自动落到最小可用倍数，
     * 不会出现"点了没反应"的空档。</p>
     */
    private static final float[] ZOOM_PRESETS = {0.5f, 1.0f, 2.0f};
    // 拍照提示音
    private MediaActionSound mediaActionSound;

    // region --- 连续拍照会话 ---
    /** 打开相机时由前端传入的目标目录 id（照片直接入库到这个目录） */
    public static final String EXTRA_TARGET_DIR_ID = "com.filecamera.apk.extra.TARGET_DIR_ID";
    /** 入库器：合成完成后立刻把照片写进库（SQLite 是唯一事实来源） */
    private FileImporter fileImporter;
    private String targetDirId = "root";
    // 是否有照片正在处理：期间禁用快门与退出，保证「已拍的照片一定不丢」
    // （照片处理是同步的，这个标记同时挡住「点快门连击」和「处理中退出」两件事）
    private volatile boolean isCaptureProcessing = false;
    // 处理过程中用户已要求退出：等当前照片保存完成后自动带结果退出
    private boolean pendingFinishAfterCapture = false;
    // 本次会话是否已提示过 GPS 无效（避免每拍一张都弹一次挡住快门）
    private boolean gpsWarningShown = false;
    // endregion

    // region --- 录像（边录边烧：水印直接合成进 MP4）---
    private TextView modeTabVideo;
    private TextView recordingTimer;
    private volatile boolean isRecording = false;
    private boolean isVideoMode = false;
    private long recordStartMs = 0;
    private FileImporter.VideoTicket videoTicket;
    /** 录制中暂停/退出时，等收尾完成后关闭相机 */
    private boolean pausedWhileRecording = false;
    private final Handler recordTimerHandler = new Handler(Looper.getMainLooper());
    private final Runnable recordTimerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isRecording || recordingTimer == null) return;
            long ms = System.currentTimeMillis() - recordStartMs;
            recordingTimer.setText(String.format(Locale.CHINA, "REC  %02d:%02d", ms / 60000, (ms / 1000) % 60));
            recordTimerHandler.postDelayed(this, 500);
        }
    };
    // endregion

    // Camera2 控制器
    private Camera2Controller camera2Controller;
    /** 快门瞬间抓拍的水印快照，等照片真正落盘后继续处理 */
    private CapturedState pendingCapturedState;

    // 手势和方向
    private ScaleGestureDetector scaleGestureDetector;
    private OrientationEventListener orientationEventListener;
    private int currentRotation = Surface.ROTATION_0;
    private static final int ORIENTATION_HYSTERESIS = 20;

    // 定位服务
    private LocationManager locationManager;
    private LocationListener locationListener;
    private double lat = 0, lon = 0, alt = 0;
    private long locationTime = 0;
    // 最近一次 GPS 定位的时间，用于 GPS 优先策略（网络定位仅在 GPS 超时时使用）
    private long gpsLocationTime = 0;

    // 外部API数据
    private boolean hasWeatherItem = false;
    private String weatherAdcode = null;
    private boolean hasAddressItem = false;
    private volatile String currentAddress = "获取地址中..."; // [Data]

    // 上次有效的定位/地址缓存：GPS 弱时兜底（存在偏好里，重启也在）
    private static final String PREFS_LOC_CACHE = "location_cache";
    private double cachedLat, cachedLon;
    private String cachedAddress = "";
    private long cachedLocTime;
    private volatile boolean isFetchingAddress = false;

    // 道路匹配
    private static final long MATCH_INTERVAL_MS = 5000;
    private volatile boolean isMatchingRoad = false;
    private long lastMatchRequestTime = 0;
    private RoadDatabaseHelper roadDatabaseHelper;
    private volatile RoadDatabaseHelper.RoadLocationMatch currentRoadMatch = null; // [Data]
    private int currentFlashMode = Camera2Controller.FLASH_OFF; // 闪光灯状态

    // UI更新循环
    private final Handler uiUpdateHandler = new Handler(Looper.getMainLooper());
    private final Runnable uiUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            // 1. 定时更新 "time" 类型的字段
            updateDynamicItemsByType("time", getCurrentTimeText());
            
            // 2. 检查GPS是否过期
            if (!isLocationValid()) {
                // GPS过期，重置所有依赖GPS的数据和UI
                resetGpsDependentData();
            }

            // 3. 检查天气（手动/自动统一入口：仅adcode来源不同——配置读取 vs GPS实时解析）
            if (hasWeatherItem) {
                boolean isAutoAdcode = weatherAdcode == null || weatherAdcode.trim().isEmpty();
                // 自动模式需等GPS就绪才能解析adcode；手动模式不依赖GPS
                if (!isAutoAdcode || isLocationValid()) {
                    GaodeApi.requestWeatherUpdateIfStale(CameraActivity.this, weatherAdcode, lon, lat, new GaodeApi.WeatherCallback() {
                        @Override
                        public void onWeatherUpdated(String weatherInfo) {
                            runOnUiThread(() -> {
                                updateDynamicItemsByType("weather", friendlyText(weatherInfo));
                            });
                        }
                    });
                }
                // 自动模式GPS未就绪时保持当前显示（"获取中..."），等待下一秒轮询
            }
            
            // 4. 录像中：把当前水印重新画进视频帧（每秒一次，时间/GPS 变化都能跟上）
            if (isRecording && camera2Controller != null && showVideoWatermark) {
                camera2Controller.updateLiveWatermark(buildVideoWatermarkJson(System.currentTimeMillis()));
            }

            // 低配机把轮询降到 2 秒一次，减少主线程压力
            uiUpdateHandler.postDelayed(this, CameraPrefs.uiRefreshMs(CameraActivity.this));
        }
    };

    // 配置与状态
    private CameraConfig cameraConfig;
    private WatermarkConfig watermarkConfig;
    private QrCodeConfig qrCodeConfig;
    /** 上一次解析过的配置原文：回到页面时据此判断是否需要重建水印预览。 */
    private String lastLoadedConfig = "";
    /**
     * 照片后处理线程：解码 → 旋转 → 烧水印 → 重编码 → 写相册 → 入库。
     * 全部离线执行，主线程只负责「按下快门」和「弹出确认页」，
     * 这样快门响应不再被一张 12MP 图的重编码拖住。
     */
    private final java.util.concurrent.ExecutorService photoExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "photo-pipeline");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
    /** 正在后台落盘的照片数量：退出/关闭时要等它们写完，保证「拍到的都在」。 */
    private final java.util.concurrent.atomic.AtomicInteger pendingSaves =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private boolean showWatermark = false;
    private boolean showQrCode = false;
    /** 照片/录像的水印开关是分开的：现场经常只要照片带水印，视频要干净画面 */
    private boolean showPhotoWatermark = true;
    private boolean showVideoWatermark = true;
    private float targetAspectRatio = 16f / 9f;

    // region --- 水印位置/大小可视化调整 ---
    /** 长按水印进入调整模式：单指拖动改位置、双指缩放改大小 */
    private boolean wmAdjustMode = false;
    private boolean wmDragging = false;
    private final Runnable wmLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            enterWatermarkAdjustMode();
        }
    };
    private float wmDownRawX, wmDownRawY;
    private float wmStartTransX, wmStartTransY;
    private float wmDragOriginX, wmDragOriginY;
    private float wmAdjustScaleBackup = 1f;
    private float[] wmAdjustPosBackup = new float[]{Float.NaN, Float.NaN, Float.NaN, Float.NaN};
    // endregion
    // 模式选择（普通/自拍）两个标签
    private TextView modeTabPhoto;
    private ImageButton switchCameraButton;
    private int currentLensFacing = Camera2Controller.LENS_FACING_BACK; // 当前摄像头方向

    // [Refactored] 水印数据和视图的单一来源
    // 1. 数据存储 (单一数据源)
    private final Map<String, String> watermarkDataStore = new java.util.concurrent.ConcurrentHashMap<>();
    // 2. 视图映射 (ID -> TextView)
    private final Map<String, WeakReference<TextView>> watermarkViewMap = new HashMap<>();
    private int lastWatermarkWidth = 0;
    private int lastWatermarkHeight = 0;
    /** 水印图标（院徽等）缩放结果缓存，避免重建视图时反复解码同一张图。 */
    private final android.util.LruCache<String, Bitmap> iconCache = new android.util.LruCache<>(8);
    private android.view.ViewTreeObserver.OnGlobalLayoutListener watermarkLayoutListener;
    
    // [Refactored] 类型处理器 (仅用于获取 *初始* 值)
    private final Map<String, TypeHandler> typeHandlers = new HashMap<String, TypeHandler>() {{
        // 静态类型：返回配置中的 value
        put("string", item -> item.value);
        put("input", item -> item.value);
        // [新增] input_auto_save 初始值处理与 input 相同
        put("input_auto_save", item -> item.value); 
        
        // 动态类型：返回当前的默认/初始值
        put("road", item -> getCurrentRoadText());
        put("camera_coord", item -> getCurrentCoordText());
        put("camera_pile", item -> getCurrentPileText());
        put("time", item -> getCurrentTimeText());
        put("weather", item -> getCurrentWeatherText());
        put("address", item -> getCurrentAddressText());
    }};
    // endregion

    // region --- Activity 生命周期 ---
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final long t0 = android.os.SystemClock.uptimeMillis();
        setContentView(R.layout.activity_camera);
        // 相机会话可能持续较久（连续拍摄），拍摄期间保持屏幕常亮（与主界面 wakelock 同一套机制）
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // 0. 前端传入的目标目录（照片直接入库到这个目录）
        String extraDirId = getIntent().getStringExtra(EXTRA_TARGET_DIR_ID);
        if (extraDirId != null && !extraDirId.trim().isEmpty()) {
            targetDirId = extraDirId;
        }

        // 1. 处理返回键逻辑：与右上角退出按钮一致——退出即交付本次会话已拍照片
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                requestExit();
            }
        });

        // ---------------------------------------------------------------
        // 启动关键路径：只保留「把相机开起来」必须做的事。
        // 数据库 / 配置文件 / 会话目录 / 水印视图这些不阻塞第一帧，全部推到
        // postStartInit（首帧之后）再执行——冷启动时用户先看到预览，再看到水印。
        // ---------------------------------------------------------------
        initViews();
        camera2Controller = new Camera2Controller(this, previewView, cameraListener);
        initGestureDetectors();
        initOrientationListener();
        // 画幅比例来自配置，必须在 openCamera 之前读到（SharedPreferences，无文件 IO）
        parseConfig(WatermarkConfigManager.getInstance(this).getConfig());
        // 低配模式/水印开关/录像画质等开关类设置
        applyRuntimePrefs();

        Log.i(TAG, "onCreate 关键路径 " + (android.os.SystemClock.uptimeMillis() - t0) + "ms");

        previewView.post(this::postStartInit);
    }

    /**
     * 首帧之后执行的「非关键」初始化。
     * 放在这里的东西都有一个共同点：晚几十毫秒不影响拍第一张照片。
     */
    private void postStartInit() {
        if (isFinishing() || isDestroyed()) return;
        final long t0 = android.os.SystemClock.uptimeMillis();
        haptic();
        fileImporter = new FileImporter(this);
        roadDatabaseHelper = new RoadDatabaseHelper(this);
        loadLocationCache();
        HotDev.restorePunchPrefs(this);
        // Key 不再从公共目录回填：重装/清数据后就该是空的，需要时由用户自己填
        HotDev.purgeGaodeBackup(this);
        importConfigIfEmpty();
        // 只有把配置放在共享目录（Download/DSH-Go）时才需要「所有文件访问」权限；
        // 默认的应用专属目录不需要任何存储权限，不必打扰用户。
        if (StoragePaths.usingShared()) {
            ensureAllFilesAccess();
        }
        initLocationServices(); // 仅初始化服务，不请求更新

        // 预加载拍照提示音，避免拍照时首次加载产生延迟
        mediaActionSound = new MediaActionSound();
        mediaActionSound.load(MediaActionSound.SHUTTER_CLICK);

        // 开启本次拍照会话：本次拍摄的所有照片都累积在同一个会话目录里，退出时统一交付给前端
        try {
            CameraSessionStore.beginSession(this);
        } catch (IOException e) {
            Log.e(TAG, "开启拍照会话失败", e);
        }

        checkForWeatherItem();
        checkForAddressItem();

        GaodeApi.resetApiCallFailedFlag();
        loadInitialCaches();
        if (showWatermark) {
            watermarkContainer.setVisibility(showPhotoWatermark ? View.VISIBLE : View.GONE);
            if (showPhotoWatermark) setupWatermarkPreview();
        }

        if (!allPermissionsGranted() || (!audioPermissionGranted()
                && !getSharedPreferences("camera", MODE_PRIVATE)
                .getBoolean("audio_permission_asked", false))) {
            requestPermissionsIfNeeded();
        }
        Log.i(TAG, "postStartInit 耗时 " + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
    }

    /** 入库器懒加载：首帧之后才创建，提前用到时兜底。 */
    private FileImporter importer() {
        if (fileImporter == null) fileImporter = new FileImporter(this);
        return fileImporter;
    }

    @Override
    protected void onPause() {
        super.onPause();
        isActivityResumed = false;
        dismissZoomPanelImmediately();
        if (orientationEventListener != null) {
            orientationEventListener.disable();
        }
        stopLocationUpdates(); // 停止位置更新
        uiUpdateHandler.removeCallbacks(uiUpdateRunnable); // 停止UI更新循环
        if (showWatermark && watermarkLayoutListener != null) {
            watermarkContainer.getViewTreeObserver().removeOnGlobalLayoutListener(watermarkLayoutListener);
        }
        if (isRecording) {
            // 先让控制器收尾（编码器 EOS → fMP4 落盘），收尾完成后回调里再关相机
            pausedWhileRecording = true;
            stopRecording();
        } else if (camera2Controller != null) {
            camera2Controller.stop();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;

        // 没有高德 Key 时晚一点再引导，别和相机首帧抢时间
        uiUpdateHandler.removeCallbacks(keyGuideTask);
        uiUpdateHandler.postDelayed(keyGuideTask, 1500);

        // 重新加载配置，确保 adcode 等设置变更后能及时生效。
        // 关键优化：配置没变就整段跳过——从相册/设置页返回时不再重建一遍水印视图。
        try {
            // 开关类设置（低配/水印/画质）存在偏好里，回到页面时重新读一遍
            applyRuntimePrefs();
            String latestConfig = WatermarkConfigManager.getInstance(this).getConfig();
            String fingerprint = latestConfig + "#" + punchFingerprint();
            if (!fingerprint.equals(lastLoadedConfig)) {
                lastLoadedConfig = fingerprint;
                JSONObject root = new JSONObject(latestConfig);
                if (root.has("camera")) {
                    // 拍摄比例（16:9 / 4:3）也属于相机参数，回到页面时重新生效
                    parseCamera(root.getJSONObject("camera"));
                }
                if (root.has("watermark")) {
                    parseWatermark(root.getJSONObject("watermark"));
                    // 样式可能在设置页被改过：回到相机时重建预览，保证所见即所得
                    if (showWatermark && !isRecording) {
                        try {
                            setupWatermarkPreview();
                        } catch (Throwable t) {
                            Log.e(TAG, "重建水印预览失败", t);
                        }
                    }
                    checkForWeatherItem();
                    checkForAddressItem();
                    if (hasWeatherItem) {
                        GaodeApi.loadWeatherFromCache(this, weatherAdcode);
                    }
                }
            } else if (showWatermark) {
                // 配置没变，只同步一下「照片水印」这种纯开关，视图不用重建
                watermarkContainer.setVisibility(showPhotoWatermark ? View.VISIBLE : View.GONE);
            }
        } catch (Exception e) {
            Log.e(TAG, "onResume 重新加载配置失败", e);
        }

        // [Refactored] 不再重建UI，而是重置数据
        if (!isLocationValid()) {
            currentAddress = "获取地址中...";
            locationTime = 0;
            currentRoadMatch = null;

            if (showWatermark) {
                // 仅重置依赖GPS的数据和UI，而不是重建所有
                resetGpsDependentData(); 
            }
        }
        if (showWatermark && watermarkLayoutListener != null) {
            // 重置上一次的尺寸，以便在 onResume 时强制刷新一次位置
            lastWatermarkWidth = 0;
            lastWatermarkHeight = 0;
            watermarkContainer.getViewTreeObserver().addOnGlobalLayoutListener(watermarkLayoutListener);
        }        
        if (allPermissionsGranted()) {
            if (camera2Controller != null) {
                camera2Controller.setTargetRotation(currentRotation);
            }
            startCameraIfReady();
            startLocationUpdates(); // 开始位置更新
            uiUpdateHandler.post(uiUpdateRunnable); // 启动UI更新循环
        }
        if (orientationEventListener != null && orientationEventListener.canDetectOrientation()) {
            orientationEventListener.enable();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 录像中直接销毁：先停录，收尾会把已录分片入库
        if (isRecording) {
            stopRecording();
        }
        recordTimerHandler.removeCallbacksAndMessages(null);
        if (camera2Controller != null) {
            camera2Controller.release();
            camera2Controller = null;
        }
        if (mediaActionSound != null) {
            mediaActionSound.release();
            mediaActionSound = null;
        }
    }
    // endregion

    // region --- 初始化方法 ---
    /** 原生相机控件的统一轻震动反馈；没有马达的设备静默忽略。 */
    private void haptic() {
        try {
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager manager = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = manager != null ? manager.getDefaultVibrator() : null;
            } else {
                vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(12);
            }
        } catch (Exception ignored) {
        }
    }

    private void initViews() {
        previewView = findViewById(R.id.previewView);
        previewContainer = findViewById(R.id.previewContainer);
        captureButton = findViewById(R.id.captureButton);
        flashButton = findViewById(R.id.flashButton);
        modeTabPhoto = findViewById(R.id.modeTabPhoto);
        switchCameraButton = findViewById(R.id.switchCameraButton);
        if (switchCameraButton != null) {
            switchCameraButton.setOnClickListener(v -> {
                haptic();
                toggleLensFacing();
            });
        }
        modeTabVideo = findViewById(R.id.modeTabVideo);
        recordingTimer = findViewById(R.id.recordingTimer);
        if (modeTabVideo != null) {
            modeTabVideo.setOnClickListener(v -> {
                haptic();
                switchVideoMode(true);
            });
        }
        watermarkContainer = findViewById(R.id.watermarkContainer);
        exitButton = findViewById(R.id.exitButton);
        sessionCountText = findViewById(R.id.sessionCountText);
        updateSessionCount();
        zoomButton = findViewById(R.id.zoomButton);
        zoomButton.setOnClickListener(v -> {
            haptic();
            toggleZoomPanel();
        });
        zoomPanel = findViewById(R.id.zoomPanel);
        zoomOptionsRow = findViewById(R.id.zoomOptionsRow);
        if (zoomPanel != null) {
            // 浮层自己消费点击，避免穿透到下层水印
            zoomPanel.setOnClickListener(v -> haptic());
        }
        captureButton.setOnClickListener(v -> {
            haptic();
            takePhoto();
        });
        flashButton.setOnClickListener(v -> {
            haptic();
            cycleFlashMode();
        });
        final GuideOverlayView guide = findViewById(R.id.guideOverlay);
        android.view.View gridButton = findViewById(R.id.gridButton);
        if (gridButton != null && guide != null) {
            gridButton.setOnClickListener(v -> {
                haptic();
                guide.setGridOn(!guide.isGridOn());
                gridButton.setAlpha(guide.isGridOn() ? 1f : 0.55f);
            });
            gridButton.setAlpha(0.55f);
        }
        android.view.View levelButton = findViewById(R.id.levelButton);
        if (levelButton != null && guide != null) {
            levelButton.setOnClickListener(v -> {
                haptic();
                guide.setLevelOn(!guide.isLevelOn());
                levelButton.setAlpha(guide.isLevelOn() ? 1f : 0.55f);
            });
            levelButton.setAlpha(0.55f);
        }
        exitButton.setOnClickListener(v -> {
            haptic();
            openSettings();
        });
        android.view.View thumbButton = findViewById(R.id.thumbButton);
        if (thumbButton != null) thumbButton.setOnClickListener(v -> {
            haptic();
            openAlbum();
        });
        android.view.View watermarkButton = findViewById(R.id.watermarkButton);
        if (watermarkButton != null) watermarkButton.setOnClickListener(v -> {
            haptic();
            openWatermarkSettings();
        });
        setupCameraModeSelector();

        watermarkLayoutListener = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (watermarkContainer == null) return;

                int newWidth = watermarkContainer.getWidth();
                int newHeight = watermarkContainer.getHeight();

                // 检查：尺寸必须有效(>0) 且 必须与上一次的尺寸不同
                if (newWidth > 0 && newHeight > 0 && 
                    (newWidth != lastWatermarkWidth || newHeight != lastWatermarkHeight)) {
                    
                    // 1. 立即存储新的尺寸，防止下一次重复触发
                    lastWatermarkWidth = newWidth;
                    lastWatermarkHeight = newHeight;
                    positionWatermarkContainer();
                }
            }
        };
    }
    
    /**
     * 模式选择：照相模式 / 录像模式（前/后摄像头由底部切换按钮负责）
     */
    private void setupCameraModeSelector() {
        if (modeTabPhoto != null) {
            modeTabPhoto.setOnClickListener(v -> {
                haptic();
                switchVideoMode(false);
            });
        }
        if (modeTabVideo != null) {
            modeTabVideo.setOnClickListener(v -> {
                haptic();
                switchVideoMode(true);
            });
        }
        updateModeTabHighlight();
    }

    private void switchCamera(int targetLensFacing) {
        if (camera2Controller == null) return;
        currentLensFacing = targetLensFacing;
        currentFlashMode = Camera2Controller.FLASH_OFF; // 重置闪光灯
        updateFlashMode();
        camera2Controller.switchCamera(targetLensFacing);
    }

    /** 前/后摄像头切换（自拍 / 普通）。 */
    private void toggleLensFacing() {
        if (isRecording) {
            Toast.makeText(this, "正在录像，请先停止", Toast.LENGTH_SHORT).show();
            return;
        }
        switchCamera(currentLensFacing == Camera2Controller.LENS_FACING_BACK
                ? Camera2Controller.LENS_FACING_FRONT
                : Camera2Controller.LENS_FACING_BACK);
    }
    /** 切换 拍照/录像 模式：让控制器重建会话，并更新标签高亮。 */
    private void switchVideoMode(boolean videoMode) {
        if (isVideoMode == videoMode) return;
        if (isRecording) {
            Toast.makeText(this, "正在录像，请先停止", Toast.LENGTH_SHORT).show();
            return;
        }
        isVideoMode = videoMode;
        hideZoomPanel();
        setCaptureButtonAlphaForRecording(false);   // 切模式时同步快门外观（录像=红色内圆）
        updateModeTabHighlight();
        flashButton.setVisibility(View.VISIBLE);
        bindCameraUseCases();
    }

    /** 照相/录像标签高亮 + 切换按钮文案显示当前镜头。 */
    private void updateModeTabHighlight() {
        boolean isBack = currentLensFacing == Camera2Controller.LENS_FACING_BACK;

        applyModeTabState(modeTabPhoto, !isVideoMode);
        applyModeTabState(modeTabVideo, isVideoMode);

        if (switchCameraButton != null) {
            // 前置(自拍)时图标琥珀色，后置时白色，用来表示当前镜头
            switchCameraButton.setColorFilter(ContextCompat.getColor(this,
                    isBack ? R.color.cam_text_primary : R.color.cam_accent));
        }
    }

    /** 分段模式开关：选中 = 墨色文字 + 粗下划线，未选中 = 淡墨。 */
    private void applyModeTabState(TextView tab, boolean selected) {
        if (tab == null) return;
        tab.setBackgroundResource(selected ? R.drawable.bg_cam_mode_selected : 0);
        tab.setTextColor(ContextCompat.getColor(this,
                selected ? R.color.cam_paper_ink : R.color.cam_paper_sub));
        tab.setTypeface(Typeface.create("sans-serif-condensed",
                selected ? Typeface.BOLD : Typeface.NORMAL));
    }

    /** 顶栏计数：本次会话已保存的照片/视频数量（等宽数字，像档案袋上的编号）。 */
    private void updateSessionCount() {
        if (sessionCountText == null) return;
        sessionCountText.setText(String.format(Locale.US, "SHOT %02d", sessionShotCount));
    }

    private void initGestureDetectors() {
        final float[] downPos = new float[2];
        final boolean[] pinchScaled = {false};
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        scaleGestureDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                // 调整水印模式下，双指缩放改的是水印大小，不是镜头变焦
                if (wmAdjustMode) {
                    onWatermarkAdjustScale(detector.getScaleFactor());
                    pinchScaled[0] = true;
                    return true;
                }
                if (camera2Controller == null) return false;
                float newZoom = camera2Controller.getZoomRatio() * detector.getScaleFactor();
                camera2Controller.setZoomRatio(newZoom);
                updateZoomButtonText();
                pinchScaled[0] = true;
                return true;
            }
        });

        // 手势统一挂在 previewContainer 上，而不是 previewView：
        // 水印容器、计时器等浮层不再各自消费触摸，避免双指缩放起手落在水印上时被“抢手势”。
        View gestureTarget = previewContainer != null ? previewContainer : previewView;
        gestureTarget.setOnTouchListener((v, event) -> {
            scaleGestureDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pinchScaled[0] = false;
                    downPos[0] = event.getX();
                    downPos[1] = event.getY();
                    wmDownRawX = event.getRawX();
                    wmDownRawY = event.getRawY();
                    wmDragOriginX = watermarkContainer == null ? 0f : watermarkContainer.getTranslationX();
                    wmDragOriginY = watermarkContainer == null ? 0f : watermarkContainer.getTranslationY();
                    if (!wmAdjustMode && showWatermark && isPointInWatermark(event.getX(), event.getY())) {
                        // 长按水印 = 进入调整模式
                        uiUpdateHandler.removeCallbacks(wmLongPressRunnable);
                        uiUpdateHandler.postDelayed(wmLongPressRunnable, 480);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (wmAdjustMode) {
                        onWatermarkAdjustDrag(event.getRawX(), event.getRawY());
                    } else {
                        float mdx = event.getX() - downPos[0];
                        float mdy = event.getY() - downPos[1];
                        if (mdx * mdx + mdy * mdy > touchSlop * touchSlop) {
                            uiUpdateHandler.removeCallbacks(wmLongPressRunnable);
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    uiUpdateHandler.removeCallbacks(wmLongPressRunnable);
                    if (wmAdjustMode) {
                        boolean tappedOutside = !isPointInWatermark(event.getX(), event.getY());
                        if (!wmDragging && tappedOutside) {
                            exitWatermarkAdjustMode(true);
                        }
                        wmDragging = false;
                        break;
                    }
                    // 抬手时才对焦：避免双指缩放的第一根手指落下就触发对焦，干扰缩放流畅度
                    if (!pinchScaled[0]) {
                        float dx = event.getX() - downPos[0];
                        float dy = event.getY() - downPos[1];
                        if (dx * dx + dy * dy < touchSlop * touchSlop) {
                            // 点在可点击水印上时仍然打开水印输入；其余区域单击对焦
                            if (isPointInWatermark(downPos[0], downPos[1])) {
                                haptic();
                                handleWatermarkClick();
                            } else {
                                performFocusOnPoint(downPos[0], downPos[1]);
                            }
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    uiUpdateHandler.removeCallbacks(wmLongPressRunnable);
                    wmDragging = false;
                    break;
            }
            return true;
        });
    }

    /**
     * 判断触点是否落在水印容器内（水印可能带旋转，需要反变换到容器本地坐标）。
     * 水印不再通过 setOnClickListener 消费触摸，改为由 previewContainer 统一分发。
     */
    private boolean isPointInWatermark(float x, float y) {
        if (watermarkContainer == null
                || watermarkContainer.getVisibility() != View.VISIBLE
                || watermarkContainer.getWidth() <= 0
                || watermarkContainer.getHeight() <= 0) {
            return false;
        }
        float localX = x - watermarkContainer.getLeft();
        float localY = y - watermarkContainer.getTop();
        Matrix inverse = new Matrix();
        if (!watermarkContainer.getMatrix().invert(inverse)) {
            return false;
        }
        float[] point = {localX, localY};
        inverse.mapPoints(point);
        return point[0] >= 0 && point[0] <= watermarkContainer.getWidth()
                && point[1] >= 0 && point[1] <= watermarkContainer.getHeight();
    }

    private void initLocationServices() {
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(@NonNull Location location) {
                Log.d(TAG, "New location update received.");
                if (LocationManager.GPS_PROVIDER.equals(location.getProvider())) {
                    gpsLocationTime = location.getTime();
                } else if (gpsLocationTime != 0
                        && System.currentTimeMillis() - gpsLocationTime < GPS_PRIORITY_TIMEOUT_MS) {
                    // GPS 定位仍然有效，优先使用 GPS，忽略网络定位结果
                    Log.d(TAG, "Ignoring network location, GPS fix is still fresh.");
                    return;
                }
                lat = location.getLatitude();
                lon = location.getLongitude();
                alt = location.getAltitude();
                locationTime = location.getTime();
                saveLocationCache();

                // [Refactored] 数据驱动更新
                updateDynamicItemsByType("camera_coord", getCurrentCoordText());
                
                findRoadInfoInBackground(lon, lat); 
                fetchAddressOnce(); 
            }
        };
    }

    private void startLocationUpdates() {
        // 首帧初始化被推后了：onResume 可能先到，这里兜底补一次（幂等，只取一次系统服务）
        if (locationManager == null) initLocationServices();
        if (locationManager == null) return;
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "startLocationUpdates called without permissions.");
            return;
        }

        try {
            // 部分设备（如无 GMS 的安卓系统）不存在 network 定位提供者，需先检测再使用，否则会崩溃
            boolean hasGpsProvider = locationManager.getAllProviders().contains(LocationManager.GPS_PROVIDER);
            boolean hasNetworkProvider = locationManager.getAllProviders().contains(LocationManager.NETWORK_PROVIDER);

            Location lastKnownGps = hasGpsProvider ? locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER) : null;
            Location lastKnownNetwork = hasNetworkProvider ? locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) : null;
            Location bestLastKnownLocation = null;
            if (lastKnownGps != null && lastKnownNetwork != null) {
                bestLastKnownLocation = lastKnownGps.getTime() > lastKnownNetwork.getTime() ? lastKnownGps : lastKnownNetwork;
            } else {
                bestLastKnownLocation = (lastKnownGps != null) ? lastKnownGps : lastKnownNetwork;
            }

            if (bestLastKnownLocation != null && (System.currentTimeMillis() - bestLastKnownLocation.getTime()) < LOCATION_TIMEOUT_MS) {
                Log.d(TAG, "Using a recent last known location for initial match.");
                lat = bestLastKnownLocation.getLatitude();
                lon = bestLastKnownLocation.getLongitude();
                alt = bestLastKnownLocation.getAltitude();
                locationTime = bestLastKnownLocation.getTime();
                if (LocationManager.GPS_PROVIDER.equals(bestLastKnownLocation.getProvider())) {
                    gpsLocationTime = bestLastKnownLocation.getTime();
                }

                updateDynamicItemsByType("camera_coord", getCurrentCoordText());
                findRoadInfoInBackground(lon, lat);
                fetchAddressOnce();

            } else {
                Log.d(TAG, "No recent last known location found. Waiting for new updates.");
            }

            if (hasGpsProvider) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0.0f, locationListener);
            }
            if (hasNetworkProvider) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000, 0.0f, locationListener);
            }
            Log.d(TAG, "Location updates started.");
        } catch (IllegalArgumentException | SecurityException e) {
            Log.e(TAG, "Location updates failed to start (provider may not exist on this device).", e);
        }
    }

    private void stopLocationUpdates() {
        if (locationManager != null && locationListener != null) {
            locationManager.removeUpdates(locationListener);
            Log.d(TAG, "Location updates stopped.");
        }
    }

    private void initOrientationListener() {
        orientationEventListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;

                int rotation;
                if (currentRotation == Surface.ROTATION_0) {
                    if (orientation > (45 + ORIENTATION_HYSTERESIS) && orientation < (135 - ORIENTATION_HYSTERESIS)) {
                        rotation = Surface.ROTATION_270;
                    } 
                    else if (orientation > (225 + ORIENTATION_HYSTERESIS) && orientation < (315 - ORIENTATION_HYSTERESIS)) {
                        rotation = Surface.ROTATION_90;
                    } 
                    else {
                        rotation = Surface.ROTATION_0;
                    }
                } 
                else if (currentRotation == Surface.ROTATION_270) {
                    if (orientation < (45 - ORIENTATION_HYSTERESIS) || orientation > (135 + ORIENTATION_HYSTERESIS)) {
                        if (orientation >= 225 && orientation < 315) {
                            rotation = Surface.ROTATION_90;
                        } else {
                            rotation = Surface.ROTATION_0;
                        }
                    }
                    else {
                        rotation = Surface.ROTATION_270;
                    }
                } 
                else if (currentRotation == Surface.ROTATION_90) {
                    if (orientation < (225 - ORIENTATION_HYSTERESIS) || orientation > (315 + ORIENTATION_HYSTERESIS)) {
                        if (orientation >= 45 && orientation < 135) {
                            rotation = Surface.ROTATION_270;
                        } else {
                            rotation = Surface.ROTATION_0;
                        }
                    }
                    else {
                        rotation = Surface.ROTATION_90;
                    }
                }
                else {
                    if (orientation >= 45 && orientation < 135) {
                        rotation = Surface.ROTATION_270;
                    } else if (orientation >= 225 && orientation < 315) {
                        rotation = Surface.ROTATION_90;
                    } else {
                        rotation = Surface.ROTATION_0;
                    }
                }
                if (rotation != currentRotation) {
                    currentRotation = rotation;
                    updateUiRotation(currentRotation);
                    if (camera2Controller != null) {
                        camera2Controller.setTargetRotation(currentRotation);
                    }
                }
            }
        };
    }
    // endregion

    // region --- 相机核心逻辑 ---

    private final Camera2Controller.Listener cameraListener = new Camera2Controller.Listener() {
        @Override
        public void onCameraReady(int lensFacing, boolean hasFlash, float minZoom, float maxZoom) {
            currentLensFacing = lensFacing;
            setupZoomButton(minZoom, maxZoom);
            updateModeTabHighlight();
            // 录像时也留着这个按钮：常亮档可以当补光灯用
            flashButton.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
            updateFlashMode();
        }

        @Override
        public void onCameraError(String message) {
            showTopToast(message);
        }

        @Override
        public void onPhotoReady(File photoFile) {
            CapturedState state = pendingCapturedState;
            pendingCapturedState = null;
            if (state == null) state = captureStateSnapshot();
            processCapturedImage(photoFile, state);
        }

        @Override
        public void onPhotoError(String message) {
            pendingCapturedState = null;
            handlePhotoError(message, new Exception(message));
        }

        @Override
        public void onRecordingFinished(File file, int rotation, Throwable error) {
            handleRecordingFinished(file, error);
        }
    };

    private void cycleFlashMode() {
        // 三档：关 → 开（拍照瞬间闪） → 常亮（手电筒） → 关
        // 录像模式下只用得上「常亮」（当补光灯），所以那里只循环 关 ↔ 常亮
        if (isVideoMode) {
            currentFlashMode = currentFlashMode == Camera2Controller.FLASH_TORCH
                    ? Camera2Controller.FLASH_OFF
                    : Camera2Controller.FLASH_TORCH;
        } else {
            switch (currentFlashMode) {
                case Camera2Controller.FLASH_OFF:
                    currentFlashMode = Camera2Controller.FLASH_ON;
                    break;
                case Camera2Controller.FLASH_ON:
                    currentFlashMode = Camera2Controller.FLASH_TORCH;
                    break;
                default:
                    currentFlashMode = Camera2Controller.FLASH_OFF;
                    break;
            }
        }
        updateFlashMode();
        switch (currentFlashMode) {
            case Camera2Controller.FLASH_ON:
                showTopToast("闪光灯：开");
                break;
            case Camera2Controller.FLASH_TORCH:
                showTopToast("闪光灯：常亮");
                break;
            default:
                showTopToast("闪光灯：关");
                break;
        }
    }

    private void updateFlashMode() {
        if (flashButton == null) return;
        switch (currentFlashMode) {
            case Camera2Controller.FLASH_OFF:
                flashButton.setImageResource(R.drawable.ic_flash_off);
                break;
            case Camera2Controller.FLASH_ON:
                flashButton.setImageResource(R.drawable.ic_flash_on);
                break;
            case Camera2Controller.FLASH_TORCH:
                flashButton.setImageResource(R.drawable.ic_flash_torch);
                break;
        }
        // 关闭时白色；开=琥珀，常亮=砖红（常亮是「灯一直亮着」，用更重的颜色区分）
        int tint = R.color.cam_text_primary;
        if (currentFlashMode == Camera2Controller.FLASH_ON) tint = R.color.cam_accent;
        else if (currentFlashMode == Camera2Controller.FLASH_TORCH) tint = R.color.cam_red_bright;
        ImageViewCompat.setImageTintList(flashButton,
                ColorStateList.valueOf(ContextCompat.getColor(this, tint)));
        if (camera2Controller != null) {
            camera2Controller.setFlashMode(currentFlashMode);
        }
    }

    private void startCamera() {
        if (camera2Controller != null) {
            camera2Controller.start();
        }
    }

    /**
     * 权限弹窗关闭后，Activity 可能已经 resumed，但 TextureView 还没完成布局；
     * 统一等到 resumed + 权限齐全后再启动，避免第一次授权后一直黑屏。
     */
    private void startCameraIfReady() {
        if (!allPermissionsGranted() || !isActivityResumed || previewView == null) {
            return;
        }
        startCamera();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && previewView != null) {
            previewView.post(this::startCameraIfReady);
        }
    }

    /** 切换拍照/录像模式后，让控制器重建会话（拍照模式带 JPEG ImageReader，录像模式只留预览）。 */
    private void bindCameraUseCases() {
        if (camera2Controller != null) {
            camera2Controller.setVideoMode(isVideoMode);
        }
        // 录像只留「常亮」有意义：进录像时把「开」降成「常亮」，免得按钮显示成一个用不上的档
        if (isVideoMode && currentFlashMode == Camera2Controller.FLASH_ON) {
            currentFlashMode = Camera2Controller.FLASH_TORCH;
        }
        updateFlashMode();
    }

    private void takePhoto() {
        captureClickMs = System.currentTimeMillis();
        hideZoomPanel();
        // 录像模式：快门 = 开始/停止录像
        if (isVideoMode) {
            if (isRecording) {
                stopRecording();
            } else {
                startRecording();
            }
            return;
        }
        if (camera2Controller == null) return;
        // 上一张还在保存时忽略重复点击，避免两张照片的处理任务互相踩踏
        if (isCaptureProcessing) return;
        isCaptureProcessing = true;
        setCaptureButtonEnabled(false);

        // 根据设置播放拍照提示音，便于用户确认拍摄已触发
        if (cameraConfig != null && cameraConfig.shutter_sound && mediaActionSound != null) {
            mediaActionSound.play(MediaActionSound.SHUTTER_CLICK);
        }

        try {
            File photoFile = createImageFile();
            // 快门瞬间抓拍水印位图与 GPS，保证「所见即所得」
            pendingCapturedState = captureStateSnapshot();
            camera2Controller.takePhoto(photoFile);
        } catch (IOException e) {
            pendingCapturedState = null;
            handlePhotoError("创建文件失败", e);
        }
    }

    // region --- 录像：开始 / 停止 / 入库 ---

    /** 开始录像：先定名字 + 写待入表，再让 Camera2 边录边把水印合成进 MP4。 */
    private void startRecording() {
        if (isRecording) return;
        if (camera2Controller == null || !camera2Controller.isVideoSupported()) {
            Toast.makeText(this, "本机不支持录像", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            long baseTime = System.currentTimeMillis();
            // 录像水印开关独立于照片：关掉时不烧水印，编码链路直接输出干净画面
            JSONObject liveWatermark = showVideoWatermark ? buildVideoWatermarkJson(baseTime) : null;
            videoTicket = importer().beginVideo(targetDirId, IdGenerator.get_id_by_time() + ".mp4");

            isRecording = true;
            recordStartMs = baseTime;
            if (recordingTimer != null) {
                recordingTimer.setVisibility(View.VISIBLE);
                recordingTimer.setText("REC  00:00");
            }
            recordTimerHandler.post(recordTimerRunnable);
            setCaptureButtonAlphaForRecording(true);

            // 与照片同一套方向：照片 EXIF 旋转多少度，视频就在 GL 里转多少度。
            camera2Controller.startVideoRecording(videoTicket.targetFile,
                    camera2Controller.getJpegRotation(), liveWatermark);
        } catch (Exception e) {
            isRecording = false;
            if (recordingTimer != null) recordingTimer.setVisibility(View.GONE);
            recordTimerHandler.removeCallbacks(recordTimerRunnable);
            setCaptureButtonAlphaForRecording(false);
            if (videoTicket != null) {
                importer().abortVideo(videoTicket);
                videoTicket = null;
            }
            handlePhotoError("开始录像失败", e);
        }
    }

    /** 停止录像；真正的入库在控制器收尾回调里做。 */
    private void stopRecording() {
        if (camera2Controller != null) {
            camera2Controller.stopRecording();
        }
    }

    private void handleRecordingFinished(File file, Throwable error) {
        isRecording = false;
        recordTimerHandler.removeCallbacks(recordTimerRunnable);
        if (recordingTimer != null) recordingTimer.setVisibility(View.GONE);
        setCaptureButtonAlphaForRecording(false);

        final FileImporter.VideoTicket ticket = videoTicket;
        videoTicket = null;
        boolean saved = false;

        if (error != null || file == null || !file.isFile() || file.length() <= 0) {
            Log.e(TAG, "录像失败", error);
            if (ticket != null) importer().abortVideo(ticket);
            showTopToast("录像失败");
        } else {
            try {
                JSONObject record = importer().finishVideo(ticket);
                CameraSessionStore.addRecord(this, record);
                saved = true;
                onCaptureSaved(false);
            } catch (Throwable e) {
                if (ticket != null) importer().abortVideo(ticket);
                handlePhotoError("录像保存失败", e);
            }
        }

        if (pausedWhileRecording) {
            pausedWhileRecording = false;
            if (camera2Controller != null) camera2Controller.stop();
        }
        if (!saved && pendingFinishAfterCapture) {
            pendingFinishAfterCapture = false;
            finishWithSession();
        }
    }

    private void setCaptureButtonAlphaForRecording(boolean recording) {
        if (captureButton == null) return;
        captureButton.setAlpha(1.0f);
        if (recording) {
            // 录像中：红色方块收缩成停止键
            captureButton.setBackgroundResource(R.drawable.capture_button_recording);
            captureButton.setScaleX(1.0f);
            captureButton.setScaleY(1.0f);
        } else {
            // 未录像：按当前模式还原（录像模式红框，拍照模式琥珀框）
            captureButton.setBackgroundResource(isVideoMode
                    ? R.drawable.capture_button_video
                    : R.drawable.capture_button);
            captureButton.setScaleX(1.0f);
            captureButton.setScaleY(1.0f);
        }
    }

    /** 水印数据首行（全量）：配置里的 header/body/foot/position/scale + 图标引用 + 首段字段值。 */
    private JSONObject buildVideoWatermarkJson(long baseTimeMs) {
        JSONObject wm = new JSONObject();
        try {
            wm.put("ver", 1);
            wm.put("base_time_ms", baseTimeMs);
            JSONObject root = new JSONObject(WatermarkConfigManager.getInstance(this).getConfig());
            JSONObject config = root.optJSONObject("watermark");
            if (config != null) {
                for (String key : new String[]{"scale", "radius", "position", "header", "body", "foot"}) {
                    if (config.has(key)) wm.put(key, config.get(key));
                }
                // 图标只存引用（图标本体仍放在应用私有目录，不进数据库）
                JSONObject header = config.optJSONObject("header");
                JSONObject icon = header == null ? null : header.optJSONObject("icon");
                if (icon != null && icon.has("value")) {
                    wm.put("icon_ref", icon.optString("value", ""));
                }
            }
            wm.put("pos", currentAnchor());

            JSONArray segments = new JSONArray();
            JSONObject first = new JSONObject();
            first.put("from_ms", 0);
            first.put("values", snapshotWatermarkValues());
            segments.put(first);
            wm.put("segments", segments);
        } catch (Exception e) {
            Log.e(TAG, "构建视频水印数据失败", e);
        }
        return wm;
    }

    /** 当前所有水印字段值（time 除外，时间由播放位置实时换算）。 */
    private JSONObject snapshotWatermarkValues() {
        JSONObject values = new JSONObject();
        try {
            for (Map.Entry<String, String> entry : watermarkDataStore.entrySet()) {
                if ("time".equals(entry.getKey())) continue;
                values.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        } catch (Exception e) {
            Log.e(TAG, "快照水印字段失败", e);
        }
        return values;
    }

    /** 当前水印锚点：left_top / left_bottom / right_top / right_bottom。 */
    private String currentAnchor() {
        Position pos = watermarkConfig == null ? null : watermarkConfig.position;
        boolean right = pos != null && pos.right != null;
        boolean top = pos != null && pos.top != null;
        return (right ? "right" : "left") + "_" + (top ? "top" : "bottom");
    }

    // endregion

    /**
     * 拍下一张照片瞬间的状态快照：水印位图 + GPS + 配置 + 预览尺寸。
     * 处理时只读这份快照，处理期间即使配置被重新加载、预览尺寸变化，也不会影响这一张的一致性。
     * 水印位图必须在此刻（UI 线程）从水印 View 抓取，因为 View 只能在自己的 UI 线程上绘制。
     */
    private CapturedState captureStateSnapshot() {
        CapturedState state = new CapturedState();
        // 水印时刻锁在快门瞬间：保存可能晚几分钟，不能让成片时间跟着点保存的时间走
        state.captureTimeMs = captureClickMs > 0 ? captureClickMs : System.currentTimeMillis();
        state.gpsValid = isLocationValid();
        state.lat = lat;
        state.lon = lon;
        state.alt = alt;
        // 定位失效（信号弱/刚进室内）时，沿用上一次有效位置
        if (!state.gpsValid && cachedLocTime > 0) {
            state.gpsValid = true;
            state.lat = cachedLat;
            state.lon = cachedLon;
        }
        state.showWatermark = showWatermark && showPhotoWatermark;
        state.showQrCode = showQrCode;
        state.watermarkConfig = watermarkConfig;
        state.qrCodeConfig = qrCodeConfig;
        state.previewWidth = previewContainer != null ? previewContainer.getWidth() : 0;
        state.previewHeight = previewContainer != null ? previewContainer.getHeight() : 0;
        state.frontCamera = currentLensFacing == Camera2Controller.LENS_FACING_FRONT;
        state.watermarkDensity = watermarkDensity();
        state.address = displayAddress();
        // 注意：这里不再把水印 View 画成位图。
        // 成片水印由 PunchWatermark.draw 按配置直接绘制，和预览用的是同一套排版；
        // 之前每次快门都额外做一次全尺寸 View 绘制（几 MB 位图 + 一次完整 onDraw），
        // 纯属白费，是拍照卡顿的主要来源之一。
        return state;
    }

    /** 连点保护：两次跳转至少间隔 500ms，避免误触连开两个页面 */
    private boolean navThrottled() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastNavMs < 500) return true;
        lastNavMs = now;
        return false;
    }

    /** 打开原生相册 */
    private void openAlbum() {
        if (navThrottled()) return;
        try {
            startActivity(new android.content.Intent(this, AlbumActivity.class));
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
        } catch (Throwable t) {
            android.util.Log.e(TAG, "open album failed", t);
        }
    }

    /** 打开水印专用设置页（同样原生风格） */
    private void openWatermarkSettings() {
        if (navThrottled()) return;
        try {
            android.content.Intent it = new android.content.Intent(this, SettingsActivity.class);
            it.putExtra("watermark_only", true);
            startActivity(it);
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
        } catch (Throwable t) {
            android.util.Log.e(TAG, "open watermark settings failed", t);
        }
    }

    /** 打开原生设置页 */
    private void openSettings() {
        if (navThrottled()) return;
        try {
            startActivity(new android.content.Intent(this, SettingsActivity.class));
            overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
        } catch (Throwable t) {
            android.util.Log.e(TAG, "open settings failed", t);
        }
    }

    // region --- 高德 Key 引导 ---

    private boolean keyGuideShown;
    private boolean clipAsked;
    private final Runnable keyGuideTask = this::maybeShowKeyGuide;

    /**
     * 没有 Key 时给一条明路：去申请 / 从剪贴板粘贴。
     *
     * <p>剪贴板检测不做一次性锁定：用户点「去高德申请」切到浏览器复制完再回来，
     * 正是这条路径把他接住，所以每次回到前台都重新看一眼剪贴板（只问一次）。</p>
     */
    private void maybeShowKeyGuide() {
        if (isFinishing() || isDestroyed()) return;
        String current = GaodeApi.getGaodeApiKey(this);
        if (current != null && current.trim().length() == 32) return;

        if (!clipAsked) {
            String clip = KeyImport.clipboardKey(this);
            if (clip != null) {
                clipAsked = true;
                confirmClipboardKey(clip);
                return;
            }
        }

        if (keyGuideShown) return;
        keyGuideShown = true;
        if (!getSharedPreferences("camera", MODE_PRIVATE)
                .getBoolean("gaode_guide_seen", false)) {
            showKeyApplyDialog();
        }
    }

    private void confirmClipboardKey(final String key) {
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("剪贴板里有一个 Key")
                .setMessage(KeyImport.mask(key) + "\n\n看着像高德的 Key，直接填进去？")
                .setPositiveButton("填入", (d, w) -> saveGaodeKey(key))
                .setNegativeButton("不是它", (d, w) -> showKeyApplyDialog())
                .show();
    }

    private void showKeyApplyDialog() {
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("还差一个高德 Key")
                .setMessage("位置和天气用的是高德「Web 服务」Key，在高德开放平台免费申请，"
                        + "大约两分钟。\n\n申请完把那串 32 位的 Key 复制出来，"
                        + "回来点「粘贴导入」就能直接粘进去。")
                .setPositiveButton("去高德申请", (d, w) -> openAmapConsole())
                .setNeutralButton("粘贴导入", (d, w) -> pasteKeyFromClipboard())
                .setNegativeButton("稍后", (d, w) -> markKeyGuideSeen())
                .show();
    }

    private void pasteKeyFromClipboard() {
        final String k = KeyImport.clipboardKey(this);
        if (k == null) {
            new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                    .setTitle("剪贴板里没有 Key")
                    .setMessage("去高德控制台把那串 32 位的 Key 复制下来，再回来点一次。")
                    .setPositiveButton("知道了", null)
                    .setNeutralButton("去申请", (d, w) -> openAmapConsole())
                    .show();
            return;
        }
        saveGaodeKey(k);
    }

    private void saveGaodeKey(String key) {
        getSharedPreferences(AppConfig.PREFS_NAME, MODE_PRIVATE).edit()
                .putString(AppConfig.KEY_GAODE_WEB_KEY, key).apply();
        markKeyGuideSeen();
        GaodeApi.onGaodeApiKeyChanged();
        android.widget.Toast.makeText(this, "Key 已填入，位置和天气马上生效",
                android.widget.Toast.LENGTH_SHORT).show();
        try {
            checkForAddressItem();
        } catch (Throwable ignore) {
        }
    }

    private void markKeyGuideSeen() {
        getSharedPreferences("camera", MODE_PRIVATE).edit()
                .putBoolean("gaode_guide_seen", true).apply();
    }

    private void openAmapConsole() {
        markKeyGuideSeen();
        KeyImport.openApplyPage(this);
    }

    // endregion

    private void performFocusOnPoint(float x, float y) {
        hideZoomPanel();
        if (camera2Controller == null) return;
        camera2Controller.focusAt(x, y);
        showFocusIndicator(x, y);
    }

    /**
     * 根据当前摄像头支持的变焦范围，计算可选倍数档位并更新模式栏右侧的倍数按钮
     * （按钮实时显示当前倍数，点击展开/收起档位浮层；切换前后摄像头后需重新调用，无可用档位时隐藏按钮）
     */
    private void setupZoomButton(float minZoom, float maxZoom) {
        // 镜头切换后旧档位失效，先收起浮层
        dismissZoomPanelImmediately();
        availableZoomRatios.clear();
        if (zoomButton == null) return;

        // 只按上限裁剪：0.5x 即使设备最低只有 0.6x 也保留，点了由控制器夹到最小倍数
        for (float preset : ZOOM_PRESETS) {
            if (preset <= maxZoom + 0.01f) {
                availableZoomRatios.add(preset);
            }
        }
        // 极端情况（镜头连 2x 都做不到）用真实范围兜底，保证至少有一个档位可选
        if (availableZoomRatios.isEmpty()) {
            availableZoomRatios.add(minZoom);
            if (maxZoom > minZoom + 0.01f) {
                availableZoomRatios.add(maxZoom);
            }
        }
        // 档位常驻右侧，倍数按钮本身不再显示
        zoomButton.setVisibility(View.GONE);
        rebuildZoomOptions();
        if (zoomPanel != null) {
            zoomPanel.setVisibility(View.VISIBLE);
            zoomPanel.setAlpha(1f);
            zoomPanel.setTranslationY(0f);
        }
        updateZoomButtonText();
    }

    private void updateZoomButtonText() {
        if (zoomButton == null || camera2Controller == null) return;
        String text = formatZoomText(camera2Controller.getZoomRatio());
        CharSequence current = zoomButton.getText();
        if (current == null || !text.contentEquals(current)) {
            zoomButton.setText(text);
        }
        updateZoomDockSelection();
    }

    /**
     * 变焦浮层：贴在底部操作区上沿，非模态，展开/收起由变焦按钮控制。
     * 浮层自身消费点击，避免穿透到下层水印。
     */
    private void toggleZoomPanel() {
        if (zoomDockOpen) {
            hideZoomPanel();
        } else {
            showZoomPanel();
        }
    }

    private void showZoomPanel() {
        if (camera2Controller == null || availableZoomRatios.isEmpty() || zoomPanel == null) {
            return;
        }
        rebuildZoomOptions();
        zoomDockOpen = true;
        zoomPanel.animate().cancel();
        zoomPanel.setVisibility(View.VISIBLE);
        zoomPanel.setAlpha(0f);
        zoomPanel.setTranslationY(dpToPx(10));
        zoomPanel.animate().alpha(1f).translationY(0f).setDuration(180).start();
    }

    private void hideZoomPanel() {
        // 档位常驻右侧，不收起；选择档位后只刷新选中态
        zoomDockOpen = false;
        if (zoomPanel != null && zoomPanel.getVisibility() != View.VISIBLE) {
            zoomPanel.setVisibility(View.VISIBLE);
            zoomPanel.setAlpha(1f);
            zoomPanel.setTranslationY(0f);
        }
        rebuildZoomOptions();
    }

    /** 页面暂停或切换镜头时立即收起，避免动画残留的透明层继续拦截触摸。 */
    private void dismissZoomPanelImmediately() {
        zoomDockOpen = false;
        if (zoomPanel != null) {
            zoomPanel.animate().cancel();
            zoomPanel.setAlpha(1f);
            zoomPanel.setTranslationY(0f);
        }
    }

    /** 按当前可用档位重建浮层里的纯文字倍数项（三个正方小纸片）。 */
    private void rebuildZoomOptions() {
        if (zoomOptionsRow == null || camera2Controller == null) return;
        zoomOptionsRow.removeAllViews();
        int checkedIndex = closestZoomIndex(camera2Controller.getZoomRatio());
        for (int i = 0; i < availableZoomRatios.size(); i++) {
            final float ratio = availableZoomRatios.get(i);
            TextView option = new TextView(this);
            option.setText(formatZoomText(ratio));
            option.setGravity(Gravity.CENTER);
            option.setSingleLine(true);
            option.setMaxLines(1);
            option.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    option, 8, 12, 1, TypedValue.COMPLEX_UNIT_SP);
            // 等宽 + 压缩字：纸上那排焦段读数的味道
            option.setTypeface(Typeface.create("monospace", Typeface.BOLD));
            option.setIncludeFontPadding(false);
            option.setPadding(dpToPx(1), 0, dpToPx(1), 0);
            option.setTag(ratio);
            applyZoomOptionState(option, i == checkedIndex);
            option.setOnClickListener(v -> {
                haptic();
                if (camera2Controller != null) {
                    camera2Controller.setZoomRatio(ratio);
                    updateZoomButtonText();
                }
                hideZoomPanel();
            });
            // 正方形：34dp × 34dp，三枚之间留 4dp，三联总宽约 110dp（原来长条是 164dp）
            LinearLayout.LayoutParams optionLp = new LinearLayout.LayoutParams(
                    dpToPx(34), dpToPx(34));
            optionLp.setMargins(dpToPx(2), dpToPx(2), dpToPx(2), dpToPx(2));
            zoomOptionsRow.addView(option, optionLp);
        }
    }

    /** 档位状态：当前倍率 = 墨块反白（纸上盖了一枚实心方章），其余 = 淡墨字。 */
    private void applyZoomOptionState(TextView option, boolean selected) {
        if (option == null) return;
        option.setTextColor(selected ? 0xFFF3EDE1 : 0xC015140F);
        option.setBackgroundResource(selected
                ? R.drawable.bg_cam_zoom_selected
                : R.drawable.bg_cam_zoom_chip);
        option.setSelected(selected);
    }

    /** 捏合变焦时同步浮层里“最接近当前倍数”的高亮。 */
    private void updateZoomDockSelection() {
        if (zoomOptionsRow == null || camera2Controller == null
                || zoomPanel == null || zoomPanel.getVisibility() != View.VISIBLE) {
            return;
        }
        int checkedIndex = closestZoomIndex(camera2Controller.getZoomRatio());
        for (int i = 0; i < zoomOptionsRow.getChildCount(); i++) {
            View child = zoomOptionsRow.getChildAt(i);
            if (child instanceof TextView) {
                applyZoomOptionState((TextView) child, i == checkedIndex);
            }
        }
    }

    private int closestZoomIndex(float currentZoom) {
        int checkedIndex = 0;
        float minDiff = Float.MAX_VALUE;
        for (int i = 0; i < availableZoomRatios.size(); i++) {
            float diff = Math.abs(availableZoomRatios.get(i) - currentZoom);
            if (diff < minDiff) {
                minDiff = diff;
                checkedIndex = i;
            }
        }
        return checkedIndex;
    }

    /**
     * 倍数显示格式化：1.0 -> "1x"，0.6 -> "0.6x"，1.25 -> "1.3x"
     */
    private String formatZoomText(float ratio) {
        return String.format(Locale.getDefault(), "%.1fx", ratio).replace(".0x", "x");
    }
    // endregion

    // region --- 图像和文件处理 ---
    /**
     * 快门 → 确认页：只做一次小图采样（旋转/镜像/调色 + 预览水印），完全不碰原始 JPEG。
     * 真正的全尺寸合成、EXIF 回写和落盘都等到确认页点「保存」才开始，快门到看片更快。
     */
    private File pendingPhoto;
    private CapturedState pendingState;
    private long captureClickMs;
    private long composeDoneMs;
    private boolean pendingSyncAlbum;
    private android.widget.FrameLayout reviewOverlay;

    private void processCapturedImage(final File photoFile, final CapturedState state) {
        photoExecutor.execute(() -> {
            final Bitmap preview;
            try {
                preview = makeReviewPreview(photoFile, state, 1440);
                composeDoneMs = System.currentTimeMillis();
            } catch (Throwable e) {
                runOnUiThread(() -> handlePhotoError("预览生成失败", e));
                return;
            }
            runOnUiThread(() -> {
                pendingPhoto = photoFile;
                pendingState = state;
                pendingSyncAlbum = true;
                if (isFinishing() || isDestroyed()) {
                    // 页面已经收掉了：这张照片直接按「保留」落盘，别让用户白拍
                    commitPhoto(true);
                    return;
                }
                showReviewDialog(photoFile, preview);
            });
        });
    }

    /**
     * 确认页小图：按 EXIF 转正 + 前置镜像 + 色彩风格，再在小图上画一遍水印做所见即所得预览。
     * 这里不写回文件，所以即使后面选「重拍」，原图也还是干净的。
     */
    private Bitmap makeReviewPreview(File file, CapturedState state, int targetW) {
        Bitmap src = decodeSampled(file, targetW);
        if (src == null) return null;
        Bitmap out = src;
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            int degrees = 0;
            switch (orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90: degrees = 90; break;
                case ExifInterface.ORIENTATION_ROTATE_180: degrees = 180; break;
                case ExifInterface.ORIENTATION_ROTATE_270: degrees = 270; break;
                default: break;
            }
            Matrix m = new Matrix();
            if (degrees != 0) m.postRotate(degrees);
            if (state.frontCamera) m.postScale(-1f, 1f);

            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            ColorMatrixColorFilter filter = colorFilterFor(CameraPrefs.colorStyle(this));
            if (filter != null) paint.setColorFilter(filter);

            if (degrees != 0 || state.frontCamera || filter != null) {
                RectF bounds = new RectF(0, 0, src.getWidth(), src.getHeight());
                m.mapRect(bounds);
                m.postTranslate(-bounds.left, -bounds.top);
                out = Bitmap.createBitmap(Math.round(bounds.width()), Math.round(bounds.height()),
                        Bitmap.Config.ARGB_8888);
                new Canvas(out).drawBitmap(src, m, paint);
                if (out != src) src.recycle();
            } else {
                // BitmapFactory 解出来的是只读位图，Canvas 不能直接往上画。
                // 不需要旋转/调色时也要复制一份可写的，否则水印会整块画不上去。
                Bitmap mutable = src.copy(Bitmap.Config.ARGB_8888, true);
                if (mutable != null) {
                    out = mutable;
                    src.recycle();
                }
            }
            if (state.showWatermark && state.watermarkConfig != null) {
                PunchWatermark.draw(this, out, state.address,
                        state.watermarkConfig.chip, state.watermarkConfig.footer,
                        state.watermarkConfig.logo, state.watermarkConfig.scale,
                        state.watermarkConfig.style, state.watermarkConfig.title,
                        state.watermarkConfig.content, state.watermarkConfig.dept,
                        CameraPrefs.staffLine(this), state.captureTimeMs);
            }
        } catch (Throwable t) {
            Log.w(TAG, "生成确认页预览失败", t);
        }
        return out;
    }

    /**
     * 拍照后的确认页（海报版式）：
     * 全屏墨底看片，底部一条奶油纸，左边「重拍」是一枚墨线描边章，右边「保存」是砖红实心章。
     */
    private void showReviewDialog(final File photoFile, final Bitmap preview) {
        // 端到端耗时：按下快门 → 确认页出现（含 HAL 出图 + 小图预览，不含水印合成）
        Log.i(TAG, "拍照链路 快门→确认页 " + (System.currentTimeMillis() - captureClickMs) + "ms");
        try {
            android.view.ViewGroup contentRoot = findViewById(android.R.id.content);
            if (contentRoot == null) {
                commitPhoto(true);
                return;
            }

            android.widget.FrameLayout overlay = new android.widget.FrameLayout(this);
            overlay.setBackgroundColor(0xFF0E0E10);
            overlay.setClickable(true);
            overlay.setFocusable(true);

            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            if (preview != null) iv.setImageBitmap(preview);
            android.widget.FrameLayout.LayoutParams ivLp = new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT);
            ivLp.topMargin = dpToPx(8);
            ivLp.bottomMargin = dpToPx(104);
            overlay.addView(iv, ivLp);

            // 左上角：时间 / 合成用时 / 分辨率 / 体积，等宽字体做读数
            android.widget.TextView info = new android.widget.TextView(this);
            info.setText(reviewInfoText(photoFile));
            info.setTextSize(10);
            info.setTypeface(android.graphics.Typeface.MONOSPACE);
            info.setLetterSpacing(0.04f);
            info.setTextColor(0xFFF3EDE1);
            info.setLineSpacing(dpToPx(3), 1f);
            info.setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8));
            android.graphics.drawable.GradientDrawable infoBg = new android.graphics.drawable.GradientDrawable();
            infoBg.setColor(0xCC101013);
            infoBg.setStroke(dpToPx(1), 0x66D99B3C);
            infoBg.setCornerRadius(dpToPx(2));
            info.setBackground(infoBg);
            android.widget.FrameLayout.LayoutParams infoLp = new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            infoLp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            infoLp.setMargins(dpToPx(12), dpToPx(12), 0, 0);
            overlay.addView(info, infoLp);

            // 底部纸条
            android.widget.LinearLayout paper = new android.widget.LinearLayout(this);
            paper.setOrientation(android.widget.LinearLayout.VERTICAL);
            paper.setBackgroundColor(0xFFEDE3D0);
            paper.setPadding(dpToPx(14), dpToPx(10), dpToPx(14), dpToPx(12));

            android.widget.TextView meta = new android.widget.TextView(this);
            meta.setText("PREVIEW  ·  确认后合成水印并写入相册与档案");
            meta.setTextSize(8);
            meta.setTypeface(android.graphics.Typeface.MONOSPACE);
            meta.setLetterSpacing(0.18f);
            meta.setTextColor(0xFF6B6350);
            paper.addView(meta);

            android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
            bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.LinearLayout.LayoutParams barLp = new android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(50));
            barLp.topMargin = dpToPx(8);
            paper.addView(bar, barLp);

            android.widget.TextView retake = new android.widget.TextView(this);
            retake.setText("重拍");
            retake.setTextSize(15);
            retake.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
            retake.setLetterSpacing(0.12f);
            retake.setTextColor(0xFF15140F);
            retake.setGravity(android.view.Gravity.CENTER);
            android.graphics.drawable.GradientDrawable rbg = new android.graphics.drawable.GradientDrawable();
            rbg.setColor(0x00FFFFFF);
            rbg.setStroke(dpToPx(1), 0xFF15140F);
            rbg.setCornerRadius(dpToPx(2));
            retake.setBackground(rbg);
            retake.setOnClickListener(v -> dismissReview(false));

            android.widget.TextView save = new android.widget.TextView(this);
            save.setText("保存");
            save.setTextSize(15);
            save.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
            save.setLetterSpacing(0.12f);
            save.setTextColor(0xFFF3EDE1);
            save.setGravity(android.view.Gravity.CENTER);
            android.graphics.drawable.GradientDrawable sbg = new android.graphics.drawable.GradientDrawable();
            sbg.setColor(0xFFA8352A);
            sbg.setCornerRadius(dpToPx(2));
            save.setBackground(sbg);
            save.setOnClickListener(v -> dismissReview(true));

            android.widget.LinearLayout.LayoutParams lp1 =
                    new android.widget.LinearLayout.LayoutParams(0,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp1.rightMargin = dpToPx(10);
            bar.addView(retake, lp1);
            bar.addView(save, new android.widget.LinearLayout.LayoutParams(0,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            android.widget.FrameLayout.LayoutParams paperLp =
                    new android.widget.FrameLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            paperLp.gravity = android.view.Gravity.BOTTOM;
            overlay.addView(paper, paperLp);

            contentRoot.addView(overlay, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            reviewOverlay = overlay;
        } catch (Throwable t) {
            Log.e(TAG, "确认页失败，直接保存", t);
            commitPhoto(true);
        }
    }

    /** 确认页左上角的拍摄数据 */
    private String reviewInfoText(File photoFile) {
        try {
            StringBuilder sb = new StringBuilder();
            long t = captureClickMs > 0 ? captureClickMs : System.currentTimeMillis();
            sb.append(new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date(t)));
            long cost = composeDoneMs > 0 && captureClickMs > 0
                    ? composeDoneMs - captureClickMs : 0;
            sb.append("  出图 ").append(String.format(java.util.Locale.US, "%.2fs", cost / 1000f));
            sb.append('\n');
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(photoFile.getAbsolutePath(), o);
            sb.append(o.outWidth).append("×").append(o.outHeight);
            long size = photoFile.length();
            sb.append("  ").append(String.format(java.util.Locale.US, "%.2fMB", size / 1048576f));
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private void dismissReview(boolean save) {
        if (reviewOverlay != null) {
            try {
                android.view.ViewGroup parent = (android.view.ViewGroup) reviewOverlay.getParent();
                if (parent != null) parent.removeView(reviewOverlay);
            } catch (Throwable ignored) {
            }
            reviewOverlay = null;
        }
        commitPhoto(save);
    }

    /**
     * save=false：丢弃临时原图并恢复快门；save=true：此刻才烤水印 → 写相册 → 入库。
     *
     * <p>全尺寸合成放到确认页点「保存」之后，快门到确认页不再等一张 12MP 图的解码/重编码。
     * 合成与落盘都在后台单线程队列里，确认页一关闭快门就恢复，可以马上拍下一张。
     */
    private void commitPhoto(boolean save) {
        final File photo = pendingPhoto;
        final CapturedState state = pendingState != null ? pendingState : captureStateSnapshot();
        final boolean syncAlbum = pendingSyncAlbum;
        pendingPhoto = null;
        pendingState = null;

        isCaptureProcessing = false;
        setCaptureButtonEnabled(true);

        if (!save) {
            showTopToast("已放弃这张");
            photoExecutor.execute(() -> {
                try {
                    if (photo != null && photo.exists()) photo.delete();
                } catch (Throwable ignored) {
                }
            });
            return;
        }

        pendingSaves.incrementAndGet();
        photoExecutor.execute(() -> {
            boolean ok = true;
            try {
                if (photo == null || !photo.isFile()) throw new IOException("照片文件不存在");
                // 先留一份未烤水印的原始文件，再对主图做旋转/镜像/调色/水印/EXIF
                File original = null;
                if (cameraConfig != null && cameraConfig.save_original) {
                    original = copyOriginalImage(photo);
                }
                long composeStart = System.currentTimeMillis();
                processImageOverlays(photo.getAbsolutePath(), true, state, 0);
                Log.i(TAG, "保存时水印合成 " + (System.currentTimeMillis() - composeStart) + "ms");
                if (original != null) {
                    processImageOverlays(original.getAbsolutePath(), false, state, 0);
                }

                String customDir = getSharedPreferences("watermark_settings", MODE_PRIVATE)
                        .getString("custom_dir_uri", "");
                boolean useCustom = customDir != null && !customDir.isEmpty();
                android.net.Uri wmPublicUri = null;
                android.net.Uri orgPublicUri = null;
                if (useCustom) {
                    // 用户选的存储位置就是最终落盘位置，不再写 DCIM/Camera
                    copyToCustomDir(photo);
                    if (original != null) copyToCustomDir(original);
                } else if (syncAlbum) {
                    try {
                        wmPublicUri = copyToDcim(photo, false);
                        if (original != null) orgPublicUri = copyToDcim(original, false);
                    } catch (IOException e) {
                        Log.e(TAG, "同步到相册失败", e);
                    }
                }
                JSONObject watermarkedRecord = importer().importLocalFile(photo, targetDirId, photo.getName());
                CameraSessionStore.addRecord(this, watermarkedRecord);
                // 记下「内部文件 ↔ 系统相册那条记录」的连线，之后两边删除才能互相跟上
                if (wmPublicUri != null) {
                    GallerySync.remember(this, watermarkedRecord.optString("real_file_name"), wmPublicUri);
                }
                if (original != null) {
                    JSONObject originalRecord = importer().importLocalFile(original, targetDirId, original.getName());
                    CameraSessionStore.addRecord(this, originalRecord);
                    if (orgPublicUri != null) {
                        GallerySync.remember(this, originalRecord.optString("real_file_name"), orgPublicUri);
                    }
                }
            } catch (Throwable e) {
                ok = false;
                final Throwable err = e;
                runOnUiThread(() -> handlePhotoError("照片保存失败", err));
            }
            final boolean success = ok;
            runOnUiThread(() -> {
                pendingSaves.decrementAndGet();
                if (success) {
                    onCaptureSaved(syncAlbum);
                } else {
                    maybeFinishAfterSaves();
                }
            });
        });
    }

    /** 后台落盘全部结束、且没有未处理的照片时，才真正退出会话。 */
    private void maybeFinishAfterSaves() {
        if (pendingSaves.get() <= 0 && pendingFinishAfterCapture && !isCaptureProcessing) {
            pendingFinishAfterCapture = false;
            finishWithSession();
        }
    }

    /** 日期子目录名（yyyyMMdd）；未开启按日期分文件夹时返回 null。 */
    private String dateFolderName() {
        if (!CameraPrefs.dateFolder(this)) return null;
        return new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }

    /** 额外保存位置（SAF 目录）：失败只提示，不影响主流程 */
    private void copyToCustomDir(File src) {
        try {
            String uriStr = getSharedPreferences("watermark_settings", MODE_PRIVATE)
                    .getString("custom_dir_uri", "");
            if (uriStr == null || uriStr.isEmpty() || src == null || !src.isFile()) return;
            androidx.documentfile.provider.DocumentFile dir =
                    androidx.documentfile.provider.DocumentFile.fromTreeUri(this,
                            android.net.Uri.parse(uriStr));
            if (dir == null || !dir.canWrite()) {
                showTopToast("额外目录不可写");
                return;
            }
            // 按日期建子目录，和 DCIM 的行为保持一致
            String dayFolder = dateFolderName();
            if (dayFolder != null) {
                dir = childDirectory(dir, dayFolder);
                if (dir == null) {
                    showTopToast("额外目录创建子文件夹失败");
                    return;
                }
            }
            String name = src.getName();
            String mime = name.toLowerCase().endsWith(".mp4") ? "video/mp4" : "image/jpeg";
            androidx.documentfile.provider.DocumentFile dst = dir.createFile(mime, name);
            if (dst == null) {
                showTopToast("额外目录创建文件失败");
                return;
            }
            try (java.io.InputStream in = new java.io.FileInputStream(src);
                 java.io.OutputStream out = getContentResolver().openOutputStream(dst.getUri())) {
                if (out == null) {
                    showTopToast("额外目录打开失败");
                    return;
                }
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (Throwable t) {
            Log.w(TAG, "额外目录写入失败", t);
            showTopToast("额外目录写入失败");
        }
    }

    /** 在 SAF 目录里找/建子目录。 */
    private androidx.documentfile.provider.DocumentFile childDirectory(
            androidx.documentfile.provider.DocumentFile parent, String name) {
        try {
            for (androidx.documentfile.provider.DocumentFile f : parent.listFiles()) {
                if (f.isDirectory() && name.equals(f.getName())) return f;
            }
            return parent.createDirectory(name);
        } catch (Throwable t) {
            Log.w(TAG, "创建子目录失败: " + name, t);
            return null;
        }
    }


    /** 按目标宽度采样解码，避免大图直接进内存 */
    private android.graphics.Bitmap decodeSampled(File f, int targetW) {
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / sample > targetW) sample *= 2;
            android.graphics.BitmapFactory.Options real = new android.graphics.BitmapFactory.Options();
            real.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), real);
        } catch (Throwable t) {
            return null;
        }
    }

    private void onCaptureSaved(boolean syncedToAlbum) {
        sessionShotCount++;
        updateSessionCount();
        // 拍照已有确认页，保存后不再弹提示
        if (isVideoMode) showTopToast("视频已保存");
        maybeFinishAfterSaves();
    }

    /**
     * 屏幕上部居中显示的轻提示。
     * 用自定义视图而不是普通文本 Toast：普通 Toast 在部分系统版本上会被强制到底部，
     * 那正好盖住快门/闪光灯/退出所在的操作区；自定义视图的 {setGravity} 才稳定生效。
     */
    private void showTopToast(String message) {
        try {
            Toast toast = new Toast(this);
            TextView view = new TextView(this);
            view.setText(message);
            view.setTextColor(0xFFF3EDE1);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            view.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            view.setLetterSpacing(0.06f);
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xF2101013);
            background.setStroke(dpToPx(1), 0x66D99B3C);
            background.setCornerRadius(dpToPx(2));
            view.setBackground(background);
            view.setPadding(dpToPx(16), dpToPx(9), dpToPx(16), dpToPx(9));
            toast.setView(view);
            toast.setDuration(Toast.LENGTH_SHORT);
            // 顶部居中：避开底部 120dp 的操作区，也避开左下水印预览
            toast.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dpToPx(72));
            toast.show();
        } catch (Exception e) {
            Log.w(TAG, "显示提示失败", e);
        }
    }

    // region --- 会话退出：把本次新增图片信息交接给前端 ---

    /** 退出入口（返回键 / 右上角关闭按钮）。正在保存/正在录像时延迟到完成后再退出，避免丢数据。 */
    @Override
    public void onBackPressed() {
        // 确认页打开时，返回键等同「重拍」，不退出相机
        if (reviewOverlay != null) {
            dismissReview(false);
            return;
        }
        super.onBackPressed();
    }

    private void requestExit() {
        if (isRecording) {
            // 先停止录像，Finalize 回调里入库后再退出
            pendingFinishAfterCapture = true;
            stopRecording();
            return;
        }
        // 还有照片在后台写盘：等它们全部写完再退出，绝不丢片
        if (isCaptureProcessing || pendingSaves.get() > 0) {
            pendingFinishAfterCapture = true;
            return;
        }
        finishWithSession();
    }

    /**
     * 结束本次拍照会话：
     * 有照片 → 以 RESULT_OK 回传「本次新增的库记录」（照片早已入库，前端只负责刷新列表）；
     * 无照片 → RESULT_CANCELED（等同于用户取消）。
     */
    private void finishWithSession() {
        int count = CameraSessionStore.getRecordCount();
        if (count <= 0) {
            CameraSessionStore.clearCurrent(this);
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        setResult(RESULT_OK, CameraSessionStore.buildResultIntent(this));
        // 重置内存会话状态；中转目录只剩余空目录/已入库文件，交由 GC 回收
        CameraSessionStore.closeSession();
        finish();
    }
    // endregion

    /**
     * 将刚拍摄、尚未叠加水印的原始照片复制为同目录下的 "*_原图.jpg" 文件，
     * 随后由 processImageOverlays 统一完成旋转和 EXIF 处理
     */
    private File copyOriginalImage(File photoFile) throws IOException {
        String name = photoFile.getName();
        int dotIndex = name.lastIndexOf('.');
        String originalName = (dotIndex > 0 ? name.substring(0, dotIndex) : name) + "_原图.jpg";
        File originalFile = new File(photoFile.getParentFile(), originalName);
        try (java.io.InputStream in = new java.io.FileInputStream(photoFile);
             FileOutputStream out = new FileOutputStream(originalFile)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
        }
        return originalFile;
    }

    private android.net.Uri copyToDcim(File sourceFile) throws IOException {
        return copyToDcim(sourceFile, true);
    }

    /** 写一份到系统相册（DCIM/Camera）。返回这条 MediaStore 记录的 Uri，供相册同步对账用。 */
    private android.net.Uri copyToDcim(File sourceFile, boolean showToast) throws IOException {
        ContentValues values = new ContentValues();
        String fileName = sourceFile.getName();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        // 按日期分子文件夹，几百张之后在相册/文件管理器里仍然好找
        String relativePath = Environment.DIRECTORY_DCIM + File.separator + "Camera";
        String dayFolder = dateFolderName();
        if (dayFolder != null) relativePath += File.separator + dayFolder;
        values.put(MediaStore.Images.Media.RELATIVE_PATH, relativePath);
        values.put(MediaStore.Images.Media.IS_PENDING, 1); 

        ContentResolver resolver = getContentResolver();
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        
        Uri itemUri = null;
        try {
            itemUri = resolver.insert(collection, values);
            if (itemUri == null) {
                throw new IOException("无法创建 MediaStore 记录");
            }

            try (java.io.OutputStream out = resolver.openOutputStream(itemUri);
                 java.io.InputStream in = new java.io.FileInputStream(sourceFile)) {
                
                if (out == null) {
                    throw new IOException("无法打开 MediaStore Uri 的输出流");
                }

                byte[] buf = new byte[64 * 1024];
                int len;
                while ((len = in.read(buf)) > 0) {
                    out.write(buf, 0, len);
                }
            }

            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(itemUri, values, null, null);
            Log.d(TAG, "照片已成功同步到相册: " + itemUri);
            if (showToast) {
                runOnUiThread(() -> Toast.makeText(CameraActivity.this, "照片已保存并同步到相册", Toast.LENGTH_SHORT).show());
            }
            return itemUri;
        } catch (Exception e) {
            Log.e(TAG, "同步到相册失败", e);
            if (itemUri != null) {
                resolver.delete(itemUri, null, null);
            }
            throw new IOException("同步到相册失败: " + e.getMessage(), e);
        }
    }
    /**
     * 图片处理统一管线：按 EXIF 旋转像素、可选叠加水印/二维码、重写 EXIF（含 GPS）。
     * 本方法在 UI 线程同步执行（处理期间界面会短暂停顿），绘制水印位图的工作由调用方在快门瞬间完成。
     *
     * @param applyOverlays true=水印图（叠加水印和二维码）；false=无水印原图（其余处理完全一致）
     * @param state         拍摄瞬间的快照（水印位图、GPS），保证同一张照片所用数据一致
     */
    /**
     * 把「旋转/镜像 + 水印」一次性合成进 JPEG，覆盖写回原路径。
     *
     * @param previewWidth >0 时顺手缩一张该宽度的预览图返回（确认页用），0 表示不需要
     * @return 预览图；previewWidth<=0 或无需缩放时返回 null
     */
    private Bitmap processImageOverlays(String imagePath, boolean applyOverlays,
                                        CapturedState state, int previewWidth) throws IOException {
        android.graphics.BitmapFactory.Options decodeOpts = new android.graphics.BitmapFactory.Options();
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap originalBitmap = BitmapFactory.decodeFile(imagePath, decodeOpts);
        if (originalBitmap == null) throw new IOException("无法解码图片文件");

        ExifInterface oldExif = new ExifInterface(imagePath);
        int orientation = oldExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);

        int degrees = 0;
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: degrees = 90; break;
            case ExifInterface.ORIENTATION_ROTATE_180: degrees = 180; break;
            case ExifInterface.ORIENTATION_ROTATE_270: degrees = 270; break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: degrees = 0; break;
            default: degrees = 0; break;
        }
        Matrix matrix = new Matrix();
        if (degrees != 0) matrix.postRotate(degrees);
        // 前置预览是镜像的，最终照片也必须补一次水平镜像，才能与预览一致。
        if (state.frontCamera) {
            matrix.postScale(-1f, 1f);
        }

        // 一次成型：直接把「旋转/镜像」画进目标位图，省掉中间那张全尺寸副本
        // （12MP 图的一张副本就是 48MB，旧实现每次要多分配一张再丢给 GC）。
        // 调色也挂在这张 Paint 上：一次绘制同时完成变换 + 色彩风格，不再多开一遍画布。
        Paint drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        ColorMatrixColorFilter colorFilter =
                applyOverlays ? colorFilterFor(CameraPrefs.colorStyle(this)) : null;
        if (colorFilter != null) drawPaint.setColorFilter(colorFilter);

        final Bitmap finalBitmap;
        boolean needTransform = degrees != 0 || state.frontCamera;
        if (needTransform) {
            // 按变换后的实际外接矩形定尺寸，再平移到画布原点：
            // 这样 90° 旋转会自动换宽高、镜像也不会跑到画布外面去。
            RectF bounds = new RectF(0, 0, originalBitmap.getWidth(), originalBitmap.getHeight());
            matrix.mapRect(bounds);
            matrix.postTranslate(-bounds.left, -bounds.top);
            finalBitmap = Bitmap.createBitmap(Math.round(bounds.width()), Math.round(bounds.height()),
                    Bitmap.Config.ARGB_8888);
            Canvas overlayCanvas = new Canvas(finalBitmap);
            overlayCanvas.drawBitmap(originalBitmap, matrix, drawPaint);
            originalBitmap.recycle();
        } else if (colorFilter != null) {
            // 只调色、不旋转：也要过一遍画布，否则 ColorMatrix 无处生效
            finalBitmap = Bitmap.createBitmap(originalBitmap.getWidth(),
                    originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
            new Canvas(finalBitmap).drawBitmap(originalBitmap, 0f, 0f, drawPaint);
            originalBitmap.recycle();
        } else {
            finalBitmap = originalBitmap.copy(Bitmap.Config.ARGB_8888, true);
            if (finalBitmap != originalBitmap) originalBitmap.recycle();
        }

        if (applyOverlays && state.showWatermark && state.watermarkConfig != null) {
            // 打卡排版：直接按照片尺寸绘制，不依赖预览 View
            PunchWatermark.draw(this, finalBitmap, state.address,
                    state.watermarkConfig.chip, state.watermarkConfig.footer, state.watermarkConfig.logo,
                    state.watermarkConfig.scale, state.watermarkConfig.style,
                    state.watermarkConfig.title, state.watermarkConfig.content,
                    state.watermarkConfig.dept, CameraPrefs.staffLine(this), state.captureTimeMs);
        }

        // 先把预览图缩出来（此时 finalBitmap 还在内存里，比重开一次文件解码快得多）
        Bitmap preview = null;
        if (previewWidth > 0) {
            int w = finalBitmap.getWidth();
            if (w > previewWidth) {
                int h = Math.max(1, Math.round(
                        finalBitmap.getHeight() * (previewWidth / (float) w)));
                preview = Bitmap.createScaledBitmap(finalBitmap, previewWidth, h, true);
            }
        }

        int jpegQuality = CameraPrefs.lowSpec(this) ? 85 : 92;
        try (FileOutputStream out = new FileOutputStream(imagePath)) {
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out);
        }
        finalBitmap.recycle();

        ExifInterface newExif = new ExifInterface(imagePath);

        copyExifTags(oldExif, newExif);

        newExif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_NORMAL));

        if (newExif.getAttribute(ExifInterface.TAG_DATETIME) == null) {
            String currentTimestamp = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.getDefault()).format(new Date());
            newExif.setAttribute(ExifInterface.TAG_DATETIME, currentTimestamp);
            newExif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, currentTimestamp);
            newExif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, currentTimestamp);
        }

        if (state.gpsValid) {
            Log.d(TAG, "正在写入拍摄瞬间的 GPS 信息到 EXIF");
            Location location = new Location("");
            location.setLatitude(state.lat);
            location.setLongitude(state.lon);
            location.setAltitude(state.alt);
            newExif.setGpsInfo(location);
        } else {
            Log.w(TAG, "最终未写入 GPS 信息。");
            if (applyOverlays && !gpsWarningShown) {
                // 每个会话只提示一次（连续拍照时不反复弹窗挡住快门），原图不重复提示
                gpsWarningShown = true;
                showTopToast("GPS信号弱，未写入位置信息");
            }
        }

        newExif.saveAttributes();

        return preview;
    }

    /**
     * 色彩风格滤镜。挂在合成时的那张 Paint 上，一次绘制顺带完成调色，
     * 不额外开画布、也不额外遍历一遍像素。
     *
     * <p>做在后处理而不走相机 {@code CONTROL_AWB_MODE} 的预设：
     * AWB 预设各厂商实现差异极大（有的直接变成奇怪色偏），矩阵调色是确定的。
     * 调色只作用在成片，原图（save_original）保持相机直出。
     */
    private static ColorMatrixColorFilter colorFilterFor(String style) {
        if (style == null) return null;
        ColorMatrix m = new ColorMatrix();
        ColorMatrix tune;
        switch (style) {
            case "vivid":
                // 鲜艳：饱和度 +18%，对比度 +6%（围绕中灰 128 拉伸：1.06x - 7.7）
                m.setSaturation(1.18f);
                tune = new ColorMatrix(new float[]{
                        1.06f, 0f, 0f, 0f, -7.7f,
                        0f, 1.06f, 0f, 0f, -7.7f,
                        0f, 0f, 1.06f, 0f, -7.7f,
                        0f, 0f, 0f, 1f, 0f});
                m.postConcat(tune);
                return new ColorMatrixColorFilter(m);
            case "soft":
                // 柔和：饱和度 -12%，对比度 -4%，整体提亮 6/255，适合拍人像/室内
                m.setSaturation(0.88f);
                tune = new ColorMatrix(new float[]{
                        0.96f, 0f, 0f, 0f, 6f,
                        0f, 0.96f, 0f, 0f, 6f,
                        0f, 0f, 0.96f, 0f, 6f,
                        0f, 0f, 0f, 1f, 0f});
                m.postConcat(tune);
                return new ColorMatrixColorFilter(m);
            default:
                return null;
        }
    }

    private void copyExifTags(ExifInterface oldExif, ExifInterface newExif) {
        String[] tagsToCopy = {
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_ISO_SPEED,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_METERING_MODE,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_SCENE_CAPTURE_TYPE,
            ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        };

        for (String tag : tagsToCopy) {
            String value = oldExif.getAttribute(tag);
            if (value != null) {
                newExif.setAttribute(tag, value);
            }
        }
    }

    private File createImageFile() throws IOException {
        // 会话目录中的新文件；不再像旧实现那样清空目录，否则会删掉本次会话里已经拍好的照片
        return CameraSessionStore.createPhotoFile(this);
    }

    private void handlePhotoError(String message, Throwable e) {
        Log.e(TAG, message, e);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        isCaptureProcessing = false;
        setCaptureButtonEnabled(true);
        // 单张失败不再直接退出相机：用户的其它已拍照片还在会话里，可以继续拍或直接退出交付
        maybeFinishAfterSaves();
    }
    // endregion

    // region --- [Refactored] 水印数据驱动和UI构建 ---

    private void updateWatermarkItem(String itemId, String newValue) {
        if (itemId == null) return;
        if (newValue == null) newValue = "";

        String oldValue = watermarkDataStore.put(itemId, newValue);
        
        if (newValue.equals(oldValue)) {
            return;
        }

        if (Looper.myLooper() != Looper.getMainLooper()) {
            final String finalValue = newValue;
            runOnUiThread(() -> updateTextView(itemId, finalValue));
        } else {
            updateTextView(itemId, newValue);
        }
    }

    private void updateTextView(String itemId, String value) {
        WeakReference<TextView> ref = watermarkViewMap.get(itemId);
        if (ref != null) {
            TextView textView = ref.get();
            if (textView != null) {
                if (!textView.getText().toString().equals(value)) {
                    textView.setText(value);
                }
            } else {
                watermarkViewMap.remove(itemId);
            }
        }
    }

    private void updateDynamicItemsByType(String typeToUpdate, String newValue) {
        if (watermarkConfig == null) return;

        for (Section s : new Section[]{watermarkConfig.header, watermarkConfig.body, watermarkConfig.foot}) {
            if (s == null) continue;
            
            if (s.title != null && typeToUpdate.equals(s.title.type)) {
                updateWatermarkItem(s.title.id, newValue);
            }
            if (s.content != null) {
                for (WatermarkItem item : s.content.values()) {
                    if (typeToUpdate.equals(item.type)) {
                        updateWatermarkItem(item.id, newValue);
                    }
                }
            }
        }
    }

    private void resetGpsDependentData() {
        String coordText = "定位中...";
        String roadText = "暂无道路信息";
        String pileText = "暂无桩号";
        String manualLocation = CameraPrefs.customLocation(this);
        String addressText = manualLocation.isEmpty() ? "获取地址中..." : manualLocation;

        // 同步重置内存中的数据，避免下次 onResume 时恢复旧值
        currentAddress = "获取地址中...";
        currentRoadMatch = null;
        
        if (watermarkConfig == null) return;

        for (Section s : new Section[]{watermarkConfig.header, watermarkConfig.body, watermarkConfig.foot}) {
            if (s == null) continue;

            if (s.title != null) {
                resetItemIfGpsDependent(s.title, coordText, roadText, pileText, addressText);
            }
            if (s.content != null) {
                for (WatermarkItem item : s.content.values()) {
                    resetItemIfGpsDependent(item, coordText, roadText, pileText, addressText);
                }
            }
        }
    }

    private void resetItemIfGpsDependent(WatermarkItem item, String coord, String road, String pile, String address) {
        switch (item.type) {
            case "camera_coord":
                updateWatermarkItem(item.id, coord);
                break;
            case "road":
                updateWatermarkItem(item.id, road);
                break;
            case "camera_pile":
                updateWatermarkItem(item.id, pile);
                break;
            case "address":
                updateWatermarkItem(item.id, address);
                break;
        }
    }

    private void initializeDataStore() {
        watermarkDataStore.clear();
        if (watermarkConfig == null) return;

        List<Section> sections = new ArrayList<>();
        if (watermarkConfig.header != null) sections.add(watermarkConfig.header);
        if (watermarkConfig.body != null) sections.add(watermarkConfig.body);
        if (watermarkConfig.foot != null) sections.add(watermarkConfig.foot);

        for (Section section : sections) {
            if (!section.display) continue;
            
            if (section.title != null) {
                watermarkDataStore.put(section.title.id, getContentValue(section.title));
            }
            if (section.content != null) {
                for (WatermarkItem item : section.content.values()) {
                    watermarkDataStore.put(item.id, getContentValue(item));
                }
            }
        }
    }

    private void setupWatermarkPreview() {
        if (!showWatermark || watermarkConfig == null) return;
        
        initializeDataStore();

        watermarkContainer.removeAllViews();
        watermarkViewMap.clear();

        // 打卡排版：预览直接用同一套渲染，所见即所得
        if (true) {
            // 打卡/记录样式自己排版，容器不参与旋转和缩放
            watermarkContainer.setRotation(0f);
            PunchWatermarkView pv = new PunchWatermarkView(this);
            pv.setTexts(watermarkConfig.chip, watermarkConfig.footer, watermarkConfig.logo,
                    watermarkConfig.scale, watermarkConfig.style,
                    watermarkConfig.title, watermarkConfig.content, watermarkConfig.dept,
                    CameraPrefs.staffLine(this));
            PunchWatermark.setAddress(displayAddress());
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            watermarkContainer.addView(pv, wlp);
            watermarkContainer.setLayoutParams(new RelativeLayout.LayoutParams(
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                    RelativeLayout.LayoutParams.WRAP_CONTENT));
            positionWatermarkContainer();
            return;
        }

        List<Section> availableSections = new ArrayList<>();
        
        if (watermarkConfig.header != null && watermarkConfig.header.display) {
            availableSections.add(watermarkConfig.header);
        }
        if (watermarkConfig.body != null && watermarkConfig.body.display) {
            availableSections.add(watermarkConfig.body);
        }
        if (watermarkConfig.foot != null && watermarkConfig.foot.display) {
            availableSections.add(watermarkConfig.foot);
        }

        for (int i = 0; i < availableSections.size(); i++) {
            Section section = availableSections.get(i);
            boolean isFirst = (i == 0);
            boolean isLast = (i == availableSections.size() - 1);

            int[] padding;
            if (section == watermarkConfig.header) {
                padding = new int[]{wmDp(0), wmDp(0), wmDp(0), wmDp(0)};
            } else if (section == watermarkConfig.body) {
                padding = new int[]{wmDp(10), wmDp(4), wmDp(10), wmDp(4)};
            } else {
                padding = new int[]{wmDp(10), wmDp(4), wmDp(10), wmDp(4)};
            }
            
            ClippingFrameLayout sectionLayout = createSectionLayout(section, padding);
            
            if (sectionLayout != null) {
                float rTL = wmPx(watermarkConfig.radius[0]);
                float rTR = wmPx(watermarkConfig.radius[1]);
                float rBR = wmPx(watermarkConfig.radius[2]);
                float rBL = wmPx(watermarkConfig.radius[3]);

                float topLeftRadius = isFirst ? rTL : 0;
                float topRightRadius = isFirst ? rTR : 0;
                float bottomRightRadius = isLast ? rBR : 0;
                float bottomLeftRadius = isLast ? rBL : 0;

                float[] radii = new float[]{
                        topLeftRadius, topLeftRadius, topRightRadius, topRightRadius,
                        bottomRightRadius, bottomRightRadius, bottomLeftRadius, bottomLeftRadius
                };
                sectionLayout.setCornerRadiiPx(radii);

                if (sectionLayout.getChildCount() > 0) {
                    View child = sectionLayout.getChildAt(0);
                    if (child.getBackground() instanceof GradientDrawable) {
                        GradientDrawable background = (GradientDrawable) child.getBackground();
                        background.setCornerRadii(radii);
                    }
                }
                watermarkContainer.addView(sectionLayout);
            }
        }
        positionWatermarkContainer();
    }

    private ClippingFrameLayout createSectionLayout(Section section, int[] padding) {
        LinearLayout contentLayout = new LinearLayout(this);
        contentLayout.setOrientation(LinearLayout.VERTICAL);
        contentLayout.setPadding(padding[0], padding[1], padding[2], padding[3]);

        boolean hasContent = false;
        if (section.icon != null || section.title != null) {
            View headerView = createHeaderView(section.icon, section.title); 
            if (headerView != null) {
                contentLayout.addView(headerView);
                hasContent = true;
            }
        }
        for (WatermarkItem item : getSortedContentItems(section.content)) {
            View itemView = createContentItemView(item); 
            if (itemView != null) {
                contentLayout.addView(itemView);
                hasContent = true;
            }
        }

        if (!hasContent) {
            return null;
        }

        ClippingFrameLayout clippingContainer = new ClippingFrameLayout(this);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(section.background[3], section.background[0], section.background[1], section.background[2]));
        contentLayout.setBackground(background);
        clippingContainer.addView(contentLayout);
        return clippingContainer;
    }

    private View createHeaderView(WatermarkItem icon, WatermarkItem title) {
        LinearLayout rootHeaderLayout = new LinearLayout(this);
        rootHeaderLayout.setOrientation(LinearLayout.HORIZONTAL);
        rootHeaderLayout.setGravity(Gravity.CENTER_VERTICAL);

        boolean hasTitle = (title != null && !title.value.isEmpty());
        boolean hasIcon = (icon != null && icon.display);

        if (hasIcon) {
            int iconWidth = icon.width;
            int iconHeight = icon.height;

            if (iconWidth == 0 && iconHeight == 0) {
                hasIcon = false;
            } else if (iconWidth == 0 && iconHeight != 0) {
                rootHeaderLayout.setMinimumHeight(wmDp(iconHeight));
                hasIcon = false;
            } else if (iconWidth != 0 && iconHeight == 0) {
                hasIcon = false;
            }
        }

        if (!hasTitle && !hasIcon) {
            return null;
        }

        View iconView = null;
        if (hasIcon) {
            iconView = createIconView(icon);
            if (iconView == null) hasIcon = false;
        }

        View titleContainer = null;
        if (hasTitle) {
            RelativeLayout innerTitleContainer = new RelativeLayout(this);
            int[] padding = new int[]{wmDp(8), wmDp(8), wmDp(8), wmDp(8)};
            innerTitleContainer.setPadding(padding[0], padding[1], padding[2], padding[3]);
            
            String titleText = watermarkDataStore.get(title.id);
            if (titleText == null) titleText = title.value; // Fallback
            
            TextView titleView = createTextView(titleText, title.color, title.size, Typeface.BOLD);
            watermarkViewMap.put(title.id, new WeakReference<>(titleView));
            
            RelativeLayout.LayoutParams titleParams = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            );
            titleParams.addRule(RelativeLayout.CENTER_IN_PARENT);
            innerTitleContainer.addView(titleView, titleParams);
            titleContainer = innerTitleContainer;
        }
        
        String iconPos = (hasIcon && icon.position != null) ? icon.position : "left";

        if (hasIcon && hasTitle) {
            if ("right".equals(iconPos)) {
                LinearLayout.LayoutParams titleContainerParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
                rootHeaderLayout.addView(titleContainer, titleContainerParams);
                rootHeaderLayout.addView(iconView);
            } else { // 默认 left
                rootHeaderLayout.addView(iconView);
                LinearLayout.LayoutParams titleContainerParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
                rootHeaderLayout.addView(titleContainer, titleContainerParams);
            }
        } else if (hasTitle) {
            LinearLayout.LayoutParams titleContainerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            );
            rootHeaderLayout.addView(titleContainer, titleContainerParams);
        } else if (hasIcon) {
            if ("right".equals(iconPos)) {
                View spacer = new View(this);
                LinearLayout.LayoutParams spacerParams = new LinearLayout.LayoutParams(0, 0, 1.0f);
                rootHeaderLayout.addView(spacer, spacerParams);
            }
            rootHeaderLayout.addView(iconView);
        }

        return rootHeaderLayout;
    }

    private View createContentItemView(WatermarkItem item) {
        String value = watermarkDataStore.get(item.id);
        if (value == null) {
            value = "";
        }

        LinearLayout itemLayout = new LinearLayout(this);
        itemLayout.setOrientation(LinearLayout.HORIZONTAL);
        itemLayout.setPadding(0, wmPx(1), 0, wmPx(1));
        
        if (item.nameDisplay && !item.name.isEmpty()) {
            itemLayout.addView(createTextView(item.name + ": ", item.color, item.size, Typeface.BOLD));
        }

        TextView valueView = createTextView(value, item.color, item.size, Typeface.NORMAL);

        watermarkViewMap.put(item.id, new WeakReference<>(valueView));

        itemLayout.addView(valueView);

        return itemLayout;
    }

    private ImageView createIconView(WatermarkItem icon) {
        try {
            int width = wmDp(icon.width);
            int height = wmDp(icon.height);
            String cacheKey = icon.value + "@" + width + "x" + height;
            Bitmap cached = iconCache.get(cacheKey);
            if (cached != null && !cached.isRecycled()) {
                ImageView imageView = new ImageView(this);
                imageView.setImageBitmap(cached);
                return imageView;
            }
            Bitmap bitmap = loadBitmap(icon.value);
            if (bitmap == null) return null;
            Bitmap scaledBitmap = Bitmap.createScaledBitmap(bitmap, width, height, true);
            if (bitmap != scaledBitmap) bitmap.recycle();
            // 缓存缩放后的结果：水印缩放调整会反复重建视图，不能每次都重新解码
            iconCache.put(cacheKey, scaledBitmap);
            ImageView imageView = new ImageView(this);
            imageView.setImageBitmap(scaledBitmap);
            return imageView;
        } catch (Exception e) {
            Log.e(TAG, "创建图标失败", e);
            return null;
        }
    }

    private TextView createTextView(String text, int color, float size, int typefaceStyle) {
        TextView textView = new TextView(this);
        textView.setText(text);
        textView.setTextColor(color);
        // 使用固定 px 字号，避免系统字体缩放（老年模式 fontScale）影响烧进照片的文字大小
        textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, wmDp(size));
        textView.setTypeface(Typeface.DEFAULT, typefaceStyle);
        textView.setMaxWidth(wmPx(MAX_WATERMARK_LINE_WIDTH_DP * watermarkConfig.scale));
        textView.setFontFeatureSettings("tnum");
        return textView;
    }

    /**
     * 显示 "input" 类型的编辑对话框
     * @param item 正在编辑的 WatermarkItem 对象 (用于读写 value)
     */
    private void showInputDialog(WatermarkItem item) {
        if (isFinishing() || isDestroyed()) {
            return;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(item.name);

        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        
        input.setText(watermarkDataStore.get(item.id)); 
        input.setSelection(input.getText().length());

        FrameLayout container = new FrameLayout(this);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        int margin = dpToPx(20);
        params.setMargins(margin, dpToPx(10), margin, dpToPx(10));
        input.setLayoutParams(params);
        container.addView(input);
        builder.setView(container);

        builder.setPositiveButton("确定", (dialog, which) -> {
            haptic();
            String newValue = input.getText().toString();
            
            // 1. 更新 WatermarkItem 内存中的值 (用于持久化或下次打开)
            item.value = newValue; 
            
            // 2. 触发单一数据驱动更新 (更新 UI)
            updateWatermarkItem(item.id, newValue);

            // [新增] 3. 如果是 input_auto_save 类型，执行持久化保存
            if ("input_auto_save".equals(item.type)) {
                saveConfigForAutoSaveItem(item.id, newValue);
            }
        });
        builder.setNegativeButton("取消", (dialog, which) -> {
            haptic();
            dialog.cancel();
        });
        builder.show();
    }
    
    // [MODIFIED] 使用 WatermarkConfigManager 进行保存
    private void saveConfigForAutoSaveItem(String itemId, String newValue) {
        new Thread(() -> {
            // 获取最新配置（可能是缓存的）
            String configJson = WatermarkConfigManager.getInstance(this).getConfig();
            
            if (configJson == null) return; 
            
            try {
                JSONObject root = new JSONObject(configJson);
                JSONObject watermark = root.optJSONObject("watermark");
                if (watermark == null) return;
                
                boolean updated = false;
                String[] sections = {"header", "body", "foot"};
                
                // 遍历所有 section 寻找匹配的 item ID
                for (String sectionName : sections) {
                    JSONObject section = watermark.optJSONObject(sectionName);
                    if (section == null) continue;
                    
                    JSONObject content = section.optJSONObject("content");
                    if (content != null && content.has(itemId)) {
                        JSONObject itemObj = content.getJSONObject(itemId);
                        itemObj.put("value", newValue);
                        updated = true;
                        // 找到并更新后跳出循环
                        break; 
                    }
                }
                
                if (updated) {
                    // 使用 Manager 保存更新后的配置
                    WatermarkConfigManager.getInstance(this).saveConfig(root.toString());
                }
                
            } catch (JSONException e) {
                Log.e(TAG, "保存 input_auto_save 配置失败", e);
            }
        }).start();
    }

    /**
     * 处理水印容器点击事件 (用于 "input" 字段)
     */
    private void handleWatermarkClick() {
        hideZoomPanel();
        // 1. 收集所有 "input" 和 "input_auto_save" 字段
        List<WatermarkItem> inputItems = collectInputItems();

        // 2. 没有 input 字段则不操作
        if (inputItems.isEmpty()) {
            return;
        }

        // 3. 优化: 只有一个 input 字段，直接显示对话框
        if (inputItems.size() == 1) {
            showInputDialog(inputItems.get(0));
            return;
        }

        // 4. 多个 input 字段，显示选择列表
        String[] itemNames = new String[inputItems.size()];
        for (int i = 0; i < inputItems.size(); i++) {
            itemNames[i] = inputItems.get(i).name;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("选择要输入的字段");
        builder.setItems(itemNames, (dialog, which) -> {
            haptic();
            // 5. 获取选择项
            WatermarkItem selectedItem = inputItems.get(which);
            // 6. 显示该项的输入对话框
            showInputDialog(selectedItem);
        });
        
        builder.setNegativeButton("取消", (dialog, which) -> {
            haptic();
            dialog.cancel();
        });
        builder.show();
    }

    /**
     * 从配置中收集所有 "input" 类型的 WatermarkItem
     */
    private List<WatermarkItem> collectInputItems() {
        List<WatermarkItem> items = new ArrayList<>();
        if (watermarkConfig == null) {
            return items;
        }

        addInputItemsFromSection(items, watermarkConfig.header);
        addInputItemsFromSection(items, watermarkConfig.body);
        addInputItemsFromSection(items, watermarkConfig.foot);

        // 按 'index' 排序
        Collections.sort(items, Comparator.comparingInt(o -> o.index));
        return items;
    }

    /**
     * 辅助方法: 从 Section 提取 "input" 字段
     */
    private void addInputItemsFromSection(List<WatermarkItem> list, Section section) {
        if (section == null || section.content == null) {
            return;
        }
        for (WatermarkItem item : section.content.values()) {
            // [修改] 支持 input 和 input_auto_save 类型
            if ("input".equals(item.type) || "input_auto_save".equals(item.type)) {
                list.add(item);
            }
        }
    }
    // endregion

    // region --- UI 定位与旋转 ---
    private void updateUiRotation(int rotation) {
        float targetRotation;
        switch (rotation) {
            case Surface.ROTATION_90: targetRotation = 90; break;
            case Surface.ROTATION_270: targetRotation = -90; break;
            default: targetRotation = 0; break;
        }
        AccelerateDecelerateInterpolator interpolator = new AccelerateDecelerateInterpolator();
        watermarkContainer.animate().rotation(targetRotation).setInterpolator(interpolator).setDuration(300).start();
        // 控制键都改成圆形/对称图标，不再随方向旋转：顶栏图标始终保持正向，录像停止方块也不会转成菱形
        positionWatermarkContainer();
    }

    private void positionWatermarkContainer() {
        if (watermarkConfig == null) return;
        watermarkContainer.post(() -> {
            RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) watermarkContainer.getLayoutParams();
            if(params == null) params = new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);

            params.removeRule(RelativeLayout.ALIGN_PARENT_LEFT);
            params.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT);
            params.removeRule(RelativeLayout.ALIGN_PARENT_TOP);
            params.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
            params.leftMargin = params.topMargin = params.rightMargin = params.bottomMargin = 0;

            // 固定 10px 安全边距，不再按屏幕密度放大
            int margin = 10;
            int width = watermarkContainer.getWidth();
            int height = watermarkContainer.getHeight();
            Position pos = watermarkConfig.position;

            applyWatermarkPosition(params, pos, margin, width, height, currentRotation);
            watermarkContainer.setLayoutParams(params);
        });
    }

    private static final int EDGE_LEFT = 0;
    private static final int EDGE_TOP = 1;
    private static final int EDGE_RIGHT = 2;
    private static final int EDGE_BOTTOM = 3;

    /**
     * 按旋转后的“可视矩形”给水印定位。
     *
     * <p>{@link View#setRotation(float)} 只改变绘制，不改变 LayoutParams 使用的布局边界：
     * 布局框仍是 w×h，但旋转 90/270 后屏幕上看到的是 h×w。两者中心重合，
     * 所以可视边与布局边之间存在 (w-h)/2 的偏移。旧实现对四个角、两个旋转方向
     * 分别手工加减 offset，符号并不一致，导致部分组合下水印离目标角落少了
     * 一个配置偏移量（手机顺时针转 90° 时尤其明显）。
     *
     * <p>这里先把配置的锚边（left/right/top/bottom）换算成旋转后屏幕上的可视边，
     * 再从可视边反推布局边距，四个角、两个旋转方向共用同一套计算。
     */
    private void applyWatermarkPosition(RelativeLayout.LayoutParams params, Position pos,
                                        int margin, int w, int h, int rotation) {
        if (pos == null) return;
        boolean sideways = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        int visualWidth = sideways ? h : w;
        int visualHeight = sideways ? w : h;
        // 可视框左上角相对布局框左上角的偏移
        int insetX = (w - visualWidth) / 2;
        int insetY = (h - visualHeight) / 2;

        if (pos.left != null) {
            applyEdge(params, visualEdge(EDGE_LEFT, rotation), edgeDistance(pos.left, margin), insetX, insetY);
        } else if (pos.right != null) {
            applyEdge(params, visualEdge(EDGE_RIGHT, rotation), edgeDistance(pos.right, margin), insetX, insetY);
        }
        if (pos.top != null) {
            applyEdge(params, visualEdge(EDGE_TOP, rotation), edgeDistance(pos.top, margin), insetX, insetY);
        } else if (pos.bottom != null) {
            applyEdge(params, visualEdge(EDGE_BOTTOM, rotation), edgeDistance(pos.bottom, margin), insetX, insetY);
        }
    }

    /** 配置边距（随水印缩放到 px）+ 固定的 10px 安全边距。 */
    private int edgeDistance(float configValue, int margin) {
        return Math.round(configValue * watermarkConfig.scale) + margin;
    }

    /**
     * 水印内容坐标系的边在给定旋转下对应屏幕上的哪条可视边。
     * 边编号按顺时针排列：0=left、1=top、2=right、3=bottom。
     */
    private static int visualEdge(int contentEdge, int rotation) {
        switch (rotation) {
            case Surface.ROTATION_90:  return (contentEdge + 1) % 4;  // 顺时针 90°：left→top、bottom→left
            case Surface.ROTATION_270: return (contentEdge + 3) % 4;  // 逆时针 90°：left→bottom、bottom→right
            default:                   return contentEdge;
        }
    }

    /** 把 10px 边距加到“可视边”上，再减去可视框与布局框的偏移。 */
    private static void applyEdge(RelativeLayout.LayoutParams params, int edge, int distance,
                                  int insetX, int insetY) {
        switch (edge) {
            case EDGE_LEFT:
                params.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
                params.leftMargin = distance - insetX;
                break;
            case EDGE_TOP:
                params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                params.topMargin = distance - insetY;
                break;
            case EDGE_RIGHT:
                params.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
                params.rightMargin = distance - insetX;
                break;
            case EDGE_BOTTOM:
                params.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                params.bottomMargin = distance - insetY;
                break;
            default:
                break;
        }
    }

    // region --- 水印位置/大小可视化调整 ---

    /**
     * 长按水印进入调整模式：单指拖动改位置、双指缩放改大小、点空白处保存退出。
     *
     * <p>实现上用 {@link View#setTranslationX(float)} 做视觉位移而不是改 margin：
     * 打卡排版的水印容器是 MATCH_PARENT 宽度，改 margin 会让容器变窄、整块水印跟着缩小。</p>
     */
    private void enterWatermarkAdjustMode() {
        if (wmAdjustMode || !showWatermark || watermarkConfig == null || watermarkContainer == null) return;
        wmAdjustMode = true;
        wmDragging = false;
        wmStartTransX = watermarkContainer.getTranslationX();
        wmStartTransY = watermarkContainer.getTranslationY();
        wmDragOriginX = wmStartTransX;
        wmDragOriginY = wmStartTransY;
        wmAdjustScaleBackup = watermarkConfig.scale;
        Position p = watermarkConfig.position;
        wmAdjustPosBackup = new float[]{
                p == null || p.left == null ? Float.NaN : p.left,
                p == null || p.right == null ? Float.NaN : p.right,
                p == null || p.top == null ? Float.NaN : p.top,
                p == null || p.bottom == null ? Float.NaN : p.bottom
        };
        haptic();
        showTopToast("拖动摆放水印 · 双指缩放大小 · 点空白处完成");
    }

    /** 调整模式下的拖动（像素位移，相对本次按下时的位置）。 */
    private void onWatermarkAdjustDrag(float rawX, float rawY) {
        if (!wmAdjustMode || watermarkContainer == null) return;
        float dx = rawX - wmDownRawX;
        float dy = rawY - wmDownRawY;
        if (Math.abs(dx) > 3 || Math.abs(dy) > 3) wmDragging = true;
        float[] pos = clampWatermarkTranslation(wmDragOriginX + dx, wmDragOriginY + dy);
        watermarkContainer.setTranslationX(pos[0]);
        watermarkContainer.setTranslationY(pos[1]);
    }

    /**
     * 把拖拽位移限制在预览区之内，避免水印被拖出画面后找不回来。
     *
     * <p>水印容器是 MATCH_PARENT 宽度，真正可见的只是内部绘制的那块卡片，
     * 所以这里按「容器布局位置 + 卡片外接矩形」算可视范围，再反推允许的位移区间。
     * 画面带旋转时布局框与可视框不一致，直接放行不做约束。</p>
     */
    private float[] clampWatermarkTranslation(float tx, float ty) {
        float[] out = {tx, ty};
        if (watermarkContainer == null || currentRotation != Surface.ROTATION_0) return out;
        View child = watermarkContainer.getChildAt(0);
        if (!(child instanceof PunchWatermarkView)) return out;
        android.graphics.RectF card = ((PunchWatermarkView) child).getCardBounds();
        int vw = watermarkContainer.getWidth();
        int vh = watermarkContainer.getHeight();
        if (card == null || vw <= 0 || vh <= 0) return out;
        final float edge = 8f; // 与内容至少保留 8px，贴边不会被裁掉
        float baseLeft = watermarkContainer.getLeft() + card.left;
        float baseRight = watermarkContainer.getLeft() + card.right;
        float baseTop = watermarkContainer.getTop() + card.top;
        float baseBottom = watermarkContainer.getTop() + card.bottom;
        float minTx = edge - baseLeft;
        float maxTx = vw - edge - baseRight;
        out[0] = minTx > maxTx ? minTx : Math.max(minTx, Math.min(maxTx, tx));
        float minTy = edge - baseTop;
        float maxTy = vh - edge - baseBottom;
        out[1] = minTy > maxTy ? minTy : Math.max(minTy, Math.min(maxTy, ty));
        return out;
    }

    /** 调整模式下的双指缩放：改的是水印的视觉大小，不是镜头变焦。 */
    private void onWatermarkAdjustScale(float factor) {
        if (!wmAdjustMode || watermarkConfig == null || watermarkContainer == null) return;
        float s = watermarkConfig.scale * factor;
        s = Math.max(0.4f, Math.min(1.8f, s));
        watermarkConfig.scale = s;
        View child = watermarkContainer.getChildAt(0);
        if (child instanceof PunchWatermarkView) {
            refreshPunchPreview((PunchWatermarkView) child);
            child.requestLayout();
        } else {
            // 旧版分区排版：整块按新 scale 重建（重建后仍然保持调整模式）
            boolean wasAdjust = wmAdjustMode;
            setupWatermarkPreview();
            wmAdjustMode = wasAdjust;
        }
    }

    /** 结束调整；apply=true 时把位置与缩放写回配置。 */
    private void exitWatermarkAdjustMode(boolean apply) {
        if (!wmAdjustMode || watermarkContainer == null) return;
        wmAdjustMode = false;
        wmDragging = false;

        float offsetX = watermarkContainer.getTranslationX();
        float offsetY = watermarkContainer.getTranslationY();
        watermarkContainer.setTranslationX(0f);
        watermarkContainer.setTranslationY(0f);

        if (!apply) {
            watermarkConfig.scale = wmAdjustScaleBackup;
            Position p = watermarkConfig.position;
            if (p != null) {
                p.left = Float.isNaN(wmAdjustPosBackup[0]) ? null : wmAdjustPosBackup[0];
                p.right = Float.isNaN(wmAdjustPosBackup[1]) ? null : wmAdjustPosBackup[1];
                p.top = Float.isNaN(wmAdjustPosBackup[2]) ? null : wmAdjustPosBackup[2];
                p.bottom = Float.isNaN(wmAdjustPosBackup[3]) ? null : wmAdjustPosBackup[3];
            }
            View child = watermarkContainer.getChildAt(0);
            if (child instanceof PunchWatermarkView) refreshPunchPreview((PunchWatermarkView) child);
            positionWatermarkContainer();
            return;
        }

        // 把屏幕位移换算回「水印内容坐标」的位移（水印可能带旋转）
        float[] delta = {offsetX, offsetY};
        Matrix inverse = new Matrix();
        if (watermarkContainer.getMatrix().invert(inverse)) {
            inverse.mapVectors(delta);
        }
        Position p = watermarkConfig.position;
        if (p == null) {
            p = new Position();
            watermarkConfig.position = p;
        }
        // 没有锚点时给一套默认：左下
        if (p.left == null && p.right == null) p.left = 10f;
        if (p.top == null && p.bottom == null) p.bottom = 10f;

        float scale = Math.max(0.4f, watermarkConfig.scale);
        float cfgDx = delta[0] / scale;
        float cfgDy = delta[1] / scale;
        if (p.left != null) {
            p.left = Math.max(0f, p.left + cfgDx);
        } else if (p.right != null) {
            p.right = Math.max(0f, p.right - cfgDx);
        }
        if (p.top != null) {
            p.top = Math.max(0f, p.top + cfgDy);
        } else if (p.bottom != null) {
            p.bottom = Math.max(0f, p.bottom - cfgDy);
        }

        persistWatermarkGeometry();
        positionWatermarkContainer();
        haptic();
        showTopToast("水印位置已保存");
    }

    /** 水印缩放/位置写回配置（整份 JSON 覆盖，其他字段保持不动）。 */
    private void persistWatermarkGeometry() {
        try {
            JSONObject root = new JSONObject(WatermarkConfigManager.getInstance(this).getConfig());
            JSONObject wm = root.optJSONObject("watermark");
            if (wm == null) {
                wm = new JSONObject();
                root.put("watermark", wm);
            }
            wm.put("scale", (double) Math.round(watermarkConfig.scale * 100) / 100.0);
            JSONObject pos = new JSONObject();
            Position p = watermarkConfig.position;
            if (p != null) {
                if (p.left != null) pos.put("left", round1(p.left));
                if (p.right != null) pos.put("right", round1(p.right));
                if (p.top != null) pos.put("top", round1(p.top));
                if (p.bottom != null) pos.put("bottom", round1(p.bottom));
            }
            wm.put("position", pos);
            WatermarkConfigManager.getInstance(this).saveConfig(root.toString());
        } catch (Throwable t) {
            Log.e(TAG, "保存水印位置失败", t);
            showTopToast("水印位置保存失败");
        }
    }

    private static double round1(float v) {
        return Math.round(v * 10) / 10.0;
    }

    /** 把当前配置里的打卡文案与缩放同步到预览视图。 */
    private void refreshPunchPreview(PunchWatermarkView pv) {
        if (pv == null || watermarkConfig == null) return;
        pv.setTexts(watermarkConfig.chip, watermarkConfig.footer, watermarkConfig.logo,
                watermarkConfig.scale, watermarkConfig.style,
                watermarkConfig.title, watermarkConfig.content, watermarkConfig.dept,
                CameraPrefs.staffLine(this));
    }

    // endregion

    private void showFocusIndicator(float x, float y) {
        removeFocusIndicator();
        ImageView indicator = new ImageView(this);
        indicator.setTag("focus_indicator");
        indicator.setBackgroundResource(R.drawable.focus_indicator_crosshair);
        int size = dpToPx(80);
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(size, size);
        // 触摸坐标是 TextureView 局部坐标；预览 View 可能被旋转/缩放，先换算到父容器坐标
        float[] parentPoint = {x, y};
        if (previewView != null) {
            previewView.getMatrix().mapPoints(parentPoint);
        }
        params.leftMargin = (int) (parentPoint[0] - size / 2f);
        params.topMargin = (int) (parentPoint[1] - size / 2f);
        ((ViewGroup) previewView.getParent()).addView(indicator, params);
        indicator.setAlpha(0f);
        indicator.setScaleX(1.5f);
        indicator.setScaleY(1.5f);
        indicator.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200)
                .withEndAction(() -> indicator.animate().alpha(0f).setStartDelay(1000).setDuration(800)
                        .withEndAction(this::removeFocusIndicator).start())
                .start();
    }

    private void removeFocusIndicator() {
        ViewGroup parent = (ViewGroup) previewView.getParent();
        View indicator = parent.findViewWithTag("focus_indicator");
        if (indicator != null) {
            indicator.animate().cancel();
            parent.removeView(indicator);
        }
    }
    // endregion

    // region --- 二维码生成 ---

    // endregion

    // region --- 配置解析 ---
    /**
     * 把「开关类」偏好作用到相机与预览。
     * 这些值不进水印 JSON，单独存偏好，改完返回相机即可生效。
     */
    private void applyRuntimePrefs() {
        showPhotoWatermark = CameraPrefs.photoWatermark(this);
        showVideoWatermark = CameraPrefs.videoWatermark(this);
        if (camera2Controller != null) {
            camera2Controller.setPhotoJpegQuality(CameraPrefs.jpegQuality(this));
            camera2Controller.setVideoShortSide(CameraPrefs.videoShortSideLimit(this));
            // 曝光补偿实时下发（设置页改完回来 onResume 就会走到这里）
            camera2Controller.setExposureCompensation(CameraPrefs.exposureIndex(this));
            // 低配机退回 FAST 后处理，别让 HIGH_QUALITY 的降噪/锐化拖慢出片
            camera2Controller.setHighQualityStill(!CameraPrefs.lowSpec(this));
        }
        if (watermarkContainer != null) {
            // 照片水印关掉时预览也隐藏，避免「预览有、拍出来没有」
            watermarkContainer.setVisibility(showWatermark && showPhotoWatermark
                    ? View.VISIBLE : View.GONE);
        }
    }

    private void parseConfig(String json) {
        try {
            JSONObject root = new JSONObject(json);
            if (root.has("camera")) parseCamera(root.getJSONObject("camera"));
            if (root.has("watermark")) parseWatermark(root.getJSONObject("watermark"));
            if (root.has("qrcode")) parseQrCode(root.getJSONObject("qrcode"));
            // 记下这次解析的指纹：onResume 里据此判断「要不要重建水印预览」
            // 水印样式/文案存在 HotDev 偏好里（不在 config JSON 里），所以指纹要把它一起算上
            lastLoadedConfig = json + "#" + punchFingerprint();
        } catch (JSONException e) {
            Log.e(TAG, "解析主配置失败", e);
            showWatermark = false;
            showQrCode = false;
        }
    }

    /** 打卡水印的「指纹」：样式、文案、记录人 —— 这些不在 config JSON 里，却是预览要重建的原因。 */
    private String punchFingerprint() {
        try {
            org.json.JSONObject p = HotDev.punchPrefs(this);
            if (p == null) p = HotDev.punch();
            // LOGO 也要进指纹：设置页换图不改配置 JSON，只改 dsh_logo.png，
            // 不带上文件状态的话从设置返回时预览不会重建，还是旧 LOGO。
            java.io.File logo = new java.io.File(getFilesDir(), "dsh_logo.png");
            String logoStamp = logo.isFile() ? logo.lastModified() + ":" + logo.length() : "none";
            return (p == null ? "-" : p.toString())
                    + "|" + CameraPrefs.staffName(this) + "|" + CameraPrefs.staffId(this)
                    + "|loc:" + CameraPrefs.customLocation(this)
                    + "|logo:" + logoStamp;
        } catch (Throwable t) {
            return "?";
        }
    }

    private void parseCamera(JSONObject json) {
        try {
            cameraConfig = new CameraConfig();
            cameraConfig.proportion = json.optString("proportion", "16:9");
            cameraConfig.sync_album = json.optBoolean("sync_album", false);
            // 旧配置无此字段时默认关闭提示音、不保存原图
            // 拍照声音默认开启；旧配置里没有该字段时也按开启处理
            cameraConfig.shutter_sound = json.optBoolean("shutter_sound", true);
            cameraConfig.save_original = json.optBoolean("save_original", false);
            if ("4:3".equals(cameraConfig.proportion)) {
                targetAspectRatio = 4f / 3f;
            } else {
                targetAspectRatio = 16f / 9f;
            }
            if (camera2Controller != null) {
                camera2Controller.setTargetAspectRatio(targetAspectRatio);
            }
        } catch (Exception e) {
            Log.e(TAG, "解析相机配置失败", e);
            targetAspectRatio = 16f / 9f;
        }
    }

    private void parseWatermark(JSONObject json) {
        try {
            watermarkConfig = new WatermarkConfig();
            watermarkConfig.enable = json.optBoolean("enable", false);
            if (!watermarkConfig.enable) {
                showWatermark = false; return;
            }
            watermarkConfig.scale = (float) json.optDouble("scale", 1.0);
            watermarkConfig.punch = "punch".equalsIgnoreCase(json.optString("style", ""));
            if (json.has("chip")) watermarkConfig.chip = json.optString("chip", "打卡");
            if (json.has("footer")) watermarkConfig.footer = json.optString("footer", "");
            String logo = json.optString("logo", "");
            // 打卡排版以存储卡上的 punch.json 为准（App 保存配置时不会覆盖它）
            try {
                org.json.JSONObject punch = HotDev.punchPrefs(this);
                String src = "prefs";
                if (punch == null) {
                    punch = HotDev.punch();
                    src = "file";
                }
                HotDev.lastSource = punch == null ? "none" : src;
                HotDev.lastStyle = punch == null ? -1 : punch.optInt("styleId", 1);
                HotDev.appendDebug("camera read style=" + HotDev.lastStyle + " from " + HotDev.lastSource);
                if (punch != null) {
                    watermarkConfig.punch = true;
                    watermarkConfig.style = punch.optInt("styleId", 1);
                    watermarkConfig.title = punch.optString("title", watermarkConfig.title);
                    watermarkConfig.content = punch.optString("content", watermarkConfig.content);
                    watermarkConfig.dept = punch.optString("dept", watermarkConfig.dept);
                    watermarkConfig.chip = punch.optString("chip", watermarkConfig.chip);
                    watermarkConfig.footer = punch.optString("footer", watermarkConfig.footer);
                    String pl = punch.optString("logo", "");
                    if (pl != null && !pl.isEmpty()) logo = pl;
                }
            } catch (Throwable ignored) {
            }
            if (logo == null || logo.trim().isEmpty()) {
                Section h = parseSection(json, "header");
                if (h != null && h.icon != null && h.icon.value != null) logo = h.icon.value;
            }
            watermarkConfig.logo = logo;
            parseFloatArray(json, "radius", watermarkConfig.radius);
            if (json.has("position")) parsePosition(json.getJSONObject("position"), watermarkConfig.position);
            watermarkConfig.header = parseSection(json, "header");
            watermarkConfig.body = parseSection(json, "body");
            watermarkConfig.foot = parseSection(json, "foot");
            
            showWatermark = (watermarkConfig.header != null && watermarkConfig.header.display) ||
                            (watermarkConfig.body != null && watermarkConfig.body.display) ||
                            (watermarkConfig.foot != null && watermarkConfig.foot.display);

        } catch (JSONException e) {
            Log.e(TAG, "解析水印配置失败", e);
            showWatermark = false;
        }
    }

    private void parseQrCode(JSONObject json) {
        // 定制版：移除照片二维码，无论配置怎么写都不叠加
        qrCodeConfig = null;
        showQrCode = false;
        return;
    }

    private void parseQrCodeDisabled(JSONObject json) {
        try {
            qrCodeConfig = new QrCodeConfig();
            qrCodeConfig.enable = json.optBoolean("enable", false);
            if (!qrCodeConfig.enable) {
                showQrCode = false; return;
            }
            qrCodeConfig.scale = (float) json.optDouble("scale", 1.0);
            if (json.has("position")) parsePosition(json.getJSONObject("position"), qrCodeConfig.position);
            if (json.has("radius")) parseFloatArray(json, "radius", qrCodeConfig.radius);
            if (json.has("padding")) parseFloatArray(json, "padding", qrCodeConfig.padding);
            showQrCode = true;
        } catch (JSONException e) {
            Log.e(TAG, "解析二维码配置失败", e);
            showQrCode = false;
        }
    }

    private Section parseSection(JSONObject config, String sectionName) throws JSONException {
        if (!config.has(sectionName)) return null;
        JSONObject sectionObj = config.getJSONObject(sectionName);
        Section section = new Section();
        
        if (sectionObj.has("display") && Boolean.FALSE.equals(sectionObj.opt("display"))) {
             section.display = false;
        }
        
        parseIntArray(sectionObj, "background", section.background);
        
        if (sectionObj.has("icon")) {
            section.icon = parseWatermarkItem(sectionObj.getJSONObject("icon"));
            section.icon.id = "_" + sectionName + "_icon"; 
        }
        if (sectionObj.has("title")) {
            section.title = parseWatermarkItem(sectionObj.getJSONObject("title"));
            section.title.id = "_" + sectionName + "_title"; 
        }
        if (sectionObj.has("content")) {
            JSONObject contentObj = sectionObj.getJSONObject("content");
            Iterator<String> keys = contentObj.keys();
            while (keys.hasNext()) {
                String key = keys.next(); 
                WatermarkItem item = parseWatermarkItem(contentObj.getJSONObject(key));
                item.id = key; 
                section.content.put(key, item);
            }
        }
        return section;
    }

    private WatermarkItem parseWatermarkItem(JSONObject obj) {
        WatermarkItem item = new WatermarkItem();
        
        if (obj.has("display") && Boolean.FALSE.equals(obj.opt("display"))) {
            item.display = false;
        }
        
        item.name = obj.optString("name", "");
        item.type = obj.optString("type", "string");
        item.value = obj.optString("value", ""); // "input" 类型的默认值
        item.position = obj.optString("position", "left");
        item.nameDisplay = obj.optBoolean("name_display", false);
        item.index = obj.optInt("index", 0);
        try {
            item.color = Color.parseColor(obj.optString("color", "#FFFFFF"));
        } catch (Exception e) {
            item.color = Color.WHITE;
        }
        item.size = (float) obj.optDouble("size", 16);
        item.width = obj.optInt("width", 24);
        item.height = obj.optInt("height", 24);
        return item;
    }

    private void parsePosition(JSONObject json, Position position) throws JSONException {
        if (json.has("left")) position.left = (float) json.getDouble("left");
        if (json.has("top")) position.top = (float) json.getDouble("top");
        if (json.has("right")) position.right = (float) json.getDouble("right");
        if (json.has("bottom")) position.bottom = (float) json.getDouble("bottom");
    }

    private void parseFloatArray(JSONObject obj, String key, float[] array) throws JSONException {
        if (!obj.has(key)) return;
        JSONArray jsonArray = obj.getJSONArray(key);
        for (int i = 0; i < Math.min(array.length, jsonArray.length()); i++) {
            array[i] = (float) jsonArray.getDouble(i);
        }
    }

    private void parseIntArray(JSONObject obj, String key, int[] array) throws JSONException {
        if (!obj.has(key)) return;
        JSONArray jsonArray = obj.getJSONArray(key);
        for (int i = 0; i < Math.min(array.length, jsonArray.length()); i++) {
            array[i] = jsonArray.getInt(i);
        }
    }
    // endregion

    // region --- 权限管理 ---
    /** 相机/定位是硬性权限；录音只影响视频是否带声音，单独判断。 */
    private boolean allPermissionsGranted() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean audioPermissionGranted() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 相机/定位没授权就请求；录音只在第一次没授权时请求，拒绝后不再反复打扰。 */
    private void requestPermissionsIfNeeded() {
        boolean needRequired = !allPermissionsGranted();
        boolean audioAsked = getSharedPreferences("camera", MODE_PRIVATE)
                .getBoolean("audio_permission_asked", false);
        boolean needAudio = !audioPermissionGranted() && !audioAsked;
        if (needRequired || needAudio) {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS) {
            getSharedPreferences("camera", MODE_PRIVATE).edit()
                    .putBoolean("audio_permission_asked", true).apply();
            if (allPermissionsGranted()) {
                // 权限回调可能发生在 onResume 之前/之后；延迟到当前事件处理完再启动，
                // 让 TextureView 有机会完成布局，避免首次授权后黑屏。
                if (previewView != null) {
                    previewView.postDelayed(this::startCameraIfReady, 200);
                } else {
                    startCameraIfReady();
                }
                startLocationUpdates();
                uiUpdateHandler.post(uiUpdateRunnable);
            } else {
                Toast.makeText(this, "需要授予相机和位置权限才能使用", Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }
    // endregion

    // region --- 外部数据处理 ---

    private void checkForAddressItem() {
        if (watermarkConfig == null) return;

        // 先重置再扫描：配置中移除地址项后（onResume重新解析），标志位能正确归零
        this.hasAddressItem = false;

        // 打卡排版不依赖 item 列表，但一定要地址
        if (watermarkConfig.punch) {
            this.hasAddressItem = true;
            return;
        }

        List<Section> sections = new ArrayList<>();
        if (watermarkConfig.header != null) sections.add(watermarkConfig.header);
        if (watermarkConfig.body != null) sections.add(watermarkConfig.body);
        if (watermarkConfig.foot != null) sections.add(watermarkConfig.foot);

        for (Section section : sections) {
            if (section.content != null) {
                for (WatermarkItem item : section.content.values()) {
                    if ("address".equals(item.type)) {
                        this.hasAddressItem = true;
                        return;
                    }
                }
            }
        }
    }

    /**
     * 把高德的错误码换成能画在照片上的文字。
     * 用户清掉 Key 之后，水印上原本会出现「Key未配置」，这不该出现在成片里。
     */
    private static boolean isGaodeError(String s) {
        return GaodeApi.ERROR_NO_KEY.equals(s) || GaodeApi.ERROR_INVALID_KEY.equals(s)
                || GaodeApi.ERROR_FETCH_FAILED.equals(s);
    }

    private String friendlyText(String raw) {
        if (raw == null) return "";
        if (isGaodeError(raw)) {
            if (!cachedAddress.isEmpty() && !isGaodeError(cachedAddress)
                    && !cachedAddress.contains("获取")) {
                return cachedAddress;
            }
            if (isLocationValid()) {
                return String.format(java.util.Locale.US, "%.5f, %.5f", lat, lon);
            }
            return "位置未获取";
        }
        return raw;
    }

    private void fetchAddressOnce() {
        // 手动填了位置就不必再请求逆地理：既省流量，也避免自动结果把自定义文字挤掉
        if (hasAddressItem && isActivityResumed && isLocationValid() && !isFetchingAddress
                && !CameraPrefs.hasCustomLocation(this)) {

            isFetchingAddress = true; 
            
            final double currentLon = lon;
            final double currentLat = lat;
            
            GaodeApi.getAddressFromGpsAsync(CameraActivity.this, currentLon, currentLat, new GaodeApi.AddressCallback() {
                
                @Override
                public void onAddressUpdated(String addressInfo, boolean success) {
                    isFetchingAddress = false;
                    // 没有 Key（或 Key 失效）时不要把 "Key未配置" 这种错误码画到照片上，
                    // 有定位就退化成经纬度，没定位就写"位置未获取"。
                    String shown = friendlyText(addressInfo);
                    currentAddress = shown;
                    PunchWatermark.setAddress(displayAddress());
                    // 只有"真地址"才写缓存：错误码映射出来的坐标/占位文案不算
                    if (shown != null && addressInfo != null && addressInfo.equals(shown)
                            && !shown.contains("获取") && !shown.contains("失败")) {
                        cachedAddress = shown;
                        getSharedPreferences(PREFS_LOC_CACHE, MODE_PRIVATE).edit()
                                .putString("address", cachedAddress).apply();
                    }
                    runOnUiThread(() -> {
                        updateDynamicItemsByType("address", displayAddress());
                    });
                }
            });
        }
    }

    private void checkForWeatherItem() {
        if (watermarkConfig == null) return;

        // 先重置再扫描：配置中移除天气项后（onResume重新解析），标志位能正确归零
        this.hasWeatherItem = false;
        this.weatherAdcode = null;

        List<Section> sections = new ArrayList<>();
        if (watermarkConfig.header != null) sections.add(watermarkConfig.header);
        if (watermarkConfig.body != null) sections.add(watermarkConfig.body);
        if (watermarkConfig.foot != null) sections.add(watermarkConfig.foot);

        for (Section section : sections) {
            if (section.content != null) {
                for (WatermarkItem item : section.content.values()) {
                    if ("weather".equals(item.type)) {
                        this.hasWeatherItem = true;
                        this.weatherAdcode = item.value;
                        return;
                    }
                }
            }
        }
    }

    private void loadInitialCaches() {
        if (hasWeatherItem) {
            // adcode为空（自动模式）时此处无法预加载：需先由GPS解析出adcode才能匹配持久化缓存，
            // 由后续轮询的自动流程统一处理（解析后比对缓存，一致且未过期则复用，否则拉取）
            GaodeApi.loadWeatherFromCache(this, weatherAdcode);
        }
        if (hasAddressItem) {
            GaodeApi.loadAddressFromCache(this);
        }
    }
    // endregion

    // region --- 工具方法和数据获取 ---
    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    /**
     * 水印渲染专用的密度基准：以预览宽度对应 360dp 设计宽度进行换算。
     * 不使用系统 DisplayMetrics.density，也不受系统 fontScale 影响，
     * 避免老年模式（字体/显示大小缩放）导致烧进照片的水印尺寸异常。
     */
    private float watermarkDensity() {
        int previewWidth = previewContainer != null ? previewContainer.getWidth() : 0;
        if (previewWidth <= 0) {
            previewWidth = getResources().getDisplayMetrics().widthPixels;
        }
        return previewWidth > 0 ? previewWidth / 360f : 3.0f;
    }

    /** 水印渲染专用 dp→px（含 watermarkConfig.scale），替代原 dp()。 */
    private int wmDp(float dp) {
        float scale = watermarkConfig != null ? watermarkConfig.scale : 1.0f;
        return Math.round(dp * scale * watermarkDensity());
    }

    /** 水印渲染专用 dp→px（不含 watermarkConfig.scale），替代原 dpToPx()。 */
    private int wmPx(float dp) {
        return Math.round(dp * watermarkDensity());
    }

    private List<WatermarkItem> getSortedContentItems(Map<String, WatermarkItem> content) {
        List<WatermarkItem> items = new ArrayList<>(content.values());
        Collections.sort(items, Comparator.comparingInt(o -> o.index));
        return items;
    }

    /**
     * [Refactored] 获取 item 的 *初始* 值
     */
    private String getContentValue(WatermarkItem item) {
        // [修改] 包含 input_auto_save
        if ("input".equals(item.type) || "input_auto_save".equals(item.type) || "string".equals(item.type)) {
            return item.value;
        }
        
        TypeHandler handler = typeHandlers.get(item.type);
        return handler != null ? handler.getValue(item) : item.value;
    }

    private String getCurrentAddressText() {
        String custom = CameraPrefs.customLocation(this);
        if (!custom.isEmpty()) return custom;
        if (!isLocationValid()) {
            return "获取地址中...";
        }
        return currentAddress;
    }

    /** 水印成片/预览真正用的位置文字：手动填写优先，其次自动解析，最后用上一次缓存。 */
    private String displayAddress() {
        String custom = CameraPrefs.customLocation(this);
        if (!custom.isEmpty()) return custom;
        String addr = currentAddress;
        if ((addr == null || addr.contains("获取"))
                && cachedAddress != null && !cachedAddress.isEmpty()) {
            addr = cachedAddress;
        }
        return addr;
    }

    private String getCurrentWeatherText() {
        // adcode为空时为自动模式：天气由GPS解析的adcode拉取，统一返回内存缓存
        // （初始为"获取中..."，失败时为错误提示），保证预览与拍照出图一致
        return GaodeApi.getCachedWeatherInfo();
    }

    private String getCurrentCoordText() {
        if (isLocationValid()) {
            return String.format(Locale.getDefault(), "%.6f, %.6f", lon, lat);
        }
        return "定位中...";
    }

    private String getCurrentRoadText() {
        if (isLocationValid()) {
            if (currentRoadMatch != null && !"暂无".equals(currentRoadMatch.roadName)) {
                String roadName = currentRoadMatch.roadName;
                String roadCountryId = currentRoadMatch.roadCountryId;
                if (roadCountryId != null && !roadCountryId.isEmpty()&&!"暂无".equals(roadCountryId)) {
                    return roadCountryId + "-" + roadName;
                }
                return roadName;
            }
            return "暂无道路信息";
        }
        return "暂无道路信息";
    }

    private String getCurrentPileText() {
        if (isLocationValid()) {
            if (currentRoadMatch != null) {
                return currentRoadMatch.formattedPile;
            }
            return "暂无桩号";
        }
        return "暂无桩号";
    }

    private void findRoadInfoInBackground(double lng, double lat) {
        if (isMatchingRoad) {
            return;
        }
        if (System.currentTimeMillis() - lastMatchRequestTime < MATCH_INTERVAL_MS) {
            return;
        }
        isMatchingRoad = true;
        lastMatchRequestTime = System.currentTimeMillis();

        new Thread(() -> {
            try {
                if (roadDatabaseHelper == null) return;
                String lastRoadPartId = currentRoadMatch != null ? currentRoadMatch.roadPartId : null;
                RoadDatabaseHelper.RoadLocationMatch match = roadDatabaseHelper.findNearestRoadLocation(lng, lat, lastRoadPartId);
                
                currentRoadMatch = match; 

                updateDynamicItemsByType("road", getCurrentRoadText());
                updateDynamicItemsByType("camera_pile", getCurrentPileText());
            } finally {
                isMatchingRoad = false;
            }
        }).start();
    }

    private String getCurrentTimeText() {
        return new SimpleDateFormat("yyyy-MM-dd E HH:mm:ss", Locale.getDefault()).format(new Date());
    }

    /** 启动时如果没有「所有文件访问权限」，直接拉起系统授权页 */
    private void ensureAllFilesAccess() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 30) return;
            if (android.os.Environment.isExternalStorageManager()) return;
            android.content.Intent it = new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(it);
            HotDev.appendDebug("已拉起所有文件访问授权页");
        } catch (Throwable t) {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Throwable t2) {
                HotDev.appendDebug("拉起授权页失败: " + t);
            }
        }
    }

    /** 首次运行（偏好为空）时，从存储卡 config.json 回填一次；之后只认 App 内部 */
    private void importConfigIfEmpty() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences(AppConfig.PREFS_NAME, MODE_PRIVATE);
            if (sp.contains(AppConfig.KEY_WATERMARK_CONFIG)) return;
            String s = HotDev.readConfigFile();
            if (s != null) {
                WatermarkConfigManager.getInstance(this).saveConfig(s);
                HotDev.appendDebug("首次回填配置成功");
            }
        } catch (Throwable t) {
            HotDev.appendDebug("首次回填失败: " + t);
        }
    }

    private void loadLocationCache() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences(PREFS_LOC_CACHE, MODE_PRIVATE);
            cachedLat = Double.longBitsToDouble(sp.getLong("lat_bits", 0));
            cachedLon = Double.longBitsToDouble(sp.getLong("lon_bits", 0));
            cachedAddress = sp.getString("address", "");
            cachedLocTime = sp.getLong("time", 0);
            if (isGaodeError(cachedAddress)) {
                // 旧版本把 "Key未配置" 也缓存进来了，读到时顺手清掉
                cachedAddress = "";
                sp.edit().remove("address").apply();
            }
            if (cachedLocTime > 0 && !cachedAddress.isEmpty()
                    && currentAddress.contains("获取")) {
                currentAddress = cachedAddress;
                PunchWatermark.setAddress(displayAddress());
            }
            Log.i(TAG, "定位缓存: " + cachedLat + "," + cachedLon + " " + cachedAddress);
        } catch (Throwable t) {
            Log.w(TAG, "读取定位缓存失败", t);
        }
    }

    private void saveLocationCache() {
        try {
            if (lat == 0 && lon == 0) return;
            cachedLat = lat;
            cachedLon = lon;
            cachedLocTime = locationTime;
            getSharedPreferences(PREFS_LOC_CACHE, MODE_PRIVATE).edit()
                    .putLong("lat_bits", Double.doubleToRawLongBits(lat))
                    .putLong("lon_bits", Double.doubleToRawLongBits(lon))
                    .putLong("time", locationTime)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private boolean isLocationValid() {
        return locationTime != 0 && (System.currentTimeMillis() - locationTime <= LOCATION_TIMEOUT_MS);
    }

    private Bitmap loadBitmap(String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            if (path.startsWith("file:///android_asset/")) {
                return BitmapFactory.decodeStream(getAssets().open(path.substring(22)));
            } else if (path.startsWith("content://")) {
                return BitmapFactory.decodeStream(getContentResolver().openInputStream(Uri.parse(path)));
            } else if (path.startsWith("file://")) {
                return BitmapFactory.decodeFile(Uri.parse(path).getPath());
            } else {
                return BitmapFactory.decodeFile(path);
            }
        } catch (Exception e) {
            Log.e(TAG, "加载图片失败: " + path, e);
            return null;
        }
    }


    private Bitmap createBitmapFromView(View view) {
        if (view == null || view.getWidth() == 0 || view.getHeight() == 0 || watermarkConfig == null) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        
        Path clipPath = new Path();
        float[] globalRadii = watermarkConfig.radius;
        float rTL = wmPx(globalRadii[0]);
        float rTR = wmPx(globalRadii[1]);
        float rBR = wmPx(globalRadii[2]);
        float rBL = wmPx(globalRadii[3]);
        float[] radii = {rTL, rTL, rTR, rTR, rBR, rBR, rBL, rBL};
        clipPath.addRoundRect(new RectF(0, 0, view.getWidth(), view.getHeight()), radii, Path.Direction.CW);
        canvas.clipPath(clipPath);
        
        view.draw(canvas);
        return bitmap;
    }

    /**
     * 把叠加层（水印/二维码）画到照片上。
     * 预览尺寸与密度都取自拍摄瞬间的快照（state），因此本方法不依赖当前 View 尺寸。
     */
    private Bitmap addOverlayToBitmap(Bitmap photo, Bitmap overlay, Position position, float scale, CapturedState state) {
        Bitmap result = photo.copy(Bitmap.Config.ARGB_8888, true);
        if (result != photo) {
            photo.recycle();
        }
        Canvas canvas = new Canvas(result);
        float resolutionScale = calculateOverlayScale(result.getWidth(), result.getHeight(), state.previewWidth, state.previewHeight);
        Bitmap scaledOverlay = overlay;
        if (Math.abs(resolutionScale - 1.0f) > 0.01) {
            scaledOverlay = Bitmap.createScaledBitmap(overlay,
                    (int) (overlay.getWidth() * resolutionScale),
                    (int) (overlay.getHeight() * resolutionScale), true);
        }
        float x = calculateOverlayX(result.getWidth(), scaledOverlay.getWidth(), position, resolutionScale, state.watermarkDensity);
        float y = calculateOverlayY(result.getHeight(), scaledOverlay.getHeight(), position, resolutionScale, state.watermarkDensity);
        canvas.drawBitmap(scaledOverlay, x, y, null);
        if (scaledOverlay != overlay) scaledOverlay.recycle();
        return result;
    }

    private float calculateOverlayScale(float photoWidth, float photoHeight, int previewWidth, int previewHeight) {
        if (previewWidth == 0 || previewHeight == 0) {
            return Math.min(photoWidth / 1080f, photoHeight / 1920f);
        }
        float photoLongerSide = Math.max(photoWidth, photoHeight);
        // 水印尺寸按“整屏长边”换算，而不是按当前取景框高度。
        // 相机 UI 增加顶栏/底部操作区后取景框变矮，若继续用取景框长边，
        // 同一张照片的水印会被额外放大；整屏长边保持与旧版一致。
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        float screenLongerSide = Math.max(metrics.widthPixels, metrics.heightPixels);
        float previewLongerSide = Math.max(Math.max(previewWidth, previewHeight), screenLongerSide);
        if (previewLongerSide > 0) {
            return photoLongerSide / previewLongerSide;
        } else {
            return 1.0f;
        }
    }

    private float calculateOverlayX(float photoWidth, float overlayWidth, Position pos, float scale, float density) {
        float margin = Math.round(10 * density);
        if (pos.left != null) return pos.left * scale + margin;
        if (pos.right != null) return photoWidth - overlayWidth - (pos.right * scale) - margin;
        return margin;
    }

    private float calculateOverlayY(float photoHeight, float overlayHeight, Position pos, float scale, float density) {
        float margin = Math.round(10 * density);
        if (pos.top != null) return pos.top * scale + margin;
        if (pos.bottom != null) return photoHeight - overlayHeight - (pos.bottom * scale) - margin;
        return margin;
    }

    private void setCaptureButtonEnabled(boolean enabled) {
        captureButton.setEnabled(enabled);
        captureButton.setAlpha(enabled ? 1.0f : 0.5f);
    }
    // endregion

    // region --- 内部类和接口 ---
    public static class ClippingFrameLayout extends FrameLayout {
        private Path clipPath;
        private float[] cornerRadii;
        private final RectF rectF = new RectF();

        public ClippingFrameLayout(@NonNull Context context) { super(context); init(); }
        public ClippingFrameLayout(@NonNull Context context, @Nullable AttributeSet attrs) { super(context, attrs); init(); }
        public ClippingFrameLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) { super(context, attrs, defStyleAttr); init(); }

        private void init() {
            clipPath = new Path();
            setWillNotDraw(false);
        }

        public void setCornerRadiiPx(float[] radii) {
            this.cornerRadii = radii;
            updateClipPath();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rectF.set(0, 0, w, h);
            updateClipPath();
        }

        private void updateClipPath() {
            if (cornerRadii != null && rectF.width() > 0 && rectF.height() > 0) {
                clipPath.reset();
                clipPath.addRoundRect(rectF, cornerRadii, Path.Direction.CW);
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            canvas.save();
            if (cornerRadii != null && !clipPath.isEmpty()) {
                canvas.clipPath(clipPath);
            }
            super.dispatchDraw(canvas);
            canvas.restore();
        }
    }

    /**
     * 一次快门的「拍摄瞬间状态」：水印位图 + GPS + 相关配置 + 预览尺寸/密度。
     * 照片处理时只读这份快照，避免处理期间时间/位置/配置/尺寸变化带来不一致。
     */
    private static class CapturedState {
        Bitmap watermarkOverlay = null;
        long captureTimeMs = 0;
        boolean gpsValid = false;
        double lat = 0, lon = 0, alt = 0;
        boolean showWatermark = false;
        boolean showQrCode = false;
        String address = null;
        WatermarkConfig watermarkConfig = null;
        QrCodeConfig qrCodeConfig = null;
        int previewWidth = 0;
        int previewHeight = 0;
        boolean frontCamera = false;
        float watermarkDensity = 3.0f;
    }

    private static class CameraConfig {
        String proportion = "16:9";
        boolean sync_album = false;
        boolean shutter_sound = true;
        boolean save_original = false;
    }

    private static class WatermarkConfig {
        boolean enable = false;
        boolean punch = false;
        int style = 1;
        String logo = null;
        String title = "", content = "", dept = "";
        String chip = "打卡";
        String footer = "";
        float scale = 1.0f;
        float[] radius = {8, 8, 8, 8};
        Position position = new Position();
        Section header, body, foot;
    }

    private static class QrCodeConfig {
        boolean enable = false;
        float scale = 1.0f;
        Position position = new Position();
        float[] radius = {4, 4, 4, 4};
        float[] padding = {4, 4, 4, 4};
    }

    private static class Position {
        Float left, top, right, bottom;
    }

    private static class Section {
        boolean display = true;
        int[] background = {0, 0, 0, 0};
        WatermarkItem icon, title;
        Map<String, WatermarkItem> content = new HashMap<>();
        int[] internalPadding = {0, 0, 0, 0};
    }

    private static class WatermarkItem {
        String id;
        boolean display = true; 
        String name = "", type = "string", value = "", position = "left";
        boolean nameDisplay = false;
        int index = 0, color = Color.WHITE, width = 24, height = 24;
        float size = 16;
    }

    private interface TypeHandler {
        String getValue(WatermarkItem item);
    }
    // endregion
}
