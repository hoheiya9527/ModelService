package com.test.modelservice.api;

public final class SemanticContracts {
    private SemanticContracts() {
    }

    /** Independent model-service host APK. */
    public static final String PKG_ENGINE = "com.test.modelservice";

    public static final String SEMANTIC_SERVICE =
            "com.test.modelservice.semantic.SemanticService";

    public static final String ACTION_BIND_SEMANTIC =
            "com.test.modelservice.action.BIND_SEMANTIC";

    public static final String PKG_SEMANTIC_PACK = "com.test.models.semantic";
}
