package com.test.modelservice.api;

public final class SemanticStatus {
    private SemanticStatus() {
    }

    public static final int ERROR = -1;
    public static final int NO_MODEL = 0;
    public static final int EXTRACTING = 1;
    public static final int READY = 2;
    public static final int BUSY = 3;

    public static final int ERR_NO_MODEL = 1001;
    public static final int ERR_EXTRACT = 1002;
    public static final int ERR_ENGINE = 1003;
    public static final int ERR_PERMISSION = 1004;
    public static final int ERR_FILE = 1005;
}
