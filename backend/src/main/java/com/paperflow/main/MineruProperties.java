package com.paperflow.main;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("paperflow")
record MineruProperties(String mineruDeploymentVersion, String mineruInstanceId, int mineruBatchSize, int mineruInFlight,
                        Duration mineruConnectTimeout, Duration mineruPollTimeout, Duration mineruTransferTimeout) {
    MineruProperties {
        if (mineruBatchSize < 1 || mineruBatchSize > 16 || mineruInFlight < mineruBatchSize || mineruInFlight > 24) {
            throw new IllegalArgumentException("MinerU 每批文件数须为 1–16，在途上限须为 1–24 且不小于批大小");
        }
        requireTimeout(mineruConnectTimeout, Duration.ofMinutes(1));
        requireTimeout(mineruPollTimeout, Duration.ofMinutes(5));
        requireTimeout(mineruTransferTimeout, Duration.ofHours(24));
    }

    private static void requireTimeout(Duration value, Duration max) {
        if (value == null || value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException("MinerU 网络超时须在 1ms 与 " + max + " 之间");
        }
    }
}
