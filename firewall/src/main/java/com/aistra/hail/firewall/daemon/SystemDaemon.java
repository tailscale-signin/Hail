package com.aistra.hail.firewall.daemon;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;

public class SystemDaemon {
    
    private static final String TAG = "HailFirewallDaemon";
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("HAIL_FIREWALL_PORT", "18523"));
    private static final String TOKEN_PATH = System.getenv().getOrDefault("HAIL_FIREWALL_TOKEN_PATH", "/data/local/tmp/hail-firewall.token");
    private static final int MAX_CONCURRENT_COMMANDS = 4;
    private static final int COMMAND_TIMEOUT_SECONDS = 30;
    private static final int MAX_COMMAND_LENGTH = 4096;
    private static final String FW_UID_RULES_COMMAND = "fw-uid-rules";
    private static final String FW_UID_SERVER_COMMAND = "fw-uid-server";
    private static final String FW_CHAIN_COMMAND = "fw-chain";
    private static final String FW_SNAPSHOT_COMMAND = "fw-snapshot";
    private static final String FW_GET_COMMAND = "fw-uid-get";
    private static final String FW_GET_BATCH_COMMAND = "fw-uid-get-batch";
    private static final String FW_CHECKED_COMMAND = "fw-uid-checked";
    private static final String FW_CAPABILITIES_COMMAND = "fw-capabilities";
    private static final String FW_METRICS_COMMAND = "fw-verification-metrics";
    // Absolute retry checkpoints. Successful reads never wait; only outstanding
    // mismatches are read again and no mutation is replayed by this policy.
    private static final long[] READBACK_RETRY_AT_MS = {25, 75, 150};
    private static final long READBACK_ADMISSION_BUDGET_MS = 250;
    // Correlates counters only within this helper process; it is not an identity or credential.
    private static final long metricInstance = java.util.concurrent.ThreadLocalRandom.current()
            .nextLong(1L, 1_000_000_000_000_000_000L);
    private static final AtomicLong metricReads = new AtomicLong();
    private static final AtomicLong metricSnapshots = new AtomicLong();
    private static final AtomicLong metricWrites = new AtomicLong();
    private static final AtomicLong metricRetries = new AtomicLong();
    private static final AtomicLong metricVerified = new AtomicLong();
    private static final AtomicLong metricUnverified = new AtomicLong();
    private static final AtomicLong metricElapsedMs = new AtomicLong();
    public static final int UID_BATCH_LIMIT = 128;
    private static final String FW_LEASE_COMMAND = "fw-uid-lease";
    private static final String FW_PACKAGE_COMMAND = "fw-package-uid";
    private static final String FW_CHAIN_GET_COMMAND = "fw-chain-get";
    private static final String FG_TASK_COMMAND = "fg-task";
    private static final String FG_WATCH_COMMAND = "fg-watch";
    private static final String FG_OBSERVE_COMMAND = "fg-observe";
    private static final long FG_DEBOUNCE_MS = 150;
    private static final long FG_HEARTBEAT_MS = 3000;
    private static final String FG_KEEPALIVE = ".";
    private static final int FIREWALL_CHAIN_OEM_DENY_3 = 9;
    private static final int FIREWALL_CHAIN_METERED_DENY_ADMIN = 12;
    private static final int FIREWALL_RULE_DENY = 2;
    private static final String UID_OWNER_MAP_MISSING = "suidownermap does not have entry for uid";
    
    private static final Set<String> BLOCKED_PATTERNS = new HashSet<>(Arrays.asList(
        "rm -rf /",
        "mkfs",
        "dd if=",
        "> /dev/",
        ":(){ :|:& };:"
    ));
    
    private static String authToken = "";
    private static final ExecutorService executor = Executors.newFixedThreadPool(MAX_CONCURRENT_COMMANDS * 2);
    private static final Semaphore commandSemaphore = new Semaphore(MAX_CONCURRENT_COMMANDS);
    private static final AtomicInteger activeConnections = new AtomicInteger(0);
    private static volatile boolean running = true;
    private static final Object LIFECYCLE_LOCK = new Object();
    private static volatile ServerSocket listeningSocket;

    // A foreground exemption is a short lease, not a permanent allow rule. This
    // executor lives in the privileged helper, independently of the Hail UI.
    private static final Object RULE_LOCK = new Object();
    private static final long FOREGROUND_LEASE_MS = 10000;
    private static final Map<String, Long> foregroundLeases = new LinkedHashMap<>();
    private static final ScheduledThreadPoolExecutor leaseExecutor = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "hail-firewall-leases");
        thread.setDaemon(true);
        return thread;
    });
    private static ScheduledFuture<?> leaseExpiryTask;
    private static long leaseExpiryAt = Long.MAX_VALUE;
    private static long leaseScheduleGeneration;
    static { leaseExecutor.setRemoveOnCancelPolicy(true); }

    private static void logD(String message) {
        System.out.println(TAG + " [D] " + message);
    }

    private static void logW(String message) {
        System.err.println(TAG + " [W] " + message);
    }

    private static void logE(String message, Throwable t) {
        System.err.println(TAG + " [E] " + message);
        if (t != null) {
            t.printStackTrace(System.err);
        }
    }
    
    public static void main(String[] args) {
        if (args != null && args.length == 1 && FW_UID_SERVER_COMMAND.equals(args[0])) {
            runUidRuleServer();
            return;
        }
        if (args != null && args.length == 1 &&
                (FG_WATCH_COMMAND.equals(args[0]) || FG_OBSERVE_COMMAND.equals(args[0]))) {
            final PrintWriter stdout = new PrintWriter(new BufferedWriter(new OutputStreamWriter(System.out)), true);
            streamForegroundTask(new ForegroundEmitter() {
                @Override
                public boolean emit(String value) {
                    stdout.println(value);
                    return !stdout.checkError();
                }
            }, !FG_OBSERVE_COMMAND.equals(args[0]));
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("SystemDaemon: Shutdown signal received");
            running = false;
            executor.shutdown();
            try {
                executor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {}
        }));
        
        try {
            File tokenFile = new File(TOKEN_PATH);
            if (!tokenFile.exists()) {
                System.err.println("SystemDaemon: Token file not found at " + TOKEN_PATH);
                System.exit(1);
            }
            try (BufferedReader br = new BufferedReader(new FileReader(tokenFile))) {
                authToken = br.readLine();
            }
            if (authToken == null || authToken.trim().isEmpty()) {
                System.err.println("SystemDaemon: Token file is empty");
                System.exit(1);
            }
            authToken = authToken.trim();
            
            tokenFile.setReadable(false, false);
            tokenFile.setReadable(true, true);
        } catch (Exception e) {
            System.err.println("SystemDaemon: Failed to read token: " + e.getMessage());
            System.exit(1);
        }

        logD("Daemon starting...");
        try {
            executeCommand("id");
            
            startSocketServer();
            logD("TCP server started on port " + PORT);
            
            synchronized (LIFECYCLE_LOCK) {
                while (running) {
                    LIFECYCLE_LOCK.wait(30000);
                    if (running) logD("Heartbeat - Active connections: " + activeConnections.get());
                }
            }
            executor.shutdown();
        } catch (Exception e) {
            System.err.println("SystemDaemon: Fatal error in main");
            e.printStackTrace();
        }
    }
    
    private static void startSocketServer() throws Exception {
        final ServerSocket server = new ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1"));
        server.setReuseAddress(true);
        listeningSocket = server;
        new Thread(() -> {
            try {
                System.out.println("SystemDaemon: Listening on 127.0.0.1:" + PORT);
                
                while (running) {
                    try {
                        Socket client = server.accept();
                        client.setSoTimeout(10000);
                        synchronized (LIFECYCLE_LOCK) {
                            if (!running) {
                                client.close();
                                continue;
                            }
                            activeConnections.incrementAndGet();
                        }
                        
                        try {
                            executor.execute(() -> {
                                try {
                                    handleClient(client);
                                } finally {
                                    activeConnections.decrementAndGet();
                                }
                            });
                        } catch (RejectedExecutionException e) {
                            activeConnections.decrementAndGet();
                            try {
                                PrintWriter w = new PrintWriter(client.getOutputStream());
                                w.println("Error: Server busy");
                                w.flush();
                                client.close();
                            } catch (Exception ignored) {}
                        }
                    } catch (Exception e) {
                        if (running) {
                            System.err.println("SystemDaemon: Accept error: " + e.getMessage());
                        }
                    }
                }
                server.close();
            } catch (Exception e) {
                System.err.println("SystemDaemon: Socket server error");
                e.printStackTrace();
            }
        }, "SocketServer").start();
    }

    /** Called only by the authenticated socket command handler. */
    private static String requestIdleStop() {
        synchronized (LIFECYCLE_LOCK) {
            synchronized (RULE_LOCK) {
                if (!running || !canStopIdle(activeConnections.get(), foregroundLeases.size())) {
                    return "Error: daemon busy or foreground recovery pending [LADB_STOP_BUSY]";
                }
                // Stop new admissions while checking that no other connection or lease exists.
                running = false;
                try {
                    if (listeningSocket != null) listeningSocket.close();
                } catch (Exception ignored) {}
                LIFECYCLE_LOCK.notifyAll();
                return "OK STOPPING";
            }
        }
    }

    public static boolean canStopIdle(int connections, int leases) {
        return connections == 1 && leases == 0;
    }

    private static boolean safeEquals(String a, String b) {
        if (a == null || b == null) return false;
        if (a.length() != b.length()) return false;
        int result = 0;
        for (int i = 0; i < a.length(); i++) {
            result |= a.charAt(i) ^ b.charAt(i);
        }
        return result == 0;
    }

    private static void handleClient(Socket socket) {
        String command = "unknown";
        try (
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            PrintWriter writer = new PrintWriter(new BufferedWriter(new OutputStreamWriter(socket.getOutputStream())), true)
        ) {
            String token = reader.readLine();
            if (!safeEquals(token, authToken)) {
                logW("Unauthorized access attempt");
                writer.println("Error: Unauthorized");
                return;
            }

            command = reader.readLine();
            
            if (command == null || command.trim().isEmpty()) {
                writer.println("Error: Empty command");
                return;
            }
            
            if (command.length() > MAX_COMMAND_LENGTH) {
                logW("Command too long: " + command.length() + " chars");
                writer.println("Error: Command too long");
                return;
            }
            
            String lowerCmd = command.toLowerCase();
            for (String blocked : BLOCKED_PATTERNS) {
                if (lowerCmd.contains(blocked.toLowerCase())) {
                    logW("Blocked dangerous command");
                    writer.println("Error: Command blocked for safety");
                    return;
                }
            }
            
            logD("Received command (" + command.length() + " characters)");

            String result;
            if (command.trim().equalsIgnoreCase("ping")) {
                result = "pong";
            } else if (command.trim().equals("fw-daemon-info")) {
                result = "OK HAIL-FIREWALL 4";
            } else if (command.trim().equals(FW_CAPABILITIES_COMMAND)) {
                result = firewallCapabilities();
            } else if (command.trim().equals(FW_METRICS_COMMAND)) {
                result = firewallVerificationMetrics();
            } else if (command.trim().equals("fw-stop-idle")) {
                result = requestIdleStop();
            } else if (command.trim().startsWith(FW_UID_RULES_COMMAND + " ")) {
                result = setUidFirewallRules(
                        command.trim().substring(FW_UID_RULES_COMMAND.length() + 1)
                );
            } else if (command.trim().startsWith(FW_CHAIN_COMMAND + " ")) {
                result = setChainEnabled(command.trim().endsWith(" 1"));
            } else if (command.trim().equals(FW_SNAPSHOT_COMMAND)) {
                result = firewallSnapshot();
            } else if (command.trim().startsWith(FW_GET_COMMAND + " ")) {
                result = readRuleCommand(command.trim().substring(FW_GET_COMMAND.length() + 1));
            } else if (command.trim().startsWith(FW_GET_BATCH_COMMAND + " ")) {
                result = ruleBatchCommand(command.trim().substring(FW_GET_BATCH_COMMAND.length() + 1), false);
            } else if (command.trim().startsWith(FW_CHECKED_COMMAND + " ")) {
                result = ruleBatchCommand(command.trim().substring(FW_CHECKED_COMMAND.length() + 1), true);
            } else if (command.trim().startsWith(FW_LEASE_COMMAND + " ")) {
                result = setLeasedUidRules(command.trim().substring(FW_LEASE_COMMAND.length() + 1));
            } else if (command.trim().startsWith(FW_PACKAGE_COMMAND + " ")) {
                result = resolvePackageCommand(command.trim().substring(FW_PACKAGE_COMMAND.length() + 1));
            } else if (command.trim().equals(FW_CHAIN_GET_COMMAND)) {
                result = firewallChainState();
            } else if (command.trim().equalsIgnoreCase(FG_WATCH_COMMAND) ||
                    command.trim().equalsIgnoreCase(FG_OBSERVE_COMMAND)) {
                final PrintWriter sink = writer;
                final boolean observeOnly = command.trim().equalsIgnoreCase(FG_OBSERVE_COMMAND);
                final Thread streamingThread = Thread.currentThread();
                final java.util.concurrent.atomic.AtomicBoolean observing =
                        new java.util.concurrent.atomic.AtomicBoolean(observeOnly);
                if (observeOnly) {
                    // Event-only observers have no heartbeat writes to detect disconnects.
                    // EOF on the existing socket cancels the listener without a polling timer.
                    Thread disconnect = new Thread(() -> {
                        try { while (reader.read() != -1) {} }
                        catch (java.io.IOException ignored) {}
                        finally { if (observing.compareAndSet(true, false)) streamingThread.interrupt(); }
                    }, "foreground-observer-disconnect");
                    disconnect.setDaemon(true);
                    disconnect.start();
                }
                try { streamForegroundTask(new ForegroundEmitter() {
                    @Override
                    public boolean emit(String value) {
                        sink.println(value);
                        return !sink.checkError();
                    }
                }, !observeOnly); }
                finally {
                    observing.set(false);
                    if (observeOnly) {
                        try { socket.close(); } catch (java.io.IOException ignored) {}
                        Thread.interrupted();
                    }
                }
                return;
            } else if (command.trim().equalsIgnoreCase(FG_TASK_COMMAND)) {
                result = foregroundTask();
            } else if (command.trim().equalsIgnoreCase("status")) {
                result = "active:" + activeConnections.get() + ",uptime:" + 
                         (System.currentTimeMillis() / 1000);
            } else {
                if (!commandSemaphore.tryAcquire(5, TimeUnit.SECONDS)) {
                    writer.println("Error: Too many concurrent commands");
                    return;
                }
                try {
                    result = executeCommand(command);
                } finally {
                    commandSemaphore.release();
                }
            }

            if (result == null || result.isEmpty()) {
                result = "(No output from command)";
            }

            logD("Sending result (" + result.length() + " characters)");
            
            writer.print(result);
            writer.flush();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logW("Command interrupted");
        } catch (Exception e) {
            logW("Client handler failure: " + e.getClass().getSimpleName());
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {}
        }
    }

    private static Object connectivityService() throws Exception {
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class)
                .invoke(null, "connectivity");
        if (binder == null) {
            return null;
        }
        return Class.forName("android.net.IConnectivityManager$Stub")
                .getMethod("asInterface", Class.forName("android.os.IBinder"))
                .invoke(null, binder);
    }

    public static String setChainEnabled(boolean enabled) {
        try {
            requireFirewallPlatform();
            Object service = connectivityService();
            if (service == null) return "Error (code 1): connectivity service unavailable";
            // Use public AIDL interface Methods, never private Stub.Proxy Methods.
            Class<?> contract = Class.forName("android.net.IConnectivityManager");
            Method getter = contract.getMethod("getFirewallChainEnabled", int.class);
            Method setter = contract.getMethod("setFirewallChainEnabled", int.class, boolean.class);
            setChainEnabledVerified(enabled, new ChainAccess() {
                public boolean read() throws Exception { return (Boolean) getter.invoke(service, FIREWALL_CHAIN_OEM_DENY_3); }
                public void write(boolean value) throws Exception { setter.invoke(service, FIREWALL_CHAIN_OEM_DENY_3, value); }
            });
            return "OK";
        } catch (Throwable t) {
            Throwable cause = (t.getCause() != null) ? t.getCause() : t;
            logE("setFirewallChainEnabled failed", cause);
            return "Error (code 1): " + t;
        }
    }

    public interface ChainAccess {
        boolean read() throws Exception;
        void write(boolean enabled) throws Exception;
        default long monotonicNanos() { return System.nanoTime(); }
        default void awaitReadback(long millis) throws InterruptedException { Thread.sleep(millis); }
    }

    /** One chain mutation, followed by bounded read-only settling. */
    public static void setChainEnabledVerified(boolean enabled, ChainAccess access) throws Exception {
        long started = access.monotonicNanos();
        long verificationStarted = started;
        int attempts = 0;
        boolean verified = false;
        try {
            try {
                metricReads.incrementAndGet();
                if (access.read() == enabled) { verified = true; return; }
            } catch (Exception unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new IllegalStateException("stage=PREFLIGHT expected=" + (enabled ? 1 : 0)
                        + " observed=UNKNOWN attempts=1 elapsedMs=" + elapsedMs(started, access.monotonicNanos())
                        + " [UID_CHAIN_READBACK] [UID_READBACK_UNAVAILABLE]", unavailable);
            }
            Exception writeFailure = null;
            try {
                metricWrites.incrementAndGet();
                access.write(enabled);
            } catch (Exception failure) { writeFailure = failure; }
            verificationStarted = access.monotonicNanos();
            boolean observed = !enabled;
            for (int retry = 0; retry <= READBACK_RETRY_AT_MS.length; retry++) {
                if (retry > 0) {
                    long elapsed = elapsedMs(verificationStarted, access.monotonicNanos());
                    if (elapsed >= READBACK_ADMISSION_BUDGET_MS) break;
                    long wait = READBACK_RETRY_AT_MS[retry - 1] - elapsed;
                    if (wait > 0) access.awaitReadback(wait);
                    if (elapsedMs(verificationStarted, access.monotonicNanos()) >= READBACK_ADMISSION_BUDGET_MS) break;
                    metricRetries.incrementAndGet();
                }
                attempts++;
                try {
                    metricReads.incrementAndGet();
                    observed = access.read();
                } catch (Exception unavailable) {
                    if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                    throw new IllegalStateException("stage=CHAIN_VERIFY expected=" + (enabled ? 1 : 0)
                            + " observed=UNKNOWN attempts=" + attempts
                            + " elapsedMs=" + elapsedMs(verificationStarted, access.monotonicNanos())
                            + " [UID_CHAIN_READBACK] [UID_RULE_UNCERTAIN]", unavailable);
                }
                if (observed == enabled) { verified = true; return; }
            }
            throw new IllegalStateException("stage=CHAIN_VERIFY expected=" + (enabled ? 1 : 0)
                    + " observed=" + (observed ? 1 : 0) + " attempts=" + attempts
                    + " elapsedMs=" + elapsedMs(verificationStarted, access.monotonicNanos()) + " [UID_CHAIN_READBACK]", writeFailure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stage=CHAIN_VERIFY expected=" + (enabled ? 1 : 0)
                    + " observed=UNKNOWN attempts=" + attempts
                    + " elapsedMs=" + elapsedMs(verificationStarted, access.monotonicNanos())
                    + " [UID_VERIFY_INTERRUPTED] [UID_RULE_UNCERTAIN]", interrupted);
        } finally {
            (verified ? metricVerified : metricUnverified).incrementAndGet();
            metricElapsedMs.addAndGet(elapsedMs(started, access.monotonicNanos()));
        }
    }

    public static String firewallChainState() {
        try {
            requireFirewallPlatform();
            Object service = connectivityService();
            if (service == null) throw new IllegalStateException("connectivity service unavailable");
            return ((Boolean) Class.forName("android.net.IConnectivityManager").getMethod("getFirewallChainEnabled", int.class)
                    .invoke(service, FIREWALL_CHAIN_OEM_DENY_3)).toString();
        } catch (Throwable failure) {
            return "Error: " + ((failure.getCause() != null) ? failure.getCause() : failure);
        }
    }

    public static void applyUidRule(Object service, Method setter, int chain, int uid, int rule) throws Exception {
        synchronized (RULE_LOCK) {
            try {
                applyVerifiedUidRule(service, setter, chain, uid, rule);
                // A failed restore must leave the helper's expiry/retry protection intact.
                foregroundLeases.remove(chain + ":" + uid);
            } finally {
                scheduleLeaseExpiryLocked();
            }
        }
    }

    public static void applyForegroundLease(Object service, Method setter, int chain, int uid,
            String expectedTask, long expiresAt) throws Exception {
        synchronized (RULE_LOCK) {
            // Explicit rules may address system application UIDs. Temporary foreground
            // access remains an implicit policy and must never relax that shared UID.
            if (uid < 0 || uid % 100000 < 10000) {
                throw new IllegalArgumentException("System UIDs cannot receive foreground leases [UID_NOT_BLOCKABLE]");
            }
            validateRule(chain, uid, 0);
            long now = android.os.SystemClock.elapsedRealtime();
            if (expiresAt <= now || expiresAt - now > FOREGROUND_LEASE_MS) {
                throw new IllegalArgumentException("Foreground lease deadline is expired or exceeds ten seconds");
            }
            if (expectedTask == null || !expectedTask.equals(foregroundTask())) {
                throw new IllegalStateException("Foreground task changed before the helper could grant access");
            }
            // Register before mutation so interruption cannot leave an untracked allow.
            foregroundLeases.put(chain + ":" + uid, expiresAt);
            scheduleLeaseExpiryLocked();
            try {
                applyVerifiedUidRule(service, setter, chain, uid, 0);
                if (android.os.SystemClock.elapsedRealtime() >= expiresAt || !expectedTask.equals(foregroundTask())) {
                    applyVerifiedUidRule(service, setter, chain, uid, FIREWALL_RULE_DENY);
                    foregroundLeases.remove(chain + ":" + uid);
                    throw new IllegalStateException("Foreground confirmation expired during the rule update");
                }
            } finally {
                scheduleLeaseExpiryLocked();
            }
        }
    }

    private static void requireFirewallPlatform() {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            throw new UnsupportedOperationException("UID firewall is not available on pre-T devices (requires Android 13)");
        }
    }

    private static void validateRule(int chain, int uid, int rule) {
        requireFirewallPlatform();
        if ((chain != FIREWALL_CHAIN_OEM_DENY_3 && chain != FIREWALL_CHAIN_METERED_DENY_ADMIN)
                || uid < 0 || uid % 100000 < 1000 || (rule != 0 && rule != FIREWALL_RULE_DENY)) {
            throw new IllegalArgumentException("Unsupported chain, reserved UID, or firewall rule [UID_NOT_BLOCKABLE]");
        }
    }

    private static void applyVerifiedUidRule(Object service, Method setter, int chain, int uid, int rule) throws Exception {
        validateRule(chain, uid, rule);
        long started = System.nanoTime();
        boolean verified = false;
        try {
            try {
                if (readUidRule(service, chain, uid) == rule) { verified = true; return; }
            } catch (Exception unavailable) {
                throw new IllegalStateException("stage=PREFLIGHT expected=" + rule
                        + " observed=UNKNOWN attempts=1 elapsedMs=" + elapsedMs(started, System.nanoTime())
                        + " [UID_READBACK_UNAVAILABLE]", unavailable);
            }
            Exception writeFailure = null;
            try {
                metricWrites.incrementAndGet();
                writeUidRule(service, setter, chain, uid, rule);
            } catch (Exception failure) {
                // The write may already have completed. Read only; never replay it.
                writeFailure = failure;
            }
            RuleBatchAccess access = ruleBatchAccess(service, setter);
            BatchReadback after = verifyRuleBatch(android.os.Build.VERSION.SDK_INT,
                    new int[]{chain}, new int[]{uid}, new int[]{rule}, new boolean[]{true}, access);
            if (after.errors[0] != null || after.values[0] != rule) {
                String detail = verificationFailure(after, 0, rule);
                if (writeFailure != null) detail += " [UID_WRITE_REPLY_UNCERTAIN]";
                throw new IllegalStateException(detail, writeFailure);
            }
            verified = true;
        } finally {
            (verified ? metricVerified : metricUnverified).incrementAndGet();
            metricElapsedMs.addAndGet(elapsedMs(started, System.nanoTime()));
        }
    }

    private static void writeUidRule(Object service, Method setter, int chain, int uid, int rule) throws Exception {
        if (chain == FIREWALL_CHAIN_METERED_DENY_ADMIN && android.os.Build.VERSION.SDK_INT < 35) {
            Class.forName("android.net.IConnectivityManager").getMethod("updateMeteredNetworkDenyList", int.class, boolean.class)
                    .invoke(service, uid, rule == FIREWALL_RULE_DENY);
        } else {
            Method writer = setter != null ? setter : Class.forName("android.net.IConnectivityManager")
                    .getMethod("setUidFirewallRule", int.class, int.class, int.class);
            writer.invoke(service, chain, uid, rule);
        }
    }

    private static int readUidRule(Object service, int chain, int uid) throws Exception {
        validateRule(chain, uid, 0);
        if (chain == FIREWALL_CHAIN_METERED_DENY_ADMIN && android.os.Build.VERSION.SDK_INT < 35) {
            metricSnapshots.incrementAndGet();
            return ruleFromSnapshot(firewallSnapshot(), chain, uid);
        }
        try {
            metricReads.incrementAndGet();
            return readUidRuleDirect(service, chain, uid);
        } catch (Exception failure) {
            if (!canUseIndependentSnapshot(failure)) throw failure;
            metricSnapshots.incrementAndGet();
            // A complete, strictly parsed dump must stand on its own. This path
            // cannot call the failed privileged getter again while parsing rows.
            return ruleFromSnapshot(firewallSnapshot(false), chain, uid);
        }
    }

    private static int readUidRuleDirect(Object service, int chain, int uid) throws Exception {
        Object value = Class.forName("android.net.IConnectivityManager").getMethod("getUidFirewallRule", int.class, int.class)
                .invoke(service, chain, uid);
        int result = ((Number) value).intValue();
        if (result == 0 || result == 1) return 0; // Default/ALLOW on a deny-list chain.
        if (result == FIREWALL_RULE_DENY) return result;
        throw new IllegalStateException("Unknown firewall rule [UID_BATCH_READBACK]");
    }

    /** Only compatibility failures qualify. Permission and dead Binder errors stay failures. */
    public static boolean canUseIndependentSnapshot(Throwable failure) {
        Throwable cause = failure;
        for (int i = 0; i < 8; i++) {
            if (cause instanceof SecurityException || cause instanceof RemoteException
                    || cause instanceof InterruptedException || cause instanceof java.util.concurrent.CancellationException) return false;
            if (cause.getCause() == null || cause.getCause() == cause) break;
            cause = cause.getCause();
        }
        return cause instanceof NoSuchMethodException || cause instanceof UnsupportedOperationException
                || (cause.getMessage() != null && cause.getMessage().toLowerCase(Locale.ROOT).contains(UID_OWNER_MAP_MISSING));
    }

    private static int ruleFromSnapshot(String snapshot, int chain, int uid) {
        Set<String> targets = meteredTargets(snapshot);
        return targets.contains(chain + ":" + uid) ? FIREWALL_RULE_DENY : 0;
    }

    /** Runtime method discovery is a hint, never proof of permission or working OEM enforcement. */
    public static String firewallCapabilities() {
        try {
            return firewallCapabilities(android.os.Build.VERSION.SDK_INT, Class.forName("android.net.IConnectivityManager"));
        } catch (Exception failure) {
            return "Error: connectivity capability discovery unavailable [UID_CAPABILITY_UNAVAILABLE]";
        }
    }

    public static String firewallCapabilities(int sdk, Class<?> contract) {
        return "OK HAIL-FIREWALL-CAPABILITIES 1 sdk=" + sdk
                + " uidReadMethod=" + methodFlag(contract, "getUidFirewallRule", int.class, int.class)
                + " uidWriteMethod=" + methodFlag(contract, "setUidFirewallRule", int.class, int.class, int.class)
                + " chainReadMethod=" + methodFlag(contract, "getFirewallChainEnabled", int.class)
                + " chainWriteMethod=" + methodFlag(contract, "setFirewallChainEnabled", int.class, boolean.class)
                + " meteredWriteMethod=" + methodFlag(contract, "updateMeteredNetworkDenyList", int.class, boolean.class)
                + " boundedReadback=1";
    }

    private static int methodFlag(Class<?> contract, String name, Class<?>... args) {
        try { contract.getMethod(name, args); return 1; }
        catch (NoSuchMethodException | SecurityException missing) { return 0; }
    }

    /** Monotonic helper-wide counters contain no UIDs, packages, dump text or exception messages. */
    public static String firewallVerificationMetrics() {
        return "OK HAIL-FIREWALL-METRICS 1 instance=" + metricInstance + " reads=" + metricReads.get()
                + " snapshots=" + metricSnapshots.get() + " writes=" + metricWrites.get()
                + " retries=" + metricRetries.get() + " verified=" + metricVerified.get()
                + " unverified=" + metricUnverified.get() + " elapsedMs=" + metricElapsedMs.get();
    }

    public static String getUidRule(int chain, int uid) {
        try {
            Object service = connectivityService();
            if (service == null) throw new IllegalStateException("connectivity service unavailable");
            return Integer.toString(readUidRule(service, chain, uid));
        } catch (Throwable t) {
            return "Error (code 1): " + ((t.getCause() != null) ? t.getCause() : t);
        }
    }

    public static String resolvePackageUid(int userId, String packageName) {
        try {
            if (userId < 0 || !(packageName.equals("android") || packageName.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) {
                throw new IllegalArgumentException("Invalid package identity");
            }
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "package");
            Object service = Class.forName("android.content.pm.IPackageManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            for (Method method : Class.forName("android.content.pm.IPackageManager").getMethods()) {
                Class<?>[] types = method.getParameterTypes();
                if (!method.getName().equals("getPackageUid") || types.length != 3 || types[0] != String.class || types[2] != int.class) continue;
                Object flags = types[1] == long.class ? (Object) Long.valueOf(0) : Integer.valueOf(0);
                int uid = ((Number) method.invoke(service, packageName, flags, userId)).intValue();
                if (uid < 0) return "Error: PACKAGE_NOT_INSTALLED [PACKAGE_NOT_INSTALLED]";
                if (uid / 100000 != userId) throw new IllegalStateException("Package UID does not match requested user");
                return Integer.toString(uid);
            }
            throw new UnsupportedOperationException("Exact-profile package UID lookup unavailable");
        } catch (Throwable failure) {
            return "Error: " + ((failure.getCause() != null) ? failure.getCause() : failure);
        }
    }

    private static String resolvePackageCommand(String args) {
        try {
            int separator = args.indexOf(':');
            if (separator <= 0) throw new IllegalArgumentException("Expected user:package");
            return resolvePackageUid(Integer.parseInt(args.substring(0, separator)), args.substring(separator + 1));
        } catch (Exception failure) { return "Error: " + failure; }
    }

    private static String readRuleCommand(String args) {
        try {
            String[] fields = args.split(":");
            if (fields.length != 2) throw new IllegalArgumentException("Expected chain:uid");
            return getUidRule(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]));
        } catch (Exception e) {
            return "Error (code 22): " + e;
        }
    }

    /** No timer is needed without leases. Expired, unrestored rules retry after one second. */
    static long nextLeaseDelay(Iterable<Long> deadlines, long now) {
        long earliest = Long.MAX_VALUE;
        for (long deadline : deadlines) earliest = Math.min(earliest, deadline);
        if (earliest == Long.MAX_VALUE) return -1;
        return earliest <= now ? 1000 : earliest - now;
    }

    private static void scheduleLeaseExpiryLocked() {
        long now = android.os.SystemClock.elapsedRealtime();
        long delay = nextLeaseDelay(foregroundLeases.values(), now);
        long deadline = delay < 0 ? Long.MAX_VALUE : now + delay;
        boolean restorationPending = false;
        for (long expiresAt : foregroundLeases.values()) {
            if (expiresAt <= now) { restorationPending = true; break; }
        }
        // Other writes must not keep postponing a failed expiry's bounded retry.
        if (leaseExpiryTask != null && !leaseExpiryTask.isDone()
                && (leaseExpiryAt == deadline || (restorationPending && leaseExpiryAt <= deadline))) return;
        if (leaseExpiryTask != null) leaseExpiryTask.cancel(false);
        leaseExpiryTask = null;
        leaseExpiryAt = deadline;
        final long generation = ++leaseScheduleGeneration;
        if (delay < 0) return;
        leaseExpiryTask = leaseExecutor.schedule(() -> {
            synchronized (RULE_LOCK) {
                if (generation != leaseScheduleGeneration) return;
                leaseExpiryTask = null;
                leaseExpiryAt = Long.MAX_VALUE;
                expireForegroundLeases(false);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    public static void expireForegroundLeases(boolean all) {
        synchronized (RULE_LOCK) {
            long now = android.os.SystemClock.elapsedRealtime();
            for (String key : new java.util.ArrayList<>(foregroundLeases.keySet())) {
                if (!all && foregroundLeases.get(key) > now) continue;
                try {
                    String[] fields = key.split(":");
                    Object service = connectivityService();
                    if (service == null) continue;
                    Method setter = Class.forName("android.net.IConnectivityManager").getMethod("setUidFirewallRule", int.class, int.class, int.class);
                    applyVerifiedUidRule(service, setter, Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), FIREWALL_RULE_DENY);
                    foregroundLeases.remove(key);
                } catch (Throwable failure) {
                    // Retain the expired lease and schedule a bounded restoration retry.
                    logW("Foreground lease restoration pending: " + failure);
                }
            }
            scheduleLeaseExpiryLocked();
        }
    }

    public static String finishForegroundLeases() {
        expireForegroundLeases(true);
        synchronized (RULE_LOCK) {
            return foregroundLeases.isEmpty() ? "OK" : "Error: previous helper still has pending foreground restoration";
        }
    }

    public static String firewallSnapshot() { return firewallSnapshot(true); }

    private static String firewallSnapshot(boolean allowPrivilegedReadback) {
        Process process = null;
        try {
            requireFirewallPlatform();
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "5", "connectivity", "trafficcontroller")
                    .redirectErrorStream(true).start();
            final Process child = process;
            final StringBuilder output = new StringBuilder();
            final AtomicBoolean truncated = new AtomicBoolean();
            final AtomicBoolean readFailed = new AtomicBoolean();
            Thread reader = new Thread(() -> {
                try (BufferedReader input = new BufferedReader(new InputStreamReader(child.getInputStream()))) {
                    String line;
                    while ((line = input.readLine()) != null) {
                        if (output.length() + line.length() + 1 > 1024 * 1024) {
                            truncated.set(true);
                            // Continue draining stdout so a large dump cannot deadlock the child.
                            continue;
                        }
                        if (truncated.get()) continue;
                        output.append(line).append('\n');
                    }
                } catch (Exception e) { readFailed.set(true); }
            }, "hail-firewall-snapshot");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(6, TimeUnit.SECONDS)) throw new IllegalStateException("Firewall snapshot timed out [SNAPSHOT_TIMEOUT]");
            reader.join(1000);
            if (reader.isAlive() || readFailed.get()) {
                return "Error: incomplete firewall snapshot [SNAPSHOT_READ_INCOMPLETE]";
            }
            // dumpsys can print permission/timeout diagnostics even when its exit code is zero.
            String dump = output.toString();
            String failure = snapshotTransportError(dump);
            if (failure != null) return failure;
            if (truncated.get()) return "Error: firewall snapshot exceeded output limit [SNAPSHOT_TOO_LARGE]";
            if (process.exitValue() != 0) return "Error: firewall snapshot process failed [SNAPSHOT_PROCESS_EXIT]";
            return normalizeTrafficSnapshot(dump, android.os.Build.VERSION.SDK_INT,
                    allowPrivilegedReadback ? SystemDaemon::readSnapshotUidRule : null);
        } catch (Throwable t) {
            return "Error (code 1): " + t;
        } finally {
            if (process != null) process.destroy();
        }
    }

    // Never include raw dumps, UIDs, PIDs, package names or interface names in a diagnostic error.
    private static String snapshotTransportError(String dump) {
        for (String raw : dump.split("\\n")) {
            String line = raw.trim().toLowerCase(Locale.ROOT);
            if (line.startsWith("permission denial:") || line.startsWith("permission denied")
                    || line.startsWith("securityexception:") || line.startsWith("java.lang.securityexception:")) {
                return "Error: firewall snapshot permission denied [SNAPSHOT_PERMISSION]";
            }
            if (line.startsWith("*** service") && (line.contains("timed out") || line.contains("dump timeout"))
                    || line.startsWith("dumpsys:") && line.contains("timed out")) {
                return "Error: firewall snapshot timed out [SNAPSHOT_TIMEOUT]";
            }
            if (line.startsWith("can't find service:") || line.startsWith("cannot find service:")) {
                return "Error: connectivity service unavailable [SNAPSHOT_SERVICE_MISSING]";
            }
        }
        return null;
    }

    private static final Set<String> OWNER_MATCH_FLAGS = new HashSet<>(Arrays.asList(
            "HAPPY_BOX_MATCH", "PENALTY_BOX_MATCH", "PENALTY_BOX_USER_MATCH", "PENALTY_BOX_ADMIN_MATCH",
            "DOZABLE_MATCH", "STANDBY_MATCH", "POWERSAVE_MATCH", "RESTRICTED_MATCH",
            "LOW_POWER_STANDBY_MATCH", "IIF_MATCH", "LOCKDOWN_VPN_MATCH", "OEM_DENY_1_MATCH",
            "OEM_DENY_2_MATCH", "OEM_DENY_3_MATCH", "BACKGROUND_MATCH", "NO_MATCH"));

    // The Java AOSP formatter emits the remaining bitmap as UNKNOWN_MATCH(n)
    // after subtracting all recognized match bits. Bits 0..13 are allocated
    // by AOSP through Android 15/16 (including both chains Hail uses).
    private static final long KNOWN_MATCH_MASK = 0x3fffL;
    private static final java.util.regex.Pattern RESIDUAL_MATCH =
            java.util.regex.Pattern.compile("UNKNOWN_MATCH\\(([0-9]{1,10})\\)");
    private static final java.util.regex.Pattern NATIVE_UNKNOWN =
            java.util.regex.Pattern.compile("Unknown match: ([0-9]{1,10})(?: [a-zA-Z0-9_.:@-]+)?");
    private static final java.util.regex.Pattern NAMED_MATCH =
            java.util.regex.Pattern.compile("[A-Z][A-Z0-9_]{0,63}_MATCH");

    // Alternative row layouts are explicit, anchored and restricted to one
    // decimal UID. They are compatibility candidates, not proof of OEM layout.
    private static final java.util.regex.Pattern OWNER_ROW_PLAIN =
            java.util.regex.Pattern.compile("([0-9]{1,10})(?:\\s+(.+))?");
    private static final java.util.regex.Pattern OWNER_ROW_SEPARATED =
            java.util.regex.Pattern.compile("([0-9]{1,10})\\s*[:|]\\s*(.*)");
    private static final java.util.regex.Pattern OWNER_ROW_LABELED =
            java.util.regex.Pattern.compile("(?i:uid)(?:\\s*[:=]\\s*|\\s+)([0-9]{1,10})(?:(?:\\s*[,|:]\\s*|\\s+)(.*))?");
    // Explicit alternate renderings of a single numeric key. Require full
    // readback on these layouts; never use a substring search for a UID.
    private static final String OWNER_UID_TOKEN = "(?:[0-9]{1,10}|0[xX][0-9a-fA-F]{1,8})";
    private static final java.util.regex.Pattern OWNER_ROW_KEY_VALUE =
            java.util.regex.Pattern.compile("(?i:key)\\s*[:=]\\s*(" + OWNER_UID_TOKEN
                    + ")\\s*(?:,\\s*|->\\s*|\\s+)(?i:value)\\s*[:=]\\s*(.+)");
    private static final java.util.regex.Pattern OWNER_ROW_WRAPPED =
            java.util.regex.Pattern.compile("(?:(?i:uid)\\s*)?\\[\\s*(" + OWNER_UID_TOKEN
                    + ")\\s*\\](?:\\s*(?:[:=]|->)\\s*|\\s+)(.+)");
    private static final java.util.regex.Pattern OWNER_ROW_HEX =
            java.util.regex.Pattern.compile("(?:(?i:uid)\\s*[:=]\\s*)?(0[xX][0-9a-fA-F]{1,8})"
                    + "(?:\\s*(?:[:=]|->|,)\\s*|\\s+)(.+)");
    private static final java.util.regex.Pattern OWNER_STRUCT_IIF_FIRST =
            java.util.regex.Pattern.compile("\\{\\s*(?i:iif)\\s*[:=]\\s*([0-9]{1,10})\\s*,\\s*"
                    + "(?i:rule)\\s*[:=]\\s*(" + OWNER_UID_TOKEN + ")\\s*\\}");
    private static final java.util.regex.Pattern OWNER_STRUCT_RULE_FIRST =
            java.util.regex.Pattern.compile("\\{\\s*(?i:rule)\\s*[:=]\\s*(" + OWNER_UID_TOKEN
                    + ")\\s*,\\s*(?i:iif)\\s*[:=]\\s*([0-9]{1,10})\\s*\\}");

    // BpfDump prints a map heading followed by indented entries. The
    // permission map is the canonical successor, but OEMs can reorder maps
    // or insert peers. Do not parse a sibling's rows as owner-map UIDs.
    private static final java.util.regex.Pattern OWNER_MAP_HEADING =
            java.util.regex.Pattern.compile("([sm])UidOwnerMap\\s*:");
    private static final java.util.regex.Pattern PERMISSION_MAP_HEADING =
            java.util.regex.Pattern.compile("([sm])UidPermissionMap\\s*:");
    private static final java.util.regex.Pattern PEER_MAP_HEADING =
            java.util.regex.Pattern.compile("([sm])([A-Z][A-Za-z0-9_]{0,63}Map|PrivilegedUser)"
                    + "(?: \\(default is true meaning global\\))?\\s*:");
    private static final Set<String> KNOWN_PEER_MAPS = new HashSet<>(Arrays.asList(
            "UidPermissionMap", "IngressDiscardMap", "LocalNetAccessMap", "LocalNetBlockedUidMap",
            "CookieTagMap", "UidCounterSetMap", "AppUidStatsMap", "IfaceIndexNameMap",
            "IfaceStatsMap", "ConfigurationMap", "PrivilegedUser"));

    private static int mapIndent(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') count++;
        // Alternative framing must have a reliable indentation, not a tab or
        // control character whose display column is ambiguous.
        if (count < line.length() && line.charAt(count) <= ' ') return -1;
        return count;
    }

    private static boolean suspiciousOwnerPeer(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("owner") || lower.contains("firewall") || lower.contains("uidrule")
                || lower.contains("match") || lower.contains("deny") || lower.contains("block");
    }

    private static final java.util.regex.Pattern OWNER_ROW_HEADER =
            java.util.regex.Pattern.compile("(?i:uid(?:\\s+|\\s*\\|\\s*)(?:matches?|rules?|flags)(?:(?:\\s+|\\s*\\|\\s*)(?:iif|interface))?)");
    private static final java.util.regex.Pattern OWNER_PAYLOAD_LABEL =
            java.util.regex.Pattern.compile("(?i:^(?:rule|matches?|flags)\\s*[:=]\\s*)");
    private static final java.util.regex.Pattern OWNER_ROW_BITMAP =
            java.util.regex.Pattern.compile("(0[xX][0-9a-fA-F]{1,8}|[0-9]{1,10})(?:(?:\\s*,\\s*|\\s+)(?i:iif)\\s*[:=]\\s*([0-9]{1,10}))?");
    private static final java.util.regex.Pattern OWNER_ROW_INTERFACE =
            java.util.regex.Pattern.compile("(?i:iif)[:=]([0-9]{1,10})");

    private static long parseOwnerBitmap(String value) {
        long bits = value.startsWith("0x") || value.startsWith("0X")
                ? Long.parseLong(value.substring(2), 16) : Long.parseLong(value);
        return bits <= 0xffffffffL ? bits : -1;
    }

    private static String rowFailure(String detail, String category) {
        return formatFailure(detail + " [SNAPSHOT_MAP_ROW] [" + category + "]");
    }

    /**
     * Fixed-vocabulary fingerprint of the rejected prefix, not its text.
     * Never include a UID, token, hash of a UID, interface or package name.
     */
    private static String ownerRowShape(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.matches("^key(?:\\b|[:=]).*")) return "SNAPSHOT_UID_SHAPE_KEY";
        if (lower.matches("^uid(?:\\b|[:=\\[]).*")) return "SNAPSHOT_UID_SHAPE_LABEL";
        if (line.startsWith("[") || line.startsWith("(") || line.startsWith("{"))
            return "SNAPSHOT_UID_SHAPE_BRACKET";
        if (lower.startsWith("0x")) return "SNAPSHOT_UID_SHAPE_HEX";
        if (line.startsWith("-") || line.startsWith("+")) return "SNAPSHOT_UID_SHAPE_SIGNED";
        if (!line.isEmpty() && Character.isDigit(line.charAt(0))) return "SNAPSHOT_UID_SHAPE_NUMERIC";
        if (lower.matches("^[a-z][a-z0-9_]*map\\s*:.*")) return "SNAPSHOT_UID_SHAPE_MAP_HEADER";
        if (lower.matches("^u[0-9]+[a-z][0-9]+.*")) return "SNAPSHOT_UID_SHAPE_ANDROID_NAME";
        return "SNAPSHOT_UID_SHAPE_OTHER";
    }

    /** Read-only callback: 0 = default/allow, 2 = deny. Never writes a rule. */
    public interface SnapshotRuleReader {
        int read(int chain, int uid) throws Exception;
    }

    private static long residualBits(String token) {
        java.util.regex.Matcher matcher = RESIDUAL_MATCH.matcher(token);
        if (!matcher.matches()) return -1;
        long bits = Long.parseLong(matcher.group(1));
        return bits > 0 && bits <= 0xffffffffL && (bits & KNOWN_MATCH_MASK) == 0 ? bits : -1;
    }

    private static boolean configurationDescriptionValid(String description) {
        if (description.isEmpty()) return true;
        java.util.regex.Matcher nativeUnknown = NATIVE_UNKNOWN.matcher(description);
        if (nativeUnknown.matches()) {
            long bits = Long.parseLong(nativeUnknown.group(1));
            return bits > 0 && bits <= 0xffffffffL;
        }
        for (String token : description.split("\\s+")) {
            if (!OWNER_MATCH_FLAGS.contains(token) && residualBits(token) < 0
                    && !NAMED_MATCH.matcher(token).matches()) return false;
        }
        return true;
    }

    private static String formatFailure(String detail) {
        return "Error: " + detail + " [SNAPSHOT_MAP_FORMAT]";
    }

    /** Unlike mutation validation, a read-only inventory must include core/foreign UIDs. */
    private static int readSnapshotUidRule(int chain, int uid) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 35 || uid < 0
                || (chain != FIREWALL_CHAIN_OEM_DENY_3 && chain != FIREWALL_CHAIN_METERED_DENY_ADMIN)) {
            throw new IllegalArgumentException("Unsupported snapshot readback");
        }
        Object service = connectivityService();
        if (service == null) throw new IllegalStateException("Connectivity service unavailable");
        int result = ((Number) Class.forName("android.net.IConnectivityManager")
                .getMethod("getUidFirewallRule", int.class, int.class)
                .invoke(service, chain, uid)).intValue();
        if (result == 0 || result == 1) return 0;
        if (result == FIREWALL_RULE_DENY) return result;
        throw new IllegalStateException("Unexpected firewall rule");
    }

    /** Strict parsing without a privileged readback callback, also used by host unit tests. */
    public static String normalizeTrafficSnapshot(String dump, int sdk) {
        return normalizeTrafficSnapshot(dump, sdk, null);
    }

    /**
     * A complete, well-framed owner map is mandatory. Unknown OEM match names
     * and native unknown summaries are never treated as absent denies: on
     * Android 15+ verify both target chains for each ambiguous UID using the
     * privileged getter. Pre-35 metered readback depends on this snapshot, so
     * no recursive fallback is allowed there.
     */
    public static String normalizeTrafficSnapshot(String dump, int sdk, SnapshotRuleReader reader) {
        String failure = snapshotTransportError(dump);
        if (failure != null) return failure;
        Long configuration = null;
        String ownerPrefix = null;
        boolean inMap = false;
        boolean complete = false;
        boolean headerSeen = false;
        int ownerIndent = -1;
        boolean nestedOwnerRows = true;
        boolean closedByPeer = false;
        boolean provisionalPeer = false;
        boolean permissionAfterOwner = false;
        Set<Integer> seenUids = new HashSet<>();
        Set<String> entries = new java.util.TreeSet<>();
        Map<Integer, Set<String>> ambiguous = new LinkedHashMap<>();
        Map<Integer, Long> explicitBitmaps = new LinkedHashMap<>();
        for (String raw : dump.split("\\n")) {
            // Normalize only Unicode horizontal space separators. Do not remove
            // control characters or join lines, which could hide a malformed row.
            String spaced = raw.replaceAll("\\p{Zs}", " ");
            String line = spaced.trim();
            int indent = mapIndent(spaced);
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("failed to read ownermatch configuration:")
                    || lower.startsWith("mconfigurationmap read ownermatch configure failed")) {
                return "Error: firewall configuration read failed [SNAPSHOT_CONFIG_READ]";
            }
            if (line.startsWith("current ownerMatch configuration:")) {
                if (configuration != null || ownerPrefix != null) {
                    return "Error: ambiguous firewall configuration [SNAPSHOT_DUPLICATE_CONFIG]";
                }
                String[] fields = line.substring(line.indexOf(':') + 1).trim().split("\\s+", 2);
                try {
                    configuration = Long.parseLong(fields[0]);
                    if (!fields[0].matches("[0-9]{1,10}") || configuration < 0 || configuration > 0xffffffffL
                            || (fields.length == 2 && !configurationDescriptionValid(fields[1]))) {
                        return "Error: unknown firewall configuration [SNAPSHOT_CONFIG_FORMAT]";
                    }
                } catch (NumberFormatException e) {
                    return "Error: unknown firewall configuration [SNAPSHOT_CONFIG_FORMAT]";
                }
            }
            java.util.regex.Matcher ownerHeading = OWNER_MAP_HEADING.matcher(line);
            if (ownerHeading.matches()) {
                if (ownerPrefix != null || configuration == null) {
                    return "Error: ambiguous firewall owner map [SNAPSHOT_DUPLICATE_OR_UNORDERED_MAP]";
                }
                ownerPrefix = ownerHeading.group(1);
                ownerIndent = indent;
                inMap = true;
                continue;
            }
            java.util.regex.Matcher permissionHeading = PERMISSION_MAP_HEADING.matcher(line);
            if (permissionHeading.matches()) {
                if (inMap) {
                    if (!ownerPrefix.equals(permissionHeading.group(1))) {
                        return formatFailure("Mismatched owner-map terminator [SNAPSHOT_MAP_TERMINATOR]");
                    }
                    complete = true;
                    permissionAfterOwner = true;
                    inMap = false;
                    continue;
                }
                if (complete) {
                    if (!closedByPeer || permissionAfterOwner || !ownerPrefix.equals(permissionHeading.group(1))
                            || indent != ownerIndent) {
                        return formatFailure("Repeated or mismatched owner-map terminator [SNAPSHOT_MAP_TERMINATOR]");
                    }
                    permissionAfterOwner = true;
                    provisionalPeer = false;
                    continue;
                }
                // A permission map before the owner map is not its terminator.
                continue;
            }

            java.util.regex.Matcher peer = PEER_MAP_HEADING.matcher(line);
            if (inMap && peer.matches()) {
                boolean known = KNOWN_PEER_MAPS.contains(peer.group(2));
                if (!ownerPrefix.equals(peer.group(1)) || ownerIndent < 0 || indent != ownerIndent
                        || !nestedOwnerRows || seenUids.isEmpty()) {
                    return rowFailure("Unverified peer-map boundary [SNAPSHOT_UID_SHAPE_MAP_HEADER] [SNAPSHOT_MAP_PEER_UNFRAMED]",
                            "SNAPSHOT_ROW_UID_SYNTAX");
                }
                if (!known && suspiciousOwnerPeer(peer.group(2))) {
                    return rowFailure("Possible additional owner-rule map [SNAPSHOT_UID_SHAPE_MAP_HEADER] [SNAPSHOT_MAP_PEER_UNKNOWN]",
                            "SNAPSHOT_ROW_UID_SYNTAX");
                }
                // Known non-owner maps may follow the owner inventory directly.
                // An unfamiliar peer is only provisional until a known sibling
                // at the same level corroborates the section boundary.
                closedByPeer = true;
                provisionalPeer = !known;
                complete = true;
                inMap = false;
                continue;
            }
            if (closedByPeer && !line.isEmpty()) {
                // Alternative closure cannot hide a dump error or a second
                // owner/rule map. Never read ambiguous UIDs before validating
                // the entire capture and corroborating unfamiliar headers.
                if (lower.contains("end with error") || lower.contains("entry is deleted while dumping")
                        || lower.contains("permission denied") || lower.contains("permission denial")) {
                    return "Error: map dump failed after alternate owner boundary [SNAPSHOT_MAP_READ]";
                }
                if (peer.matches() && indent == ownerIndent) {
                    if (!ownerPrefix.equals(peer.group(1))) {
                        return formatFailure("Mixed map prefixes after owner inventory [SNAPSHOT_MAP_TERMINATOR]");
                    }
                    boolean known = KNOWN_PEER_MAPS.contains(peer.group(2));
                    if (!known && suspiciousOwnerPeer(peer.group(2))) {
                        return formatFailure("Possible additional owner-rule map [SNAPSHOT_MAP_PEER_UNKNOWN]");
                    }
                    if (known) provisionalPeer = false;
                } else {
                    if (provisionalPeer && (indent < 0 || indent <= ownerIndent)) {
                        return formatFailure("Uncorroborated peer-map framing [SNAPSHOT_MAP_PEER_UNFRAMED]");
                    }
                    // An unknown sibling is not permission to ignore owner-rule
                    // records. A dedented numeric record also breaks framing.
                    boolean ownerLike = line.matches(".*\\b[A-Z][A-Z0-9_]*_MATCH\\b.*")
                            || lower.matches(".*\\b(?:rule|matches?|flags)\\s*[:=].*");
                    boolean dedentedUid = (indent < 0 || indent <= ownerIndent)
                            && (lower.matches("^(?:[0-9]|0x|uid\\b|key\\b).*")
                                || line.startsWith("[") || line.startsWith("{"));
                    if ((provisionalPeer && ownerLike) || dedentedUid) {
                        return formatFailure("Owner-like record outside verified inventory [SNAPSHOT_MAP_PEER_UNFRAMED]");
                    }
                }
                continue;
            }
            if (!inMap || line.isEmpty()) continue;
            if (indent < 0 || indent <= ownerIndent) nestedOwnerRows = false;
            if (lower.contains("permission denied") || lower.contains("permission denial")) {
                return "Error: firewall owner map permission denied [SNAPSHOT_PERMISSION]";
            }
            if (lower.contains("entry is deleted while dumping")) {
                return "Error: firewall owner map changed while reading [SNAPSHOT_MAP_CHANGED]";
            }
            if (lower.contains("end with error")) {
                return "Error: firewall owner map read failed [SNAPSHOT_MAP_READ]";
            }
            if (OWNER_ROW_HEADER.matcher(line).matches()) {
                if (headerSeen || !seenUids.isEmpty()) {
                    return rowFailure("Unexpected owner-map column header", "SNAPSHOT_ROW_HEADER");
                }
                headerSeen = true;
                continue;
            }

            // Only explicit single-UID layouts are accepted. Unknown rows are
            // never skipped, split into guessed UIDs or treated as empty maps.
            java.util.regex.Matcher row = OWNER_ROW_KEY_VALUE.matcher(line);
            boolean alternative = row.matches();
            if (!alternative) {
                row = OWNER_ROW_WRAPPED.matcher(line);
                alternative = row.matches();
            }
            if (!alternative) {
                row = OWNER_ROW_HEX.matcher(line);
                alternative = row.matches();
            }
            if (!alternative) {
                row = OWNER_ROW_LABELED.matcher(line);
                alternative = row.matches();
            }
            if (!alternative) {
                row = OWNER_ROW_SEPARATED.matcher(line);
                alternative = row.matches();
            }
            if (!alternative) {
                row = OWNER_ROW_PLAIN.matcher(line);
                if (!row.matches()) {
                    return rowFailure("Unrecognized owner-map UID syntax [" + ownerRowShape(line) + "]", "SNAPSHOT_ROW_UID_SYNTAX");
                }
            }
            long key = parseOwnerBitmap(row.group(1));
            if (key < 0 || key > Integer.MAX_VALUE) {
                return formatFailure("Invalid UID in owner map [SNAPSHOT_MAP_UID]");
            }
            int uid = (int) key;
            if (!seenUids.add(uid)) {
                return "Error: repeated UID in owner map [SNAPSHOT_MAP_CHANGED]";
            }

            String payload = row.group(2) == null ? "" : row.group(2).trim();
            // Only a fully specified two-field record can become a numeric mask.
            // Both getters must then agree with the exact documented bits.
            java.util.regex.Matcher struct = OWNER_STRUCT_IIF_FIRST.matcher(payload);
            if (alternative && struct.matches()) {
                payload = "rule=" + struct.group(2) + ", iif=" + struct.group(1);
            } else if (alternative) {
                struct = OWNER_STRUCT_RULE_FIRST.matcher(payload);
                if (struct.matches()) payload = "rule=" + struct.group(1) + ", iif=" + struct.group(2);
            }
            java.util.regex.Matcher label = OWNER_PAYLOAD_LABEL.matcher(payload);
            boolean labeledPayload = label.find();
            if (labeledPayload) payload = payload.substring(label.end()).trim();
            Set<String> flags = new HashSet<>();
            boolean needsReadback = alternative || headerSeen || labeledPayload;
            java.util.regex.Matcher bitmap = OWNER_ROW_BITMAP.matcher(payload);
            if (payload.isEmpty()) {
                // Bare UIDs also occur in native zero-bit rows. Never infer
                // absence of a deny from a missing payload on any formatter.
                if (sdk < 35 || reader == null) {
                    return rowFailure("Owner-map row has no flags; privileged readback required", "SNAPSHOT_ROW_EMPTY_PAYLOAD");
                }
                needsReadback = true;
            } else if (bitmap.matches()) {
                long bits = parseOwnerBitmap(bitmap.group(1));
                long iif = bitmap.group(2) == null ? 0 : parseOwnerBitmap(bitmap.group(2));
                if (bits < 0 || iif < 0 || (iif != 0 && (bits & (1L << 7)) == 0)) {
                    return rowFailure("Invalid owner-map numeric payload", "SNAPSHOT_ROW_BITMAP");
                }
                // Only labeled bitmaps (or explicit hexadecimal values) are
                // assumed to encode the documented AOSP bit assignments.
                if (labeledPayload || bitmap.group(1).startsWith("0x") || bitmap.group(1).startsWith("0X")) {
                    explicitBitmaps.put(uid, bits);
                }
                needsReadback = true;
            } else {
                java.util.regex.Matcher nativeUnknown = NATIVE_UNKNOWN.matcher(payload);
                if ("m".equals(ownerPrefix) && nativeUnknown.matches()) {
                    long mask = Long.parseLong(nativeUnknown.group(1));
                    if (mask <= 0 || mask > 0xffffffffL) return formatFailure("Invalid native match bitmap [SNAPSHOT_MAP_FLAGS]");
                    // Native unknown summaries may discard recognized names.
                    needsReadback = true;
                } else {
                    String[] fields = payload.split("\\s+");
                    boolean residualSeen = false;
                    for (int i = 0; i < fields.length; i++) {
                        String flag = fields[i];
                        if (RESIDUAL_MATCH.matcher(flag).matches()) {
                            if (residualSeen || residualBits(flag) < 0) {
                                return formatFailure("Invalid or overlapping residual bitmap [SNAPSHOT_MAP_FLAGS]");
                            }
                            residualSeen = true;
                            continue;
                        }
                        if (OWNER_MATCH_FLAGS.contains(flag)) {
                            if (!flags.add(flag)) return formatFailure("Repeated owner-map flag [SNAPSHOT_MAP_FLAGS]");
                            continue;
                        }
                        if (NAMED_MATCH.matcher(flag).matches()) {
                            if (!flags.add(flag)) return formatFailure("Repeated OEM match flag [SNAPSHOT_MAP_FLAGS]");
                            needsReadback = true;
                            continue;
                        }
                        // Interface suffixes are not match flags. Do not swallow lookalike
                        // flag names such as OEM_DENY_3_MATCH_FAKE as an interface.
                        if (i == fields.length - 1) {
                            java.util.regex.Matcher interfaceField = OWNER_ROW_INTERFACE.matcher(flag);
                            if (interfaceField.matches()) {
                                long index = parseOwnerBitmap(interfaceField.group(1));
                                if (index >= 0 && (index == 0 || flags.contains("IIF_MATCH"))) {
                                    needsReadback = true;
                                    continue;
                                }
                                return rowFailure("Invalid owner-map interface index", "SNAPSHOT_ROW_BITMAP");
                            }
                            if (flags.contains("IIF_MATCH")
                                    && flag.matches("[a-zA-Z0-9_.:@-]+")
                                    && !flag.toUpperCase(Locale.ROOT).contains("_MATCH")) continue;
                        }
                        return formatFailure("Unrecognized owner-map flags [SNAPSHOT_MAP_FLAGS]");
                    }
                    if (flags.contains("NO_MATCH") && (flags.size() != 1 || residualSeen)) {
                        return formatFailure("Contradictory owner-map flags [SNAPSHOT_MAP_FLAGS]");
                    }
                }
            }
            if (needsReadback) {
                if (sdk < 35 || reader == null) {
                    if (alternative || headerSeen || labeledPayload || bitmap.matches()) {
                        return rowFailure("Alternate owner-map row requires privileged readback", "SNAPSHOT_ROW_READBACK_REQUIRED");
                    }
                    return formatFailure("OEM owner-map flags require privileged readback [SNAPSHOT_MAP_FLAGS]");
                }
                if (ambiguous.size() >= 2048) {
                    return formatFailure("Too many ambiguous owner-map rows [SNAPSHOT_MAP_READBACK]");
                }
                ambiguous.put(uid, flags);
            } else {
                if (flags.contains("OEM_DENY_3_MATCH")) entries.add("9:" + uid);
                String metered = sdk >= 35 ? "PENALTY_BOX_ADMIN_MATCH" : "PENALTY_BOX_MATCH";
                if (flags.contains(metered) || (sdk < 35 && flags.contains("PENALTY_BOX_USER_MATCH"))) {
                    entries.add("12:" + uid);
                }
            }
        }
        if (configuration == null) return "Error: firewall configuration unavailable [SNAPSHOT_CONFIG_MISSING]";
        if (!complete) return "Error: complete firewall owner map unavailable [SNAPSHOT_MAP_MISSING]";
        if (provisionalPeer) {
            return rowFailure("No known sibling corroborates the alternate boundary [SNAPSHOT_UID_SHAPE_MAP_HEADER] [SNAPSHOT_MAP_PEER_UNKNOWN]",
                    "SNAPSHOT_ROW_UID_SYNTAX");
        }
        // A header alone is not a validated empty map; retain the strict
        // distinction between a genuinely empty canonical map and ambiguity.
        if (headerSeen && seenUids.isEmpty()) {
            return rowFailure("Owner-map header without rows", "SNAPSHOT_ROW_HEADER");
        }

        // No callback is invoked until the entire snapshot has been parsed. A
        // failed or contradictory getter never becomes an empty owner map.
        for (Map.Entry<Integer, Set<String>> row : ambiguous.entrySet()) {
            try {
                int uid = row.getKey();
                int chain9 = reader.read(FIREWALL_CHAIN_OEM_DENY_3, uid);
                int chain12 = reader.read(FIREWALL_CHAIN_METERED_DENY_ADMIN, uid);
                Long bits = explicitBitmaps.get(uid);
                if ((chain9 != 0 && chain9 != 2) || (chain12 != 0 && chain12 != 2)
                        || (row.getValue().contains("OEM_DENY_3_MATCH") && chain9 != 2)
                        || (row.getValue().contains("PENALTY_BOX_ADMIN_MATCH") && chain12 != 2)
                        || (row.getValue().contains("NO_MATCH") && (chain9 != 0 || chain12 != 0))
                        || (bits != null && (((bits & (1L << 11)) != 0) != (chain9 == 2)
                                || ((bits & (1L << 13)) != 0) != (chain12 == 2)))) {
                    return "Error: owner-map rule readback disagrees [SNAPSHOT_MAP_READBACK]";
                }
                if (chain9 == 2) entries.add("9:" + uid);
                if (chain12 == 2) entries.add("12:" + uid);
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (Exception e) {
                return "Error: OEM owner-map rule readback unavailable [SNAPSHOT_MAP_READBACK]";
            }
        }
        return "OK " + ((configuration & (1L << 11)) != 0 ? "1" : "0")
                + (entries.isEmpty() ? "" : ";" + String.join(";", entries));
    }

    private static String setUidFirewallRules(String encodedRules) {
        return setUidFirewallRules(encodedRules, null, 0);
    }

    /** The same bounded protocol serves Binder and the authenticated root/ADB transports. */
    public interface RuleBatchAccess {
        int read(int chain, int uid) throws Exception;
        String snapshot() throws Exception;
        /** Must not depend on the getter that failed. Production uses the strict dump parser. */
        default String independentSnapshot() throws Exception { return snapshot(); }
        void write(int chain, int uid, int rule) throws Exception;
        default void afterVerified(int chain, int uid) throws Exception { }
        default long monotonicNanos() { return System.nanoTime(); }
        default void awaitReadback(long millis) throws InterruptedException { Thread.sleep(millis); }
    }

    private static RuleBatchAccess ruleBatchAccess() throws Exception {
        requireFirewallPlatform();
        final Object service = connectivityService();
        if (service == null) throw new IllegalStateException("connectivity service unavailable");
        // Reads and legacy metered writes must not require the unrelated modern setter.
        // Resolve the actual writer only if that target needs a mutation.
        return ruleBatchAccess(service, null);
    }

    private static RuleBatchAccess ruleBatchAccess(final Object service, final Method setter) {
        return new RuleBatchAccess() {
            public int read(int chain, int uid) throws Exception { return readUidRuleDirect(service, chain, uid); }
            public String snapshot() { return firewallSnapshot(); }
            public String independentSnapshot() { return firewallSnapshot(false); }
            public void afterVerified(int chain, int uid) { foregroundLeases.remove(chain + ":" + uid); }
            public void write(int chain, int uid, int rule) throws Exception { writeUidRule(service, setter, chain, uid, rule); }
        };
    }

    private static void validateRuleBatch(int[] chains, int[] uids) {
        if (chains == null || uids == null || chains.length != uids.length || uids.length > UID_BATCH_LIMIT) {
            throw new IllegalArgumentException("Invalid UID rule batch length");
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < uids.length; i++) {
            if ((chains[i] != FIREWALL_CHAIN_OEM_DENY_3 && chains[i] != FIREWALL_CHAIN_METERED_DENY_ADMIN)
                    || uids[i] < 0 || !seen.add(chains[i] + ":" + uids[i])) {
                throw new IllegalArgumentException("Invalid or duplicate UID rule batch target");
            }
        }
    }

    private static final class BatchReadback {
        final int[] values;
        final String[] errors;
        final int[] attempts;
        long elapsedMs;
        BatchReadback(int size) {
            values = new int[size]; errors = new String[size]; attempts = new int[size];
        }
    }

    private static Set<String> meteredTargets(String snapshot) {
        if (snapshot == null) throw new IllegalStateException("Missing rule snapshot [UID_BATCH_SNAPSHOT]");
        String[] fields = snapshot.split(";", -1);
        if (!fields[0].equals("OK 0") && !fields[0].equals("OK 1")) {
            StringBuilder codes = new StringBuilder();
            java.util.regex.Matcher matches = java.util.regex.Pattern.compile("\\[SNAPSHOT_[A-Z0-9_]+\\]").matcher(snapshot);
            for (int count = 0; count < 4 && matches.find(); count++) codes.append(' ').append(matches.group());
            throw new IllegalStateException("Rule snapshot could not be verified [UID_BATCH_SNAPSHOT]" + codes);
        }
        Set<String> targets = new HashSet<>();
        for (int i = 1; i < fields.length; i++) {
            if (!fields[i].matches("(?:9|12):[0-9]+") || !targets.add(fields[i])) {
                throw new IllegalStateException("Malformed rule snapshot [UID_BATCH_SNAPSHOT]");
            }
            if (Long.parseLong(fields[i].substring(fields[i].indexOf(':') + 1)) > Integer.MAX_VALUE) {
                throw new IllegalStateException("Invalid snapshot UID [UID_BATCH_SNAPSHOT]");
            }
        }
        return targets;
    }

    private static BatchReadback readRuleBatch(int sdk, int[] chains, int[] uids, RuleBatchAccess access) {
        boolean[] requested = new boolean[uids.length];
        Arrays.fill(requested, true);
        return readRuleBatch(sdk, chains, uids, access, requested);
    }

    private static BatchReadback readRuleBatch(int sdk, int[] chains, int[] uids, RuleBatchAccess access, boolean[] requested) {
        BatchReadback result = new BatchReadback(uids.length);
        Set<String> metered = null, independent = null;
        String snapshotError = null, independentError = null;
        boolean snapshotRead = false, independentRead = false;
        for (int i = 0; i < uids.length; i++) {
            if (!requested[i]) continue;
            result.attempts[i]++;
            try {
                if (uids[i] % 100000 < 1000) {
                    throw new IllegalArgumentException("Reserved UID cannot be firewalled [UID_NOT_BLOCKABLE]");
                }
                if (chains[i] == FIREWALL_CHAIN_METERED_DENY_ADMIN && sdk < 35) {
                    if (!snapshotRead) {
                        snapshotRead = true;
                        metricSnapshots.incrementAndGet();
                        try { metered = meteredTargets(access.snapshot()); }
                        catch (Exception failure) { snapshotError = batchErrorDetail(failure); }
                    }
                    if (snapshotError != null) throw new IllegalStateException(snapshotError);
                    result.values[i] = metered.contains(chains[i] + ":" + uids[i]) ? FIREWALL_RULE_DENY : 0;
                } else {
                    try {
                        metricReads.incrementAndGet();
                        result.values[i] = access.read(chains[i], uids[i]);
                    } catch (Exception failure) {
                        if (!canUseIndependentSnapshot(failure)) throw failure;
                        if (!independentRead) {
                            independentRead = true;
                            metricSnapshots.incrementAndGet();
                            try { independent = meteredTargets(access.independentSnapshot()); }
                            catch (Exception unavailable) { independentError = batchErrorDetail(unavailable); }
                        }
                        if (independentError != null) throw new IllegalStateException(independentError);
                        result.values[i] = independent.contains(chains[i] + ":" + uids[i]) ? FIREWALL_RULE_DENY : 0;
                    }
                }
                if (result.values[i] != 0 && result.values[i] != FIREWALL_RULE_DENY) {
                    throw new IllegalStateException("Unknown firewall rule [UID_BATCH_READBACK]");
                }
            } catch (Exception failure) { result.errors[i] = batchErrorDetail(failure); }
        }
        return result;
    }

    private static long elapsedMs(long started, long now) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(now - started));
    }

    /**
     * At most four post-write observations. Retry only readable mismatches; a
     * denied/unsupported read is not evidence that the write failed. The 250 ms
     * admission budget bounds added settling work, not a platform Binder call.
     */
    private static BatchReadback verifyRuleBatch(int sdk, int[] chains, int[] uids, int[] rules,
            boolean[] eligible, RuleBatchAccess access) {
        long started = access.monotonicNanos();
        BatchReadback result = readRuleBatch(sdk, chains, uids, access, eligible);
        for (long checkpoint : READBACK_RETRY_AT_MS) {
            boolean[] pending = new boolean[uids.length];
            int count = 0;
            for (int i = 0; i < uids.length; i++) {
                pending[i] = eligible[i] && result.errors[i] == null && result.values[i] != rules[i];
                if (pending[i]) count++;
            }
            if (count == 0) break;
            long elapsed = elapsedMs(started, access.monotonicNanos());
            if (elapsed >= READBACK_ADMISSION_BUDGET_MS) break;
            try {
                long wait = checkpoint - elapsed;
                if (wait > 0) access.awaitReadback(wait);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                for (int i = 0; i < uids.length; i++) if (pending[i]) {
                    result.errors[i] = "Readback interrupted [UID_VERIFY_INTERRUPTED]";
                }
                break;
            }
            if (elapsedMs(started, access.monotonicNanos()) >= READBACK_ADMISSION_BUDGET_MS) break;
            metricRetries.addAndGet(count);
            BatchReadback retry = readRuleBatch(sdk, chains, uids, access, pending);
            for (int i = 0; i < uids.length; i++) if (pending[i]) {
                result.values[i] = retry.values[i];
                result.errors[i] = retry.errors[i];
                result.attempts[i] += retry.attempts[i];
            }
        }
        result.elapsedMs = elapsedMs(started, access.monotonicNanos());
        return result;
    }

    private static String verificationFailure(BatchReadback observed, int index, int expected) {
        String fields = "stage=VERIFY expected=" + expected
                + " observed=" + (observed.errors[index] == null ? observed.values[index] : "UNKNOWN")
                + " attempts=" + observed.attempts[index] + " elapsedMs=" + observed.elapsedMs;
        return observed.errors[index] != null
                ? fields + " [UID_RULE_UNCERTAIN]: " + observed.errors[index]
                : fields + " [UID_BATCH_READBACK]";
    }

    /** Exposed with an injected access boundary so snapshot reuse and conflicts are testable on the JVM. */
    public static String[] readUidRuleBatch(int sdk, int[] chains, int[] uids, RuleBatchAccess access) {
        validateRuleBatch(chains, uids);
        BatchReadback read = readRuleBatch(sdk, chains, uids, access);
        String[] results = new String[uids.length];
        for (int i = 0; i < uids.length; i++) results[i] = batchReply(chains[i], uids[i], read.values[i],
                read.errors[i] == null ? null : "stage=PREFLIGHT observed=UNKNOWN [UID_READBACK_UNAVAILABLE]: " + read.errors[i]);
        return results;
    }

    /** One fresh batch of expected-state checks precedes the writes; fresh post-readback verifies outcomes. */
    public static String[] applyUidRuleBatch(int sdk, int[] chains, int[] uids, int[] expected, int[] rules, RuleBatchAccess access) {
        validateRuleBatch(chains, uids);
        if (expected == null || rules == null || expected.length != uids.length || rules.length != uids.length) {
            throw new IllegalArgumentException("Invalid checked UID rule batch length");
        }
        for (int i = 0; i < uids.length; i++) {
            if ((rules[i] != 0 && rules[i] != FIREWALL_RULE_DENY) || (expected[i] != 0 && expected[i] != FIREWALL_RULE_DENY)) {
                throw new IllegalArgumentException("Unknown checked UID rule");
            }
        }
        long started = access.monotonicNanos();
        BatchReadback before = readRuleBatch(sdk, chains, uids, access);
        boolean[] eligible = new boolean[uids.length];
        String[] failures = new String[uids.length];
        for (int i = 0; i < uids.length; i++) {
            if (before.errors[i] != null) {
                failures[i] = "stage=PREFLIGHT observed=UNKNOWN [UID_READBACK_UNAVAILABLE]: " + before.errors[i];
                continue;
            }
            if (before.values[i] != expected[i]) {
                failures[i] = "stage=PREFLIGHT expected=" + expected[i] + " observed=" + before.values[i]
                        + " [UID_RULE_CONFLICT]";
                continue;
            }
            eligible[i] = true;
            try {
                if (before.values[i] != rules[i]) {
                    metricWrites.incrementAndGet();
                    access.write(chains[i], uids[i], rules[i]);
                }
            } catch (Exception failure) { failures[i] = batchErrorDetail(failure); }
        }
        BatchReadback after = verifyRuleBatch(sdk, chains, uids, rules, eligible, access);
        String[] results = new String[uids.length];
        for (int i = 0; i < uids.length; i++) {
            if (eligible[i]) {
                if (after.errors[i] == null && after.values[i] == rules[i]) {
                    try {
                        // Expiry remains intact until fresh readback confirms even an idempotent restore.
                        access.afterVerified(chains[i], uids[i]);
                        failures[i] = null;
                    } catch (Exception failure) {
                        failures[i] = "stage=LEASE_RELEASE [UID_RULE_UNCERTAIN]: " + batchErrorDetail(failure);
                    }
                } else {
                    String writeFailure = failures[i];
                    failures[i] = verificationFailure(after, i, rules[i]);
                    if (writeFailure != null) failures[i] += " [UID_WRITE_REPLY_UNCERTAIN]: " + writeFailure;
                }
            }
            (failures[i] == null ? metricVerified : metricUnverified).incrementAndGet();
            results[i] = batchReply(chains[i], uids[i], rules[i], failures[i]);
        }
        metricElapsedMs.addAndGet(elapsedMs(started, access.monotonicNanos()));
        return results;
    }

    private static String batchReply(int chain, int uid, int rule, String error) {
        return error == null ? "OK " + chain + ":" + uid + " " + rule : "Error " + chain + ":" + uid + " " + error;
    }

    private static String batchErrorDetail(Throwable failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        String detail = cause.toString().replace(';', ',').replace('\n', ' ').replace('\r', ' ');
        return detail.length() <= 400 ? detail : detail.substring(0, 400);
    }

    public static String[] getUidRules(int[] chains, int[] uids) {
        validateRuleBatch(chains, uids);
        synchronized (RULE_LOCK) {
            try { return readUidRuleBatch(android.os.Build.VERSION.SDK_INT, chains, uids, ruleBatchAccess()); }
            catch (Exception failure) {
                String[] results = new String[uids.length];
                for (int i = 0; i < uids.length; i++) results[i] = batchReply(chains[i], uids[i], 0, batchErrorDetail(failure));
                return results;
            }
        }
    }

    public static String[] setUidRulesChecked(int[] chains, int[] uids, int[] expected, int[] rules) {
        validateRuleBatch(chains, uids);
        synchronized (RULE_LOCK) {
            try { return applyUidRuleBatch(android.os.Build.VERSION.SDK_INT, chains, uids, expected, rules, ruleBatchAccess()); }
            catch (Exception failure) {
                String[] results = new String[uids.length];
                for (int i = 0; i < uids.length; i++) results[i] = batchReply(chains[i], uids[i], 0, batchErrorDetail(failure));
                return results;
            } finally {
                scheduleLeaseExpiryLocked();
            }
        }
    }

    private static String ruleBatchCommand(String encoded, boolean write) {
        try {
            String[] entries = encoded.split(",", -1);
            if (entries.length > UID_BATCH_LIMIT) throw new IllegalArgumentException("UID batch is too large");
            int[] chains = new int[entries.length], uids = new int[entries.length];
            int[] expected = new int[entries.length], rules = new int[entries.length];
            for (int i = 0; i < entries.length; i++) {
                String[] fields = entries[i].split(":", -1);
                if (fields.length != (write ? 4 : 2)) throw new IllegalArgumentException("Invalid UID batch target");
                for (String field : fields) if (!field.matches("[0-9]+")) throw new IllegalArgumentException("Invalid UID batch number");
                chains[i] = Integer.parseInt(fields[0]); uids[i] = Integer.parseInt(fields[1]);
                if (write) { expected[i] = Integer.parseInt(fields[2]); rules[i] = Integer.parseInt(fields[3]); }
            }
            return String.join(";", write ? setUidRulesChecked(chains, uids, expected, rules) : getUidRules(chains, uids));
        } catch (Exception failure) { return "Error: " + batchErrorDetail(failure); }
    }

    private static String setLeasedUidRules(String command) {
        try {
            String[] fields = command.split("\\|", 3);
            if (fields.length != 3 || !fields[0].matches("[0-9]+:[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")) {
                throw new IllegalArgumentException("Invalid foreground lease request");
            }
            return setUidFirewallRules(fields[2], fields[0], Long.parseLong(fields[1]));
        } catch (Exception failure) { return "Error: " + failure; }
    }

    private static String setUidFirewallRules(String encodedRules, String expectedTask, long expiresAt) {
        boolean temporary = expectedTask != null;
        Object service = null;
        Method setter = null;
        String setupError = null;
        try {
            service = connectivityService();
            if (service == null) {
                setupError = "Error (code 1): connectivity service unavailable";
            } else {
                setter = Class.forName("android.net.IConnectivityManager")
                        .getMethod("setUidFirewallRule", int.class, int.class, int.class);
            }
        } catch (Throwable t) {
            Throwable cause = (t.getCause() != null) ? t.getCause() : t;
            logE("could not bind IConnectivityManager", cause);
            setupError = "Error (code 1): " + cause;
        }

        StringBuilder result = new StringBuilder();
        for (String encodedRule : encodedRules.split(",")) {
            String response;
            String[] values = encodedRule.split(":");
            if (setupError != null) {
                response = setupError;
            } else if (values.length != 2 && values.length != 3) {
                response = "Error (code 22): invalid uid rule";
            } else {
                int uid = 0;
                int rule = 0;
                int chain = FIREWALL_CHAIN_OEM_DENY_3;
                boolean parsed;
                try {
                    uid = Integer.parseInt(values[0].trim());
                    rule = Integer.parseInt(values[1].trim());
                    if (values.length == 3) chain = Integer.parseInt(values[2].trim());
                    parsed = true;
                } catch (NumberFormatException e) {
                    parsed = false;
                }
                if (!parsed) {
                    response = "Error (code 22): uid and rule must be integers";
                } else {
                    try {
                        if (temporary && rule != 0) throw new IllegalArgumentException("Only allow rules can be leased");
                        if (temporary) applyForegroundLease(service, setter, chain, uid, expectedTask, expiresAt);
                        else applyUidRule(service, setter, chain, uid, rule);
                        response = "OK " + uid + " " + rule;
                    } catch (Throwable t) {
                        Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                        logE("setUidFirewallRule failed for uid " + uid, cause);
                        response = "Error (code 1): " + t;
                    }
                }
            }
            if (result.length() > 0) result.append(';');
            result.append(response.replace(';', ',').replace('\n', ' ').replace('\r', ' '));
        }
        return result.toString();
    }

    private static Object fieldValue(Object target, String name) {
        if (target == null) return null;
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    // getTasks' boolean arguments are filterOnlyVisibleRecents and keepIntentExtra.
    // Neither is appropriate here: foreground apps can be excluded from Recents.
    private static final int FOREGROUND_TASK_LIMIT = 32;

    static Object[] taskQueryArgs(Class<?>[] types, int displayId) {
        if (types.length < 1 || types.length > 4 || types[0] != int.class) return null;
        Object[] args = new Object[types.length];
        args[0] = FOREGROUND_TASK_LIMIT;
        for (int i = 1; i < types.length; i++) {
            if (i == 3 && types[i] == int.class) args[i] = displayId;
            else if (i < 3 && types[i] == boolean.class) args[i] = false;
            else return null;
        }
        return args;
    }

    /**
     * Select a focused, actually visible leaf task, not the first recent task.
     * Never infer user zero, or choose between distinct focused identities.
     * TaskInfo fields are reflected for OEM/API compatibility and host tests.
     */
    static String selectForegroundTask(List<?> tasks, int displayId) throws Exception {
        String selected = null;
        for (Object task : tasks) {
            if (task == null) continue;
            Object taskDisplay = fieldValue(task, "displayId");
            if (displayId >= 0 && !Integer.valueOf(displayId).equals(taskDisplay)) continue;
            if (!Boolean.TRUE.equals(fieldValue(task, "isFocused"))
                    || !Boolean.TRUE.equals(fieldValue(task, "isVisible"))
                    || Boolean.TRUE.equals(fieldValue(task, "isSleeping"))
                    || Boolean.TRUE.equals(fieldValue(task, "isTopActivityNoDisplay"))) continue;
            Object component = fieldValue(task, "topActivity");
            Object userId = fieldValue(task, "userId");
            if (component == null || !(userId instanceof Integer) || (Integer) userId < 0) return null;
            String packageName = (String) component.getClass().getMethod("getPackageName").invoke(component);
            if (packageName == null || !packageName.matches("android|[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")) return null;
            // A cross-profile activity may sit inside a task belonging to a different
            // user. Prefer the actual top activity's application identity when present.
            Object activityInfo = fieldValue(task, "topActivityInfo");
            Object applicationInfo = fieldValue(activityInfo, "applicationInfo");
            Object activityUid = fieldValue(applicationInfo, "uid");
            int user = (Integer) userId;
            if (activityUid instanceof Integer && (Integer) activityUid >= 0) {
                Object activityPackage = fieldValue(activityInfo, "packageName");
                if (activityPackage != null && !packageName.equals(activityPackage)) return null;
                user = (Integer) activityUid / 100000;
            }
            String candidate = user + ":" + packageName;
            if (selected != null && !selected.equals(candidate)) return null;
            selected = candidate;
        }
        return selected;
    }

    public static String foregroundTask() {
        try {
            Object binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class)
                    .invoke(null, "activity_task");
            if (binder == null) {
                return "Error (code 1): activity_task service unavailable";
            }
            Object atm = Class.forName("android.app.IActivityTaskManager$Stub")
                    .getMethod("asInterface", Class.forName("android.os.IBinder"))
                    .invoke(null, binder);
            if (atm == null) {
                return "Error (code 1): IActivityTaskManager unavailable";
            }
            Class<?> taskManager = Class.forName("android.app.IActivityTaskManager");
            // Anchor to Android's top-focused display. RootTaskInfo itself is not
            // a leaf identity: its user can be the current user rather than the
            // work-profile activity's user. On OEMs without this API, require a
            // unique focused leaf across all displays instead.
            int displayId = -1;
            try {
                Object root = taskManager.getMethod("getFocusedRootTaskInfo").invoke(atm);
                if (root == null) return "Error (code 2): no focused root task";
                Object display = fieldValue(root, "displayId");
                if (display instanceof Integer && (Integer) display >= 0) displayId = (Integer) display;
            } catch (ReflectiveOperationException | SecurityException ignored) {
                // The running-task API remains available on some OEM shell builds.
            }
            Method getTasks = null;
            for (Method method : taskManager.getMethods()) {
                if (!"getTasks".equals(method.getName()) || taskQueryArgs(method.getParameterTypes(), displayId) == null) continue;
                if (getTasks == null || method.getParameterTypes().length > getTasks.getParameterTypes().length) {
                    getTasks = method;
                }
            }
            if (getTasks == null) {
                return "Error (code 1): getTasks unavailable";
            }
            Object raw = getTasks.invoke(atm, taskQueryArgs(getTasks.getParameterTypes(), displayId));
            if (!(raw instanceof List)) return "Error (code 1): unexpected running task reply";
            String selected = selectForegroundTask((List<?>) raw, displayId);
            return selected != null ? selected : "Error (code 2): no uniquely focused visible task";
        } catch (Throwable t) {
            Throwable cause = (t.getCause() != null) ? t.getCause() : t;
            return "Error (code 1): " + cause;
        }
    }

    public interface ForegroundEmitter {
        boolean emit(String value);
    }

    private static boolean taskStackListener(IBinder listener, boolean register) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            IBinder service = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class)
                    .invoke(null, "activity_task");
            if (service == null) {
                return false;
            }
            Field codeField = Class.forName("android.app.IActivityTaskManager$Stub")
                    .getDeclaredField(register ? "TRANSACTION_registerTaskStackListener" : "TRANSACTION_unregisterTaskStackListener");
            codeField.setAccessible(true);
            int code = codeField.getInt(null);
            data.writeInterfaceToken(service.getInterfaceDescriptor());
            data.writeStrongBinder(listener);
            if (!service.transact(code, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return true;
        } catch (Throwable t) {
            logW("Task-stack listener registration=" + register + " failed: " + t);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static void watchForegroundTask(ForegroundEmitter emitter) {
        watchForegroundTask(emitter, true);
    }

    public static void watchForegroundTask(ForegroundEmitter emitter, boolean keepalive) {
        streamForegroundTask(emitter, true);
    }

    /** Read only after task-stack events. No heartbeat, package scan or usage history. */
    public static void observeForegroundTask(ForegroundEmitter emitter) {
        streamForegroundTask(emitter, false);
    }

    private static void streamForegroundTask(ForegroundEmitter emitter, boolean heartbeat) {
        final Object lock = new Object();
        final boolean[] dirty = { true };
        Binder listener = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (code >= IBinder.FIRST_CALL_TRANSACTION) {
                    synchronized (lock) {
                        dirty[0] = true;
                        lock.notifyAll();
                    }
                    return true;
                }
                return super.onTransact(code, data, reply, flags);
            }
        };
        if (!taskStackListener(listener, true)) {
            emitter.emit("Error (code 1): registerTaskStackListener rejected");
            return;
        }
        logD("Foreground watch started");

        String last = null;
        try {
        while (true) {
            synchronized (lock) {
                while (!dirty[0]) {
                    try {
                        lock.wait(heartbeat ? FG_HEARTBEAT_MS : 0L);
                        if (heartbeat) break;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                dirty[0] = false;
            }
            try {
                Thread.sleep(FG_DEBOUNCE_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            synchronized (lock) {
                dirty[0] = false;
            }
            String current = foregroundTask();
            if (current.startsWith("Error (code 1)")) {
                emitter.emit(current);
                return;
            }
            // Unknown/no-visible-task must revoke a foreground exemption too.
            if (current.startsWith("Error")) {
                if (!emitter.emit(current)) return;
                last = null;
                continue;
            }
            // A heartbeat carries the newly observed task, allowing the app to renew a
            // lease without a second periodic foreground query. The rule helper still
            // verifies the expected task immediately before and after granting access.
            if (!heartbeat && current.equals(last)) continue;
            last = current;
            boolean alive = emitter.emit(current);
            if (!alive) {
                logD("Foreground watch client disconnected");
                return;
            }
        }
        } finally {
            taskStackListener(listener, false);
        }
    }

    private static void runUidRuleServer() {
        try (
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
            PrintWriter writer = new PrintWriter(new BufferedWriter(new OutputStreamWriter(System.out)), true)
        ) {
            writer.println("READY");
            String command;
            while ((command = reader.readLine()) != null) {
                if ("exit".equals(command)) return;
                String result;
                if (command.startsWith(FW_UID_RULES_COMMAND + " ")) {
                    result = setUidFirewallRules(command.substring(FW_UID_RULES_COMMAND.length() + 1));
                } else if (command.startsWith(FW_CHAIN_COMMAND + " ")) {
                    result = setChainEnabled(command.endsWith(" 1"));
                } else if (FW_SNAPSHOT_COMMAND.equals(command)) {
                    result = firewallSnapshot();
                } else if (command.startsWith(FW_GET_COMMAND + " ")) {
                    result = readRuleCommand(command.substring(FW_GET_COMMAND.length() + 1));
                } else if (command.startsWith(FW_GET_BATCH_COMMAND + " ")) {
                    result = ruleBatchCommand(command.substring(FW_GET_BATCH_COMMAND.length() + 1), false);
                } else if (command.startsWith(FW_CHECKED_COMMAND + " ")) {
                    result = ruleBatchCommand(command.substring(FW_CHECKED_COMMAND.length() + 1), true);
                } else if ("fw-daemon-info".equals(command)) {
                    result = "OK HAIL-FIREWALL 4";
                } else if (FW_CAPABILITIES_COMMAND.equals(command)) {
                    result = firewallCapabilities();
                } else if (FW_METRICS_COMMAND.equals(command)) {
                    result = firewallVerificationMetrics();
                } else if (command.startsWith(FW_LEASE_COMMAND + " ")) {
                    result = setLeasedUidRules(command.substring(FW_LEASE_COMMAND.length() + 1));
                } else if (command.startsWith(FW_PACKAGE_COMMAND + " ")) {
                    result = resolvePackageCommand(command.substring(FW_PACKAGE_COMMAND.length() + 1));
                } else if (FW_CHAIN_GET_COMMAND.equals(command)) {
                    result = firewallChainState();
                } else if (FG_TASK_COMMAND.equals(command)) {
                    result = foregroundTask();
                } else {
                    result = "Error (code 22): unsupported command";
                }
                writer.println(result);
            }
        } catch (Exception ignored) {
        } finally {
            expireForegroundLeases(true);
        }
    }

    private static String executeCommand(String cmd) {
        logD("Executing shell command (" + cmd.length() + " characters)");
        System.out.flush();
        
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", cmd + " 2>&1");
            pb.redirectErrorStream(true);
            p = pb.start();
            
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                int totalLength = 0;
                final int MAX_OUTPUT = 1024 * 1024;
                
                while ((line = reader.readLine()) != null) {
                    if (totalLength + line.length() > MAX_OUTPUT) {
                        output.append("\n... (output truncated)");
                        break;
                    }
                    output.append(line).append("\n");
                    totalLength += line.length() + 1;
                }
            }
            
            boolean finished = p.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return "Error (code 124): Command timed out after " + COMMAND_TIMEOUT_SECONDS + " seconds";
            }
            
            int exitCode = p.exitValue();
            String result = output.toString().trim();
            
            if (exitCode != 0 && result.isEmpty()) {
                return "Error (code " + exitCode + "): Command failed with no output";
            }
            
            if (result.isEmpty()) {
                return "Command finished with exit code " + exitCode + " (No output)";
            }
            
            return result;
        } catch (Exception e) {
            logE("Execution error", e);
            return "Error: " + e.getMessage();
        } finally {
            if (p != null && p.isAlive()) {
                p.destroyForcibly();
            }
        }
    }
}
