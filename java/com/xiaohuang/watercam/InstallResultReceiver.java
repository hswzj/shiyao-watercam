package com.xiaohuang.watercam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 接收 PackageInstaller 会话回执：
 * - STATUS_PENDING_USER_ACTION：拉起系统安装确认页
 * - STATUS_SUCCESS / 其它失败码：提示用户
 */
public class InstallResultReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        UpdateInstaller.handleResult(context.getApplicationContext(), intent);
    }
}
