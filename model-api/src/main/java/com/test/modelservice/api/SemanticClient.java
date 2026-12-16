package com.test.modelservice.api;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thin client for the engine-hosted semantic service.
 *
 * <p>The English intent model and the bge sentence embedder live in the separate
 * {@code com.test.models.semantic} APK and run inside the engine process. Callers only
 * depend on this contract, so model updates do not require rebuilding the caller APK.</p>
 */
public class SemanticClient {
    private static final String TAG = "SemanticClient";
    private static final long BIND_TIMEOUT_MS = 5_000L;
    private static final long PREPARE_TIMEOUT_MS = 30_000L;

    public interface Listener {
        default void onConnected() {
        }

        default void onDisconnected() {
        }

        default void onReady(String modelName) {
        }

        default void onError(int code, String message) {
        }
    }

    private final Context appContext;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Object connectionLock = new Object();
    private final Object prepareLock = new Object();

    private volatile ISemanticService service;
    private volatile boolean bound;
    private volatile boolean binding;
    private volatile boolean prepared;
    private volatile String modelName = "";
    private volatile String lastError = "";

    private final IBinder.DeathRecipient deathRecipient = () -> {
        synchronized (connectionLock) {
            service = null;
            bound = false;
            binding = false;
            prepared = false;
            connectionLock.notifyAll();
        }
        for (Listener listener : listeners) {
            listener.onDisconnected();
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            ISemanticService remote = ISemanticService.Stub.asInterface(binder);
            try {
                binder.linkToDeath(deathRecipient, 0);
            } catch (RemoteException e) {
                synchronized (connectionLock) {
                    binding = false;
                    connectionLock.notifyAll();
                }
                notifyError(SemanticStatus.ERR_ENGINE, "Semantic service died during bind");
                return;
            }
            synchronized (connectionLock) {
                service = remote;
                bound = true;
                binding = false;
                connectionLock.notifyAll();
            }
            for (Listener listener : listeners) {
                listener.onConnected();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (connectionLock) {
                service = null;
                bound = false;
                binding = false;
                prepared = false;
                connectionLock.notifyAll();
            }
            for (Listener listener : listeners) {
                listener.onDisconnected();
            }
        }
    };

    public SemanticClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void addListener(Listener listener) {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean isBound() {
        return bound && service != null;
    }

    public boolean isPrepared() {
        return prepared;
    }

    public String getLastError() {
        return lastError;
    }

    public String getModelName() {
        ISemanticService remote = service;
        if (remote != null) {
            try {
                String name = remote.getModelName();
                if (name != null && !name.isEmpty()) {
                    modelName = name;
                }
            } catch (RemoteException ignored) {
            }
        }
        return modelName;
    }

    public int getStatus() {
        ISemanticService remote = service;
        if (remote == null) {
            return SemanticStatus.ERROR;
        }
        try {
            return remote.getStatus();
        } catch (RemoteException e) {
            return SemanticStatus.ERROR;
        }
    }

    /** Local package check; does not require a live service connection. */
    public boolean isModelPackInstalled() {
        ISemanticService remote = service;
        if (remote != null) {
            try {
                return remote.isModelPackInstalled();
            } catch (RemoteException ignored) {
            }
        }
        try {
            appContext.getPackageManager().getPackageInfo(SemanticContracts.PKG_SEMANTIC_PACK, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public boolean bindBlocking() {
        return bindBlocking(BIND_TIMEOUT_MS);
    }

    public boolean bindBlocking(long timeoutMs) {
        if (bound && service != null) {
            return true;
        }
        boolean needBind;
        synchronized (connectionLock) {
            needBind = !binding && !(bound && service != null);
            if (needBind) {
                binding = true;
            }
        }
        if (needBind) {
            Intent intent = new Intent(SemanticContracts.ACTION_BIND_SEMANTIC);
            intent.setComponent(new ComponentName(
                    SemanticContracts.PKG_ENGINE, SemanticContracts.SEMANTIC_SERVICE));
            boolean started;
            try {
                started = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE);
            } catch (SecurityException e) {
                synchronized (connectionLock) {
                    binding = false;
                }
                lastError = "Semantic service not accessible: " + e.getMessage();
                notifyError(SemanticStatus.ERR_ENGINE, lastError);
                return false;
            }
            if (!started) {
                synchronized (connectionLock) {
                    binding = false;
                }
                lastError = "Semantic service unavailable";
                notifyError(SemanticStatus.ERR_ENGINE, lastError);
                return false;
            }
        }
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        synchronized (connectionLock) {
            while (!bound || service == null) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0L) {
                    lastError = "Semantic service bind timeout";
                    return false;
                }
                try {
                    connectionLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    lastError = "Semantic service bind interrupted";
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Binds and waits until the engine finishes loading. Safe to call repeatedly; only the
     * first call pays the model load time.
     */
    public boolean prepareBlocking() {
        return prepareBlocking(PREPARE_TIMEOUT_MS);
    }

    public boolean prepareBlocking(long timeoutMs) {
        if (prepared) {
            return true;
        }
        synchronized (prepareLock) {
            if (prepared) {
                return true;
            }
            if (!bindBlocking(BIND_TIMEOUT_MS)) {
                return false;
            }
            ISemanticService remote = service;
            if (remote == null) {
                lastError = "Semantic service not connected";
                return false;
            }
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            ISemanticCallback callback = new ISemanticCallback.Stub() {
                @Override
                public void onReady(String loadedModelName) {
                    modelName = loadedModelName == null ? "" : loadedModelName;
                    prepared = true;
                    latch.countDown();
                }

                @Override
                public void onError(int code, String message) {
                    error.set(code + ":" + (message == null ? "" : message));
                    latch.countDown();
                }
            };
            try {
                remote.prepare(callback);
            } catch (RemoteException e) {
                lastError = "Semantic prepare failed: " + e.getMessage();
                return false;
            }
            try {
                if (!latch.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS)) {
                    lastError = "Semantic prepare timeout";
                    return false;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                lastError = "Semantic prepare interrupted";
                return false;
            }
            String failure = error.get();
            if (failure != null) {
                lastError = failure;
                notifyError(SemanticStatus.ERR_ENGINE, failure);
                return false;
            }
            for (Listener listener : listeners) {
                listener.onReady(modelName);
            }
            return prepared;
        }
    }

    /** Returns the engine result as JSON, or null when the engine is unavailable. */
    public String route(String text) {
        if (!prepareBlocking()) {
            return null;
        }
        ISemanticService remote = service;
        if (remote == null) {
            return null;
        }
        try {
            return remote.route(text);
        } catch (RemoteException e) {
            lastError = "Semantic route failed: " + e.getMessage();
            resetConnection();
            return null;
        }
    }

    /** Returns {"valid":boolean,"reasonCode":String|null}, or null on failure. */
    public String validate(String intent, String slotsJson) {
        if (!prepareBlocking()) {
            return null;
        }
        ISemanticService remote = service;
        if (remote == null) {
            return null;
        }
        try {
            return remote.validate(intent, slotsJson == null ? "{}" : slotsJson);
        } catch (RemoteException e) {
            lastError = "Semantic validate failed: " + e.getMessage();
            return null;
        }
    }

    public boolean registerCustomIntents(String intentsJson) {
        if (!prepareBlocking()) {
            return false;
        }
        ISemanticService remote = service;
        if (remote == null) {
            return false;
        }
        try {
            return remote.registerCustomIntents(intentsJson == null ? "[]" : intentsJson);
        } catch (RemoteException e) {
            lastError = "Semantic registerCustomIntents failed: " + e.getMessage();
            return false;
        }
    }

    public void refreshInstalledApps() {
        if (!prepareBlocking()) {
            return;
        }
        ISemanticService remote = service;
        if (remote == null) {
            return;
        }
        try {
            remote.refreshInstalledApps();
        } catch (RemoteException e) {
            lastError = "Semantic refreshInstalledApps failed: " + e.getMessage();
        }
    }

    public void resetConversation() {
        ISemanticService remote = service;
        if (remote == null) {
            return;
        }
        try {
            remote.resetConversation();
        } catch (RemoteException e) {
            lastError = "Semantic resetConversation failed: " + e.getMessage();
        }
    }

    /** bge sentence vector, or null when the embedder is unavailable. */
    public float[] embed(String text) {
        if (!bindBlocking(BIND_TIMEOUT_MS)) {
            return null;
        }
        ISemanticService remote = service;
        if (remote == null) {
            return null;
        }
        try {
            return remote.embed(text);
        } catch (RemoteException e) {
            lastError = "Semantic embed failed: " + e.getMessage();
            return null;
        }
    }

    public void release() {
        resetConnection();
    }

    private void resetConnection() {
        synchronized (connectionLock) {
            if (service != null) {
                try {
                    service.asBinder().unlinkToDeath(deathRecipient, 0);
                } catch (Exception ignored) {
                }
            }
            if (bound) {
                try {
                    appContext.unbindService(connection);
                } catch (IllegalArgumentException ignored) {
                }
            }
            service = null;
            bound = false;
            binding = false;
            prepared = false;
            connectionLock.notifyAll();
        }
    }

    private void notifyError(int code, String message) {
        Log.w(TAG, ">> error code=" + code + " message=" + message);
        for (Listener listener : listeners) {
            listener.onError(code, message);
        }
    }
}
