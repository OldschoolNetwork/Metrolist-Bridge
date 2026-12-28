package org.torproject.jni;

/** JNI entry points exported by Guardian Project's tor-android. */
public final class TorService {
    static { System.loadLibrary("tor"); }
    private long torConfiguration = -1;
    private int torControlFd = -1;
    private native boolean createTorConfiguration();
    private native boolean mainConfigurationSetCommandLine(String[] argv);
    private native int runMain();
    private native void mainConfigurationFree();
    public int run(String[] argv) {
        if (!createTorConfiguration()) throw new IllegalStateException("Tor configuration");
        try {
            if (!mainConfigurationSetCommandLine(argv)) throw new IllegalArgumentException("torrc");
            return runMain();
        } finally { mainConfigurationFree(); }
    }
}
