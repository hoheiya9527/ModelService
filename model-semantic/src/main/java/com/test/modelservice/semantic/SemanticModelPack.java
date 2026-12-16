package com.test.modelservice.semantic;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.util.Log;

import com.test.modelservice.api.SemanticContracts;

/**
 * Reads semantic model assets from the separately installed model-pack APK.
 *
 * <p>The engine keeps its own {@code filesDir}, {@code packageManager} and native library
 * directory; only asset reads are redirected to the pack.</p>
 */
public final class SemanticModelPack {
    private static final String TAG = "SemanticModelPack";

    private SemanticModelPack() {
    }

    public static boolean isInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo(SemanticContracts.PKG_SEMANTIC_PACK, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Returns a context whose assets come from the model pack, or null when unavailable. */
    public static Context assetsContext(Context context) {
        Context app = context.getApplicationContext();
        if (!isInstalled(app)) {
            Log.w(TAG, ">> semantic model pack not installed: " + SemanticContracts.PKG_SEMANTIC_PACK);
            return null;
        }
        final Context pack;
        try {
            pack = app.createPackageContext(
                    SemanticContracts.PKG_SEMANTIC_PACK, Context.CONTEXT_IGNORE_SECURITY);
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(TAG, ">> cannot create context for " + SemanticContracts.PKG_SEMANTIC_PACK, e);
            return null;
        }
        return new ContextWrapper(app) {
            @Override
            public AssetManager getAssets() {
                return pack.getAssets();
            }

            @Override
            public Context getApplicationContext() {
                return this;
            }
        };
    }
}
