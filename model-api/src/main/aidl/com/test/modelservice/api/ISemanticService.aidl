package com.test.modelservice.api;

import com.test.modelservice.api.ISemanticCallback;

/**
 * English intent/slots engine plus the Chinese bge sentence embedder.
 *
 * <p>Both models live in the separately installed {@code com.test.models.semantic}
 * APK, so callers only depend on this contract and never ship inference frameworks.</p>
 */
interface ISemanticService {
    int getStatus();

    String getModelName();

    boolean isModelPackInstalled();

    void prepare(ISemanticCallback callback);

    /** Returns the engine result as JSON, or null when the engine is unavailable. */
    String route(String text);

    /** Returns {"valid":boolean,"reasonCode":String|null} for a catalog intent. */
    String validate(String intent, String slotsJson);

    /** Registers host commands as custom intents: [{"id","description","phrases":[]}]. */
    boolean registerCustomIntents(String intentsJson);

    void refreshInstalledApps();

    void resetConversation();

    /** bge-small-zh-v1.5 sentence vector, or null when the embedder is unavailable. */
    float[] embed(String text);

    void release();
}
