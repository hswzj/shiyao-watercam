package com.xiaohuang.watercam;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 仅用于把应用私有目录里的更新包安全授权给系统安装器，
 * 固定只暴露 /update.apk，不接受任意路径。
 */
public class UpdateFileProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri == null || !"/update.apk".equals(uri.getPath()) || getContext() == null) {
            throw new FileNotFoundException("unsupported uri");
        }
        File dir = getContext().getExternalFilesDir("update");
        if (dir == null) throw new FileNotFoundException("no update dir");
        File apk = new File(dir, "update.apk");
        if (!apk.isFile()) throw new FileNotFoundException("apk not found");
        return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
