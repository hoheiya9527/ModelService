package com.test.modelservice.semantic;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Prepares the ADSP/HTP library search path before the QNN engine loads.
 *
 * <p>The HTP skel library (for example {@code libQnnHtpV73Skel.so}) is opened by FastRPC
 * through {@code ADSP_LIBRARY_PATH}, which cannot point inside a zip. This class makes sure a
 * real directory holds the QNN libraries and exports the environment variables.</p>
 */
final class HtpEnvironment {
    private static final String TAG = "HtpEnvironment";
    private static final String SKEL_LIBRARY = "libQnnHtpV73Skel.so";
    private static final String NATIVE_PREFIX = "lib/arm64-v8a/";

    private HtpEnvironment() {
    }

    static String prepare(Context context) {
        File stagedDir = new File(context.getFilesDir(), "htp_libs");
        if (!stagedDir.exists() && !stagedDir.mkdirs()) {
            Log.w(TAG, ">> cannot create " + stagedDir);
        }
        String nativeDirPath = context.getApplicationInfo().nativeLibraryDir;
        File nativeDir = nativeDirPath == null || nativeDirPath.isEmpty()
                ? null
                : new File(nativeDirPath);

        File sourceDir;
        if (nativeDir != null && new File(nativeDir, SKEL_LIBRARY).isFile()) {
            sourceDir = nativeDir;
        } else if (nativeDir != null && containsQnnLibrary(nativeDir)) {
            sourceDir = nativeDir;
        } else {
            stageQnnLibsFromApk(context, stagedDir);
            sourceDir = stagedDir;
        }
        if (!new File(sourceDir, SKEL_LIBRARY).isFile()) {
            stageQnnLibsFromApk(context, stagedDir);
        }

        File adspDir;
        if (new File(sourceDir, SKEL_LIBRARY).isFile()) {
            adspDir = sourceDir;
        } else if (new File(stagedDir, SKEL_LIBRARY).isFile()) {
            adspDir = stagedDir;
        } else {
            adspDir = sourceDir;
        }

        String path = adspDir.getAbsolutePath();
        try {
            Os.setenv("ADSP_LIBRARY_PATH", path, true);
            Os.setenv("CDSP_LIBRARY_PATH", path, true);
            Os.setenv("DSP_LIBRARY_PATH", path, true);
        } catch (Throwable error) {
            Log.w(TAG, ">> setenv failed", error);
        }
        logEnvironment(path);
        return path;
    }

    private static boolean containsQnnLibrary(File directory) {
        File[] files = directory.listFiles();
        if (files == null) {
            return false;
        }
        for (File file : files) {
            if (file.isFile() && file.getName().startsWith("libQnn")) {
                return true;
            }
        }
        return false;
    }

    private static void stageQnnLibsFromApk(Context context, File destDir) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            return;
        }
        String apk = context.getApplicationInfo().sourceDir;
        if (apk == null) {
            return;
        }
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith(NATIVE_PREFIX)) {
                    continue;
                }
                String baseName = entry.getName().substring(NATIVE_PREFIX.length());
                if (!baseName.startsWith("libQnn") && !"libasr_native.so".equals(baseName)) {
                    continue;
                }
                File target = new File(destDir, baseName);
                if (target.exists() && target.length() == entry.getSize()) {
                    continue;
                }
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = new java.io.FileOutputStream(target)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                }
                Log.i(TAG, ">> staged " + target.getName() + " -> " + target.getAbsolutePath()
                        + " (" + target.length() + ")");
            }
        } catch (Throwable error) {
            Log.w(TAG, ">> stageQnnLibsFromApk failed apk=" + apk, error);
        }
    }

    private static void logEnvironment(String path) {
        StringBuilder builder = new StringBuilder();
        builder.append("—— HTP/QNN env ——")
                .append("\nmodel=").append(Build.MODEL)
                .append(" device=").append(Build.DEVICE)
                .append(" hardware=").append(Build.HARDWARE)
                .append(" sdk=").append(Build.VERSION.SDK_INT)
                .append("\nabis=").append(String.join(",", Build.SUPPORTED_ABIS))
                .append("\nADSP_LIBRARY_PATH=").append(System.getenv("ADSP_LIBRARY_PATH"))
                .append("\nDSP_LIBRARY_PATH=").append(System.getenv("DSP_LIBRARY_PATH"))
                .append("\npath=").append(path);
        File[] files = new File(path).listFiles();
        if (files != null) {
            builder.append("\nlibs=");
            for (File file : files) {
                if (file.isFile() && (file.getName().startsWith("libQnn")
                        || "libasr_native.so".equals(file.getName()))) {
                    builder.append(file.getName()).append('(').append(file.length()).append(") ");
                }
            }
        }
        Log.i(TAG, builder.toString());
    }
}
