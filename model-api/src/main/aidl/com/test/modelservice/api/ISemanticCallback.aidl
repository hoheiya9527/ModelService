package com.test.modelservice.api;

interface ISemanticCallback {
    void onReady(String modelName);

    void onError(int code, String message);
}
