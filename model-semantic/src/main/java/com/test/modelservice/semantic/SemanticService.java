package com.test.modelservice.semantic;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import com.test.modelservice.api.ISemanticCallback;
import com.test.modelservice.api.ISemanticService;
import com.test.modelservice.api.SemanticStatus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import com.urovo.semantic.CustomIntent;
import com.urovo.semantic.SemanticEngine;
import com.urovo.semantic.SemanticResult;
import com.urovo.semantic.ValidationResult;

/**
 * Engine-hosted semantic service.
 *
 * <p>Owns the English intent/slots model (semantic-engine, QNN HTP) and the Chinese bge
 * sentence embedder (ONNX). Both models are read from the separately installed
 * {@code com.test.models.semantic} APK; this APK only carries the runtimes.</p>
 */
public class SemanticService extends Service {
    private static final String TAG = "SemanticService";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Object engineLock = new Object();
    private final Object embedderLock = new Object();

    private volatile SemanticEngine engine;
    private volatile OnnxTextEmbedder embedder;
    private volatile int status = SemanticStatus.NO_MODEL;
    private volatile boolean destroyed;

    private final ISemanticService.Stub binder = new ISemanticService.Stub() {
        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public String getModelName() {
            try {
                return SemanticEngine.Companion.getModelName();
            } catch (Throwable error) {
                return "";
            }
        }

        @Override
        public boolean isModelPackInstalled() {
            return SemanticModelPack.isInstalled(SemanticService.this);
        }

        @Override
        public void prepare(ISemanticCallback callback) {
            execute(() -> prepareInternal(callback));
        }

        @Override
        public String route(String text) {
            return routeInternal(text);
        }

        @Override
        public String validate(String intent, String slotsJson) {
            return validateInternal(intent, slotsJson);
        }

        @Override
        public boolean registerCustomIntents(String intentsJson) {
            return registerCustomIntentsInternal(intentsJson);
        }

        @Override
        public void refreshInstalledApps() {
            SemanticEngine current = engine;
            if (current == null) {
                return;
            }
            try {
                current.refreshInstalledApps();
            } catch (Throwable error) {
                Log.w(TAG, ">> refreshInstalledApps failed", error);
            }
        }

        @Override
        public void resetConversation() {
            SemanticEngine current = engine;
            if (current == null) {
                return;
            }
            try {
                current.resetConversation();
            } catch (Throwable error) {
                Log.w(TAG, ">> resetConversation failed", error);
            }
        }

        @Override
        public float[] embed(String text) {
            return embedInternal(text);
        }

        @Override
        public void release() {
            releaseEngine();
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        releaseEngine();
        executor.shutdownNow();
        super.onDestroy();
    }

    private void execute(Runnable work) {
        if (destroyed) {
            return;
        }
        try {
            executor.execute(work);
        } catch (RejectedExecutionException error) {
            Log.w(TAG, ">> executor rejected work", error);
        }
    }

    private void prepareInternal(ISemanticCallback callback) {
        if (destroyed) {
            return;
        }
        if (!SemanticModelPack.isInstalled(this)) {
            status = SemanticStatus.NO_MODEL;
            notifyError(callback, SemanticStatus.ERR_NO_MODEL,
                    "Semantic model pack not installed: "
                            + com.test.modelservice.api.SemanticContracts.PKG_SEMANTIC_PACK);
            return;
        }
        SemanticEngine current = ensureEngine();
        if (current == null) {
            status = SemanticStatus.ERROR;
            notifyError(callback, SemanticStatus.ERR_ENGINE,
                    "Semantic engine failed to load");
            return;
        }
        status = SemanticStatus.READY;
        String modelName = "";
        try {
            modelName = SemanticEngine.Companion.getModelName();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, ">> ready model=" + modelName);
        if (callback != null) {
            try {
                callback.onReady(modelName);
            } catch (RemoteException error) {
                Log.w(TAG, ">> callback died", error);
            }
        }
    }

    private SemanticEngine ensureEngine() {
        SemanticEngine current = engine;
        if (current != null) {
            return current;
        }
        synchronized (engineLock) {
            if (engine != null) {
                return engine;
            }
            Context modelContext = SemanticModelPack.assetsContext(this);
            if (modelContext == null) {
                return null;
            }
            long startedAt = System.currentTimeMillis();
            try {
                String adspPath = HtpEnvironment.prepare(this);
                Log.i(TAG, ">> engine ctor begin adspPath=" + adspPath);
                SemanticEngine created = new SemanticEngine(modelContext);
                engine = created;
                Log.i(TAG, ">> engine ctor ok model="
                        + SemanticEngine.Companion.getModelName()
                        + " elapsedMs=" + (System.currentTimeMillis() - startedAt));
                return created;
            } catch (Throwable error) {
                Log.e(TAG, ">> engine ctor failed after "
                        + (System.currentTimeMillis() - startedAt) + "ms", error);
                return null;
            }
        }
    }

    private String routeInternal(String text) {
        SemanticEngine current = ensureEngine();
        if (current == null) {
            return null;
        }
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            synchronized (engineLock) {
                SemanticResult result = current.route(text);
                return result == null ? null : result.toJson();
            }
        } catch (Throwable error) {
            Log.e(TAG, ">> route failed for '" + text + "'", error);
            return null;
        }
    }

    private String validateInternal(String intent, String slotsJson) {
        SemanticEngine current = engine;
        if (current == null) {
            return null;
        }
        try {
            Map<String, String> slots = parseSlots(slotsJson);
            ValidationResult result = current.validate(intent, slots);
            JSONObject output = new JSONObject();
            output.put("valid", result.getValid());
            output.put("reasonCode",
                    result.getReasonCode() == null ? JSONObject.NULL : result.getReasonCode());
            return output.toString();
        } catch (Throwable error) {
            Log.w(TAG, ">> validate failed intent=" + intent, error);
            return null;
        }
    }

    private boolean registerCustomIntentsInternal(String intentsJson) {
        SemanticEngine current = engine;
        if (current == null) {
            return false;
        }
        try {
            JSONArray array = new JSONArray(intentsJson == null ? "[]" : intentsJson);
            List<CustomIntent> intents = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.optString("id", "");
                if (id.isEmpty()) {
                    continue;
                }
                String description = item.isNull("description")
                        ? "" : item.optString("description", "");
                List<String> phrases = new ArrayList<>();
                JSONArray phraseArray = item.optJSONArray("phrases");
                if (phraseArray != null) {
                    for (int j = 0; j < phraseArray.length(); j++) {
                        String phrase = phraseArray.optString(j, "");
                        if (!phrase.isEmpty()) {
                            phrases.add(phrase);
                        }
                    }
                }
                if (phrases.isEmpty()) {
                    continue;
                }
                intents.add(new CustomIntent(id, description, phrases));
            }
            current.registerCustomIntents(intents);
            Log.i(TAG, ">> registered " + intents.size() + " custom intents");
            return true;
        } catch (Throwable error) {
            Log.w(TAG, ">> registerCustomIntents failed", error);
            return false;
        }
    }

    private float[] embedInternal(String text) {
        OnnxTextEmbedder current = ensureEmbedder();
        if (current == null || text == null || text.isEmpty()) {
            return null;
        }
        return current.embed(text);
    }

    private OnnxTextEmbedder ensureEmbedder() {
        OnnxTextEmbedder current = embedder;
        if (current != null) {
            return current;
        }
        synchronized (embedderLock) {
            if (embedder != null) {
                return embedder;
            }
            long startedAt = System.currentTimeMillis();
            OnnxTextEmbedder created = OnnxTextEmbedder.create(this);
            if (created == null) {
                Log.w(TAG, ">> embedder unavailable");
                return null;
            }
            created.warmup();
            embedder = created;
            Log.i(TAG, ">> embedder ready elapsedMs="
                    + (System.currentTimeMillis() - startedAt));
            return created;
        }
    }

    private void releaseEngine() {
        synchronized (embedderLock) {
            if (embedder != null) {
                embedder.close();
                embedder = null;
            }
        }
        synchronized (engineLock) {
            engine = null;
        }
        status = SemanticStatus.NO_MODEL;
    }

    private static Map<String, String> parseSlots(String slotsJson) throws Exception {
        Map<String, String> slots = new HashMap<>();
        JSONObject object = new JSONObject(
                slotsJson == null || slotsJson.isEmpty() ? "{}" : slotsJson);
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            slots.put(key, object.isNull(key) ? "" : object.optString(key, ""));
        }
        return slots;
    }

    private static void notifyError(ISemanticCallback callback, int code, String message) {
        Log.w(TAG, ">> error code=" + code + " message=" + message);
        if (callback == null) {
            return;
        }
        try {
            callback.onError(code, message);
        } catch (RemoteException ignored) {
        }
    }
}
