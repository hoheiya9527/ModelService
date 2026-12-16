package com.test.modelservice;

import android.app.Application;
import android.util.Log;

public class ModelServiceApp extends Application {
    private static final String TAG = "ModelService";

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, ">> app start");
    }
}
