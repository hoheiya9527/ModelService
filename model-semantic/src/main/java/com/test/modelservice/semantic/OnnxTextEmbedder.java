package com.test.modelservice.semantic;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * bge-small-zh-v1.5 sentence embeddings.
 *
 * <p>Fixed 32-token input, CLS hidden state, L2-normalized (the pooling BGE recommends).
 * The model is copied out of the model pack once so sessions can mmap a real file.</p>
 */
final class OnnxTextEmbedder implements AutoCloseable {
    private static final String TAG = "OnnxTextEmbedder";
    private static final String MODEL_ASSET = "voice/semantic/bge-small-zh-v1.5-int8.onnx";
    private static final String VOCAB_ASSET = "voice/semantic/vocab.txt";
    private static final String MODEL_DIR = "voice_semantic";
    private static final String MODEL_FILE = "bge-small-zh-v1.5-int8.onnx";

    private final OrtEnvironment environment;
    private final OrtSession session;
    private final BertWordPieceTokenizer tokenizer;
    private final boolean hasTokenTypeIds;

    private OnnxTextEmbedder(
            OrtEnvironment environment,
            OrtSession session,
            BertWordPieceTokenizer tokenizer) {
        this.environment = environment;
        this.session = session;
        this.tokenizer = tokenizer;
        this.hasTokenTypeIds = session.getInputNames().contains("token_type_ids");
    }

    static OnnxTextEmbedder create(Context context) {
        Context modelContext = SemanticModelPack.assetsContext(context);
        if (modelContext == null) {
            return null;
        }
        try {
            BertWordPieceTokenizer tokenizer =
                    BertWordPieceTokenizer.fromAssets(modelContext, VOCAB_ASSET);
            File modelFile = ensureModelFile(modelContext);
            // The APK ships libonnxruntime.so via :voice-kws (ONNX Runtime 1.27.0); load it
            // before the Java bridge so symbol resolution never depends on load order.
            try {
                System.loadLibrary("onnxruntime");
            } catch (Throwable error) {
                Log.w(TAG, ">> preload libonnxruntime failed", error);
            }
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            try {
                options.setIntraOpNumThreads(2);
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                OrtSession session =
                        environment.createSession(modelFile.getAbsolutePath(), options);
                return new OnnxTextEmbedder(environment, session, tokenizer);
            } finally {
                options.close();
            }
        } catch (Throwable error) {
            Log.e(TAG, ">> create failed", error);
            return null;
        }
    }

    synchronized float[] embed(String text) {
        try {
            BertWordPieceTokenizer.TokenizedInput input = tokenizer.encode(text);
            long[] shape = new long[]{1L, input.ids.length};
            try (OnnxTensor ids = OnnxTensor.createTensor(
                    environment, LongBuffer.wrap(input.ids), shape);
                 OnnxTensor mask = OnnxTensor.createTensor(
                         environment, LongBuffer.wrap(input.attentionMask), shape)) {
                if (!hasTokenTypeIds) {
                    return runSession(ids, mask, null);
                }
                try (OnnxTensor types = OnnxTensor.createTensor(
                        environment, LongBuffer.wrap(input.tokenTypeIds), shape)) {
                    return runSession(ids, mask, types);
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, ">> embed failed", error);
            return null;
        }
    }

    void warmup() {
        embed("打开蓝牙");
    }

    private float[] runSession(OnnxTensor ids, OnnxTensor mask, OnnxTensor types)
            throws Exception {
        Map<String, OnnxTensor> feeds = new LinkedHashMap<>();
        feeds.put("input_ids", ids);
        feeds.put("attention_mask", mask);
        if (types != null) {
            feeds.put("token_type_ids", types);
        }
        try (OrtSession.Result result = session.run(feeds)) {
            Object value = result.get(0).getValue();
            if (!(value instanceof float[][][])) {
                return null;
            }
            float[][][] hidden = (float[][][]) value;
            if (hidden.length == 0 || hidden[0].length == 0) {
                return null;
            }
            float[] cls = hidden[0][0];
            float squared = 0f;
            for (float component : cls) {
                squared += component * component;
            }
            float norm = Math.max((float) Math.sqrt(squared), 1e-6f);
            float[] normalized = new float[cls.length];
            for (int i = 0; i < cls.length; i++) {
                normalized[i] = cls[i] / norm;
            }
            return normalized;
        }
    }

    private static File ensureModelFile(Context context) throws IOException {
        File directory = new File(context.getFilesDir(), MODEL_DIR);
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Cannot create " + directory);
        }
        File target = new File(directory, MODEL_FILE);
        long expected = -1L;
        try (AssetFileDescriptor descriptor = context.getAssets().openFd(MODEL_ASSET)) {
            expected = descriptor.getLength();
        } catch (IOException ignored) {
            try (InputStream probe = context.getAssets().open(MODEL_ASSET)) {
                expected = probe.available();
            }
        }
        if (expected > 0 && target.exists() && target.length() == expected) {
            return target;
        }
        try (InputStream input = context.getAssets().open(MODEL_ASSET);
             FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
        return target;
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (Exception ignored) {
        }
    }
}
