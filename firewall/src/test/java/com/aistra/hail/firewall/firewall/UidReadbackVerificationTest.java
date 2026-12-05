package com.aistra.hail.firewall.firewall;

import com.aistra.hail.firewall.daemon.SystemDaemon;
import org.junit.Test;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/** Exercises state transitions and foreign-rule preservation with an injected monotonic clock. */
public class UidReadbackVerificationTest {
    private static class Access implements SystemDaemon.RuleBatchAccess {
        final Map<Integer, Integer> values = new HashMap<>();
        final Map<Integer, Integer> intended = new HashMap<>();
        final Map<Integer, Integer> reads = new HashMap<>();
        final List<Long> waits = new ArrayList<>();
        final List<Integer> written = new ArrayList<>();
        final List<Integer> verified = new ArrayList<>();
        long now;
        long settleAt;
        long postReadCost;
        int directSnapshots;
        int independentSnapshots;
        int delayedUid = -1;
        boolean throwAfterWrite;
        boolean malformedSnapshot;
        boolean interruptWait;
        Exception readFailure;
        Exception postReadFailure;
        public int read(int chain, int uid) throws Exception {
            reads.put(uid, reads.getOrDefault(uid, 0) + 1);
            if (readFailure != null) throw readFailure;
            if (intended.containsKey(uid) && postReadFailure != null) throw postReadFailure;
            if (intended.containsKey(uid)) now += postReadCost;
            return observed(uid);
        }
        private int observed(int uid) {
            return intended.containsKey(uid) && (uid != delayedUid || now >= settleAt)
                    ? intended.get(uid) : values.getOrDefault(uid, 0);
        }
        public String snapshot() { directSnapshots++; return snapshotValue(); }
        public String independentSnapshot() { independentSnapshots++; return snapshotValue(); }
        private String snapshotValue() {
            if (malformedSnapshot) return "Error: incomplete owner map [SNAPSHOT_READ_INCOMPLETE]";
            StringBuilder result = new StringBuilder("OK 1");
            for (int uid : new int[]{10001, 10002}) if (observed(uid) == 2) result.append(";9:").append(uid);
            return result.toString();
        }
        public void write(int chain, int uid, int rule) {
            written.add(uid); intended.put(uid, rule);
            if (throwAfterWrite) throw new IllegalStateException("lost mutation reply");
        }
        public void afterVerified(int chain, int uid) { verified.add(uid); }
        public long monotonicNanos() { return now * 1000000L; }
        public void awaitReadback(long millis) throws InterruptedException {
            if (interruptWait) throw new InterruptedException("verification cancelled");
            waits.add(millis); now += millis;
        }
    }

    private String[] apply(int sdk, Access access, int... uids) {
        int[] chains = new int[uids.length], rules = new int[uids.length];
        Arrays.fill(chains, 9); Arrays.fill(rules, 2);
        return SystemDaemon.applyUidRuleBatch(sdk, chains, uids, new int[uids.length], rules, access);
    }

    @Test public void successfulApi13Through16UpdatesDoNotWaitOrRewrite() {
        for (int sdk : new int[]{33, 34, 35, 36}) {
            Access access = new Access();
            assertArrayEquals(new String[]{"OK 9:10001 2", "OK 9:10002 2"}, apply(sdk, access, 10001, 10002));
            assertEquals(Arrays.asList(10001, 10002), access.written);
            assertTrue(access.waits.isEmpty());
            assertEquals(Integer.valueOf(2), access.reads.get(10001));
            assertEquals(Integer.valueOf(2), access.reads.get(10002));
        }
    }

    @Test public void onlyUnsettledTargetsAreRereadAndMutationIsNeverReplayed() {
        Access access = new Access(); access.delayedUid = 10002; access.settleAt = 75;
        assertArrayEquals(new String[]{"OK 9:10001 2", "OK 9:10002 2"}, apply(36, access, 10001, 10002));
        assertEquals(Arrays.asList(25L, 50L), access.waits);
        assertEquals(Arrays.asList(10001, 10002), access.written);
        assertEquals(Integer.valueOf(2), access.reads.get(10001));
        assertEquals(Integer.valueOf(4), access.reads.get(10002));
    }

    @Test public void lostReplyCanSettleWithoutDuplicatingTheWrite() {
        Access access = new Access(); access.throwAfterWrite = true;
        access.delayedUid = 10001; access.settleAt = 150;
        assertArrayEquals(new String[]{"OK 9:10001 2"}, apply(36, access, 10001));
        assertEquals(Arrays.asList(10001), access.written);
        assertEquals(Arrays.asList(25L, 50L, 75L), access.waits);
        assertEquals(Arrays.asList(10001), access.verified);
    }

    @Test public void persistentMismatchRetainsUnverifiedStateWithDiagnosticEvidence() {
        Access access = new Access(); access.delayedUid = 10001; access.settleAt = 1000;
        String result = apply(36, access, 10001)[0];
        assertTrue(result, result.contains("stage=VERIFY expected=2 observed=0 attempts=4 elapsedMs=150 [UID_BATCH_READBACK]"));
        assertEquals(Arrays.asList(10001), access.written);
        assertTrue(access.verified.isEmpty());
        assertEquals(150L, access.now);
    }

    @Test public void slowObservationDoesNotAdmitMoreSettlingWorkBeyondBudget() {
        Access access = new Access(); access.delayedUid = 10001; access.settleAt = 1000; access.postReadCost = 300;
        String result = apply(36, access, 10001)[0];
        assertTrue(result, result.contains("attempts=1 elapsedMs=300"));
        assertTrue(access.waits.isEmpty());
        assertEquals(Integer.valueOf(2), access.reads.get(10001));
        assertEquals(Arrays.asList(10001), access.written);
    }

    @Test public void freshForeignRuleConflictIsNotRetriedOrMutated() {
        Access access = new Access(); access.values.put(10001, 2);
        String result = apply(36, access, 10001)[0];
        assertTrue(result, result.contains("stage=PREFLIGHT expected=0 observed=2 [UID_RULE_CONFLICT]"));
        assertTrue(access.waits.isEmpty()); assertTrue(access.written.isEmpty()); assertTrue(access.verified.isEmpty());
        assertEquals(Integer.valueOf(1), access.reads.get(10001));
    }

    @Test public void compatibleGetterFailureUsesOneIndependentSnapshotPerPhase() {
        Access access = new Access(); access.readFailure = new NoSuchMethodException("getUidFirewallRule");
        assertArrayEquals(new String[]{"OK 9:10001 2", "OK 9:10002 2"}, apply(36, access, 10001, 10002));
        assertEquals(2, access.independentSnapshots); assertEquals(0, access.directSnapshots);
        assertEquals(Arrays.asList(10001, 10002), access.written);
    }

    @Test public void missingOwnerRowRequiresACompleteIndependentSnapshot() {
        Access complete = new Access(); complete.readFailure = new IllegalStateException("sUidOwnerMap does not have entry for uid");
        assertArrayEquals(new String[]{"OK 9:10001 0"}, SystemDaemon.readUidRuleBatch(36, new int[]{9}, new int[]{10001}, complete));
        assertEquals(1, complete.independentSnapshots);
        Access incomplete = new Access(); incomplete.readFailure = complete.readFailure; incomplete.malformedSnapshot = true;
        String result = apply(36, incomplete, 10001)[0];
        assertTrue(result, result.contains("[UID_READBACK_UNAVAILABLE]"));
        assertTrue(result, result.contains("[UID_BATCH_SNAPSHOT]"));
        assertTrue(result, result.contains("[SNAPSHOT_READ_INCOMPLETE]"));
        assertTrue(incomplete.written.isEmpty()); assertTrue(incomplete.verified.isEmpty());
    }

    @Test public void securityAndTransportFailuresNeverBecomeSnapshotSuccess() {
        Access access = new Access(); access.readFailure = new SecurityException("getter denied");
        String result = apply(36, access, 10001)[0];
        assertTrue(result, result.contains("[UID_READBACK_UNAVAILABLE]"));
        assertEquals(0, access.independentSnapshots); assertTrue(access.written.isEmpty()); assertTrue(access.waits.isEmpty());
        assertFalse(SystemDaemon.canUseIndependentSnapshot(new InvocationTargetException(new SecurityException("denied", new NoSuchMethodException()))));
        assertFalse(SystemDaemon.canUseIndependentSnapshot(new android.os.RemoteException("dead transport")));
        assertFalse(SystemDaemon.canUseIndependentSnapshot(new InterruptedException()));
    }

    @Test public void unreadablePostWriteDoesNotReplayOrReleaseTheRecoveryLease() {
        Access access = new Access(); access.postReadFailure = new SecurityException("getter denied after write");
        String result = apply(36, access, 10001)[0];
        assertTrue(result, result.contains("stage=VERIFY expected=2 observed=UNKNOWN attempts=1"));
        assertTrue(result, result.contains("[UID_RULE_UNCERTAIN]"));
        assertEquals(Arrays.asList(10001), access.written);
        assertTrue(access.verified.isEmpty()); assertTrue(access.waits.isEmpty());
        assertEquals(0, access.independentSnapshots);
    }

    @Test public void interruptedSettlingRetainsUncertaintyAndThreadInterruption() {
        Access access = new Access(); access.delayedUid = 10001; access.settleAt = 1000; access.interruptWait = true;
        try {
            String result = apply(36, access, 10001)[0];
            assertTrue(result, result.contains("[UID_VERIFY_INTERRUPTED]"));
            assertTrue(result, result.contains("[UID_RULE_UNCERTAIN]"));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(Arrays.asList(10001), access.written);
            assertTrue(access.verified.isEmpty());
        } finally { Thread.interrupted(); }
    }

    @Test public void unavailableChainPreflightReportsEvidenceBeforeAnyMutation() {
        final int[] writes = {0};
        SystemDaemon.ChainAccess access = new SystemDaemon.ChainAccess() {
            public boolean read() { throw new SecurityException("chain getter denied"); }
            public void write(boolean enabled) { writes[0]++; }
        };
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> SystemDaemon.setChainEnabledVerified(true, access));
        assertTrue(failure.getMessage().contains("stage=PREFLIGHT expected=1 observed=UNKNOWN attempts=1"));
        assertTrue(failure.getMessage().contains("[UID_READBACK_UNAVAILABLE]"));
        assertEquals(0, writes[0]);
    }

    @Test public void runtimeCapabilitiesReportMethodsWithoutInventingOemSupport() {
        String detected = SystemDaemon.firewallCapabilities(36, PartialContract.class);
        assertTrue(detected, detected.contains("uidReadMethod=1 uidWriteMethod=0 chainReadMethod=1 chainWriteMethod=0 meteredWriteMethod=0 boundedReadback=1"));
        assertFalse(detected.contains("SUPPORTED"));
        assertTrue(SystemDaemon.firewallVerificationMetrics().matches("OK HAIL-FIREWALL-METRICS 1 instance=[1-9][0-9]{0,17} reads=[0-9]+ snapshots=[0-9]+ writes=[0-9]+ retries=[0-9]+ verified=[0-9]+ unverified=[0-9]+ elapsedMs=[0-9]+"));
    }

    @Test public void metricsRemainCorrelatedToTheSameHelperProcess() {
        String before = SystemDaemon.firewallVerificationMetrics();
        apply(36, new Access(), 10001);
        String after = SystemDaemon.firewallVerificationMetrics();
        assertEquals(before.split(" ")[3], after.split(" ")[3]);
        assertTrue(before.split(" ")[3].startsWith("instance="));
    }

    public static class PartialContract {
        public int getUidFirewallRule(int chain, int uid) { return 0; }
        public boolean getFirewallChainEnabled(int chain) { return false; }
    }

    @Test public void chainWriteAlsoSettlesOnceAndIdempotentStateDoesNotMutate() throws Exception {
        final long[] now = {0}; final int[] reads = {0}, writes = {0}; final boolean[] requested = {false};
        SystemDaemon.ChainAccess access = new SystemDaemon.ChainAccess() {
            public boolean read() { reads[0]++; return requested[0] && now[0] >= 75; }
            public void write(boolean value) { writes[0]++; requested[0] = value; }
            public long monotonicNanos() { return now[0] * 1000000; }
            public void awaitReadback(long delay) { now[0] += delay; }
        };
        SystemDaemon.setChainEnabledVerified(true, access);
        assertEquals(1, writes[0]); assertEquals(4, reads[0]); assertEquals(75, now[0]);
        SystemDaemon.setChainEnabledVerified(true, access);
        assertEquals(1, writes[0]); assertEquals(5, reads[0]);
    }
}
