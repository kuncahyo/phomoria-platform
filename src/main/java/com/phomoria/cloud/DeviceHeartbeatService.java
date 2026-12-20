package com.phomoria.cloud;

import com.phomoria.debug.DebugLog;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Keeps the Cloud device presence fresh while the desktop application is running. */
public final class DeviceHeartbeatService {
    private static final long HEARTBEAT_INTERVAL_MINUTES = 2;
    private ScheduledExecutorService scheduler;

    public synchronized void start() {
        if (scheduler != null && !scheduler.isShutdown()) return;

        CloudConfig config = CloudConfigManager.getConfig();
        if (config.getToken().isBlank()) {
            DebugLog.info("Device heartbeat not started: no authenticated cloud token.");
            return;
        }

        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "phomoria-device-heartbeat");
            thread.setDaemon(true);
            return thread;
        });

        scheduler.scheduleWithFixedDelay(() -> {
            try {
                boolean updated = new DeviceCloudService().heartbeat();
                if (updated) {
                    DebugLog.info("Device heartbeat sent successfully.");
                }
            } catch (Exception ex) {
                DebugLog.warn("Device heartbeat error: " + ex.getMessage());
            }
        }, 0, HEARTBEAT_INTERVAL_MINUTES, TimeUnit.MINUTES);
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }
}
