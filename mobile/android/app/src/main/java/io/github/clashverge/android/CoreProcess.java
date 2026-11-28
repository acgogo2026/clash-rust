package io.github.clashverge.android;

import java.io.IOException;

public final class CoreProcess {
    static {
        System.loadLibrary("coreprocess");
    }

    private CoreProcess() {}

    public static native int start(String executable, String home, String config,
            int tunFd, String logFile) throws IOException;

    public static native boolean isAlive(int pid);

    public static native void stop(int pid);
}
