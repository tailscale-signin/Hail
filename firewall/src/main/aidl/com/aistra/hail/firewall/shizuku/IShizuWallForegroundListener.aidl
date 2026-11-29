package com.aistra.hail.firewall.shizuku;

oneway interface IShizuWallForegroundListener {
    void onForegroundTask(String task) = 1;
}
