package com.filecamera.apk;

import android.app.Application;
import android.util.Log;

/**
 * 应用入口：把「配置根目录」和「默认配置」的初始化提前到进程启动，
 * 避免各 Activity 各自初始化造成顺序不一致。
 */
public class CameraApp extends Application {

    private static final String TAG = "CameraApp";

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            StoragePaths.init(this);
        } catch (Throwable t) {
            Log.e(TAG, "存储根目录初始化失败", t);
        }
        try {
            AppConfig.ensureDefaults(this);
        } catch (Throwable t) {
            Log.e(TAG, "默认配置初始化失败", t);
        }
    }
}
