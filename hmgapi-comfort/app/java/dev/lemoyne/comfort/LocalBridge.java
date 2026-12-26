package dev.lemoyne.comfort;

import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Peer-UID-authenticated Android abstract UNIX domain socket transport ({@code @hmgapi.comfort.bridge})
 * between {@link WelcomeDaemon} (UID 1000 / root) and {@link ComfortEngine} ({@code dev.lemoyne.comfort}).
 *
 * <p>Replaces the earlier {@code 127.0.0.1:35821} TCP server so:
 * <ul>
 *   <li>No TCP port is opened and {@code dev.lemoyne.comfort} needs no {@code INTERNET} permission.</li>
 *   <li>Every connection's kernel {@code SO_PEERCRED} UID is verified against root (0), system (1000),
 *       or the resolved UID of {@code dev.lemoyne.comfort}; all other callers are closed immediately.</li>
 *   <li>Standalone vehicle/settings RPCs ({@code VEHICLE_READ}, {@code VEHICLE_CMD},
 *       {@code GET_SETTINGS}, {@code SAVE_SETTINGS}) are strictly refused whenever HMG-API manages
 *       {@code hmgapi-comfort} ({@link StandaloneVehicleBridge#isHmgApiComfortActive()}).</li>
 *   <li>Accepted {@link LocalSocket} file descriptors are explicitly closed via
 *       {@code libcore.io.Libcore.os.close(fd)} to avoid the Android 4.4 KitKat
 *       {@code LocalServerSocket.accept()} FD-ownership leak.</li>
 * </ul>
 */
public final class LocalBridge {

    private static final File PACKAGES_LIST = new File("/data/system/packages.list");
    private static final long UID_RECHECK_COOLDOWN_MS = 2000L;

    private static final Object LIBCORE_OS;
    private static final Method LIBCORE_CLOSE;

    static {
        Object osObj = null;
        Method closeMethod = null;
        try {
            Class<?> lc = Class.forName("libcore.io.Libcore");
            osObj = lc.getField("os").get(null);
            if (osObj != null) {
                closeMethod = osObj.getClass().getMethod("close", FileDescriptor.class);
            }
        } catch (Throwable ignored) {
            try {
                Class<?> osCls = Class.forName("android.system.Os");
                closeMethod = osCls.getMethod("close", FileDescriptor.class);
            } catch (Throwable ignored2) {}
        }
        LIBCORE_OS = osObj;
        LIBCORE_CLOSE = closeMethod;
    }

    private LocalBridge() {}

    /**
     * Closes an accepted {@link LocalSocket}'s underlying fd on Android 4.4 KitKat, where
     * {@code LocalServerSocket.accept()} leaves {@code fdCreatedInternally == false} so
     * {@link LocalSocket#close()} alone would otherwise drop the fd without closing it.
     */
    static void closeAccepted(LocalSocket s) {
        if (s == null) return;
        FileDescriptor fd = null;
        try { fd = s.getFileDescriptor(); } catch (Throwable ignored) {}
        try { s.shutdownOutput(); } catch (Throwable ignored) {}
        try { s.shutdownInput(); } catch (Throwable ignored) {}
        if (fd != null && fd.valid() && LIBCORE_CLOSE != null) {
            try {
                LIBCORE_CLOSE.invoke(LIBCORE_OS, fd);
            } catch (Throwable ignored) {}
        }
        try {
            s.close();
        } catch (Throwable ignored) {}
    }

    static int lookupPackageUid(String packageName) {
        if (packageName == null || packageName.isEmpty()) return -1;
        try {
            Object pm = Class.forName("android.app.AppGlobals")
                    .getMethod("getPackageManager")
                    .invoke(null);
            if (pm != null) {
                int uid = ((Integer) Class.forName("android.content.pm.IPackageManager")
                        .getMethod("getPackageUid", String.class, int.class)
                        .invoke(pm, packageName, Integer.valueOf(0))).intValue();
                if (uid > 0) return uid;
            }
        } catch (Throwable ignored) {}
        return OccupantSignalProbe.parsePackageUidFromPackagesList(packageName, PACKAGES_LIST);
    }

    public static final class Server {
        private final OccupantSignalProbe probe;
        private final StandaloneVehicleBridge standaloneBridge;
        private final LocalServerSocket serverSocket;
        private volatile boolean running = true;
        private volatile long lastClientNano = 0L;
        private volatile int cachedAppUid = -1;
        private volatile long lastUidLookupMs = -UID_RECHECK_COOLDOWN_MS;
        private Thread acceptThread;

        public Server(
                OccupantSignalProbe probe,
                String socketName,
                StandaloneVehicleBridge standaloneBridge) throws IOException {
            this.probe = probe;
            this.standaloneBridge = standaloneBridge;
            this.serverSocket = new LocalServerSocket(socketName);
        }

        public long msSinceLastClient() {
            long last = lastClientNano;
            if (last == 0L) return Long.MAX_VALUE;
            long elapsed = (System.nanoTime() - last) / 1_000_000L;
            return elapsed < 0L ? 0L : elapsed;
        }

        public void start() {
            Thread t = new Thread("ComfortLocalBridge") {
                @Override
                public void run() {
                    acceptLoop();
                }
            };
            t.setDaemon(true);
            this.acceptThread = t;
            t.start();
        }

        public void stop() {
            running = false;
            try {
                serverSocket.close();
            } catch (Throwable ignored) {}
            Thread t = this.acceptThread;
            if (t != null && t != Thread.currentThread()) {
                try {
                    t.join(500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private boolean isPeerAuthorized(LocalSocket client) {
            int peerUid;
            try {
                Credentials cred = client.getPeerCredentials();
                peerUid = cred == null ? -1 : cred.getUid();
            } catch (Throwable t) {
                return false;
            }
            if (peerUid == 0 || peerUid == 1000) {
                return true;
            }
            int appUid = cachedAppUid;
            if (OccupantSignalProbe.isAuthorizedPeerUid(peerUid, appUid)) {
                return true;
            }
            long now = SystemClock.elapsedRealtime();
            if (appUid <= 0 || now - lastUidLookupMs >= UID_RECHECK_COOLDOWN_MS) {
                lastUidLookupMs = now;
                int fresh = lookupPackageUid(OccupantSignalProbe.APP_PACKAGE);
                if (fresh > 0) {
                    cachedAppUid = fresh;
                    appUid = fresh;
                }
            }
            return OccupantSignalProbe.isAuthorizedPeerUid(peerUid, appUid);
        }

        private void acceptLoop() {
            while (running) {
                LocalSocket client = null;
                try {
                    client = serverSocket.accept();
                    if (!isPeerAuthorized(client)) {
                        continue;
                    }
                    lastClientNano = System.nanoTime();
                    client.setSoTimeout(4000);
                    DataInputStream in = new DataInputStream(
                            new BufferedInputStream(client.getInputStream(), 256));
                    DataOutputStream out = new DataOutputStream(
                            new BufferedOutputStream(client.getOutputStream(), 512));
                    boolean allowStandalone = standaloneBridge != null
                            && !StandaloneVehicleBridge.isHmgApiComfortActive();
                    OccupantSignalProbe.handleRequest(
                            in, out, probe, allowStandalone ? standaloneBridge : null, allowStandalone);
                } catch (Throwable t) {
                    if (!running) break;
                } finally {
                    closeAccepted(client);
                }
            }
        }
    }

    public static final class Client {
        private final String socketName;
        private final OccupantSignalProbe fallbackProbe;

        public Client(String socketName, OccupantSignalProbe fallbackProbe) {
            this.socketName = socketName;
            this.fallbackProbe = fallbackProbe == null
                    ? new OccupantSignalProbe(new OccupantSignalProbe.ReflectionGen5wSignalSource())
                    : fallbackProbe;
        }

        private LocalSocket open(int soTimeoutMs) throws IOException {
            LocalSocket s = new LocalSocket();
            try {
                s.connect(new LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT));
                s.setSoTimeout(soTimeoutMs);
                return s;
            } catch (IOException e) {
                try { s.close(); } catch (Throwable ignored) {}
                throw e;
            }
        }

        public boolean pingDaemon() {
            LocalSocket s = null;
            try {
                s = open(600);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 32));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 32));
                OccupantSignalProbe.writeFrame(out, "PING");
                out.flush();
                return "1".equals(OccupantSignalProbe.readFrame(in));
            } catch (Throwable e) {
                return false;
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public OccupantSignalProbe.PassengerPresence queryPassengerPresence() {
            LocalSocket s = null;
            try {
                s = open(1200);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 128));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256));
                OccupantSignalProbe.writeFrame(out, "OCCUPANCY");
                out.flush();
                return OccupantSignalProbe.PassengerPresence.decode(OccupantSignalProbe.readFrame(in));
            } catch (Throwable ignored) {
                return fallbackProbe.readPassengerPresence();
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public OccupantSignalProbe.CabinState queryCabinState() {
            LocalSocket s = null;
            try {
                s = open(1600);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 128));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 512));
                OccupantSignalProbe.writeFrame(out, "CABIN_STATE");
                out.flush();
                return OccupantSignalProbe.CabinState.decode(OccupantSignalProbe.readFrame(in));
            } catch (Throwable ignored) {
                return fallbackProbe.readCabinState();
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public void notifyWake() {
            LocalSocket s = null;
            try {
                s = open(1000);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 64));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 64));
                OccupantSignalProbe.writeFrame(out, "WAKE");
                out.flush();
                OccupantSignalProbe.readFrame(in);
            } catch (Throwable ignored) {
                fallbackProbe.onWake();
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public Map<String, String> queryVehicleReadings() throws IOException {
            LocalSocket s = null;
            try {
                s = open(2500);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 128));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 512));
                OccupantSignalProbe.writeFrame(out, "VEHICLE_READ");
                out.flush();
                return StandaloneVehicleBridge.decodeVehicleMap(OccupantSignalProbe.readFrame(in));
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public String executeVehicleCommand(String cmd, String... args) throws IOException {
            LocalSocket s = null;
            try {
                s = open(3500);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 128));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 256));
                OccupantSignalProbe.writeFrame(out, "VEHICLE_CMD");
                OccupantSignalProbe.writeFrame(out, cmd == null ? "" : cmd);
                OccupantSignalProbe.writeFrame(out, (args != null && args.length > 0 && args[0] != null) ? args[0] : "");
                OccupantSignalProbe.writeFrame(out, (args != null && args.length > 1 && args[1] != null) ? args[1] : "");
                out.flush();
                return OccupantSignalProbe.readFrame(in);
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public String queryStandaloneSettings() throws IOException {
            LocalSocket s = null;
            try {
                s = open(2000);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 64));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 512));
                OccupantSignalProbe.writeFrame(out, "GET_SETTINGS");
                out.flush();
                return OccupantSignalProbe.readFrame(in);
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }

        public boolean saveStandaloneSettings(String json) throws IOException {
            LocalSocket s = null;
            try {
                s = open(2500);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 512));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 64));
                OccupantSignalProbe.writeFrame(out, "SAVE_SETTINGS");
                OccupantSignalProbe.writeFrame(out, json == null ? "{}" : json);
                out.flush();
                return "1".equals(OccupantSignalProbe.readFrame(in));
            } finally {
                if (s != null) try { s.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
