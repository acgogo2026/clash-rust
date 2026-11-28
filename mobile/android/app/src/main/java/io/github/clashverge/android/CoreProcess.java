package io.github.clashverge.android;

import java.io.File;
import java.io.IOException;

public final class CoreProcess {
    static {
        System.loadLibrary("coreprocess");
    }

    private CoreProcess() {}

    // A descriptor of -1 starts a controller-only core; no Android VPN is created.
    public static native int start(String executable, String home, String config,
            int tunFd, String logFile) throws IOException;

    public static boolean isReady(String config) {
        return new File(config + ".ready").isFile();
    }

    public static native boolean isAlive(int pid);

    public static native void stop(int pid);
}
