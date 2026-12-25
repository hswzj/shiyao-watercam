package com.xiaohuang.watercam;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 用 PackageInstaller 会话安装更新包：
 * 不再把 content:// 交给各家 ROM 的安装器（vivo 等会误判/解析失败），
 * 由系统安装会话直接读取应用私有目录里的 APK，最终仍弹系统确认页由用户点安装。
 */
public final class UpdateInstaller {

    public static final String ACTION_INSTALL_RESULT = "com.xiaohuang.watercam.action.INSTALL_RESULT";

    public interface Listener {
        void onInstallMessage(String message, boolean success);
    }

    private static volatile Listener listener;

    private UpdateInstaller() {
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    /** Android 8+ 需要「允许安装未知应用」权限 */
    public static boolean canInstall(Context context) {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return context.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return false;
        }
    }

    public static void openInstallPermissionSettings(Activity activity) {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable ignored) {
            // 个别 ROM 无该设置页，用户可到系统设置手动授权
        }
    }

    /** 后台线程调用：把 APK 写入系统安装会话并提交，系统随后弹出确认页 */
    public static void install(final Context context, final File apk) {
        final Context app = context.getApplicationContext();
        if (apk == null || !apk.isFile() || apk.length() <= 0) {
            notifyListener("安装包不存在，请重新下载", false);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                InputStream in = null;
                OutputStream out = null;
                try {
                    PackageInstaller installer = app.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                            PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(app.getPackageName());
                    params.setSize(apk.length());
                    int sessionId = installer.createSession(params);
                    PackageInstaller.Session session = installer.openSession(sessionId);
                    try {
                        in = new FileInputStream(apk);
                        out = session.openWrite("base.apk", 0, apk.length());
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        session.fsync(out);
                    } finally {
                        closeQuietly(out);
                        closeQuietly(in);
                    }
                    Intent result = new Intent(app, InstallResultReceiver.class);
                    result.setAction(ACTION_INSTALL_RESULT);
                    PendingIntent pending = PendingIntent.getBroadcast(app, sessionId, result,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    session.commit(pending.getIntentSender());
                    session.close();
                } catch (Throwable t) {
                    notifyListener("无法发起安装：" + shortError(t), false);
                }
            }
        }, "watercam-install").start();
    }

    /** 由 InstallResultReceiver 转交 PackageInstaller 会话回执 */
    static void handleResult(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Throwable t) {
                    notifyListener("无法打开安装确认页", false);
                }
            }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            notifyListener("安装完成，应用将升级到新版本", true);
        } else {
            String detail = message == null || message.isEmpty() ? "错误码 " + status : message;
            notifyListener("安装失败：" + detail, false);
        }
    }

    private static void notifyListener(final String message, final boolean success) {
        final Listener l = listener;
        if (l == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                l.onInstallMessage(message, success);
            }
        });
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String shortError(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isEmpty()) return t.getClass().getSimpleName();
        return m.length() > 80 ? m.substring(0, 80) : m;
    }
}
