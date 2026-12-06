package com.aistra.hail.firewall.shizuku;

import com.aistra.hail.firewall.shizuku.IShizuWallForegroundListener;

interface IShizuWallUserService {
    void destroy() = 16777114;
    String setUidFirewallRule(int chain, int uid, int rule) = 1;
    String[] setUidFirewallRules(int chain, in int[] uids, in int[] rules) = 2;
    String getForegroundTask() = 3;
    void startForegroundWatch(IShizuWallForegroundListener listener) = 4;
    void stopForegroundWatch() = 5;
    String setFirewallChainEnabled(boolean enabled) = 6;
    String getUidFirewallRule(int chain, int uid) = 7;
    String getFirewallSnapshot() = 8;
    String[] setForegroundUidLeases(int chain, in int[] uids, String expectedTask, long expiresAt) = 9;
    String resolvePackageUid(int userId, String packageName) = 10;
    String getFirewallChainState() = 11;
    String finishForegroundLeases() = 12;
    String[] getUidFirewallRules(in int[] chains, in int[] uids) = 13;
    String[] setUidFirewallRulesChecked(in int[] chains, in int[] uids, in int[] expected, in int[] rules) = 14;
    String getFirewallCapabilities() = 15;
    String getFirewallVerificationMetrics() = 16;
    void startForegroundObserver(IShizuWallForegroundListener listener) = 17;
}
