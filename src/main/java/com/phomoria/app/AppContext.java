package com.phomoria.app;

import com.phomoria.cloud.CloudConfigManager;
import com.phomoria.cloud.CloudFrameSupport;
import com.phomoria.cloud.DeviceManager;
import com.phomoria.config.AppSettings;
import com.phomoria.config.SettingsStore;
import com.phomoria.effects.PhotoEffectSession;
import com.phomoria.session.PhotoSession;
import java.util.UUID;

public final class AppContext {
    private static AppSettings settings;
    private static PhotoSession session;
    private static PhotoEffectSession effectSession;
    private static String voucherAuthorizationToken = "";
    private static String pendingSessionId = "";

    private AppContext() {}

    public static void initialize() {
        CloudConfigManager.load();
        DeviceManager.load();
        settings = SettingsStore.load();

        String cloudServer = CloudConfigManager.getConfig().getServer();
        if (cloudServer != null && !cloudServer.isBlank()) {
            settings.setApiServer(cloudServer);
            SettingsStore.save(settings);
        }

        int photoCount = CloudFrameSupport.selectedPhotoCount(settings.getPhotoSlotCount());
        session = new PhotoSession(photoCount);
        pendingSessionId = session.getSessionId();
        effectSession = new PhotoEffectSession(photoCount);
    }

    public static AppSettings settings() { return settings; }

    public static void saveSettings() { SettingsStore.save(settings); }

    public static synchronized PhotoSession newSession() {
        int photoCount = CloudFrameSupport.selectedPhotoCount(settings.getPhotoSlotCount());
        session = new PhotoSession(photoCount);
        pendingSessionId = session.getSessionId();
        effectSession = new PhotoEffectSession(photoCount);
        return session;
    }

    /** Create the identity before payment so DOKU and the eventual photo session share it. */
    public static synchronized String beginNewSessionId() {
        pendingSessionId = UUID.randomUUID().toString();
        return pendingSessionId;
    }

    public static synchronized String pendingSessionId() {
        if (pendingSessionId == null || pendingSessionId.isBlank()) {
            pendingSessionId = session == null ? UUID.randomUUID().toString() : session.getSessionId();
        }
        return pendingSessionId;
    }

    /** Create the selected-frame session using the ID already sent to the payment provider. */
    public static synchronized PhotoSession startPreparedSession() {
        int photoCount = CloudFrameSupport.selectedPhotoCount(settings.getPhotoSlotCount());
        session = new PhotoSession(photoCount, pendingSessionId());
        effectSession = new PhotoEffectSession(photoCount);
        return session;
    }

    /** Restart capture after frame reselection without losing the paid/voucher session identity. */
    public static synchronized PhotoSession restartCurrentSession() {
        int photoCount = CloudFrameSupport.selectedPhotoCount(settings.getPhotoSlotCount());
        String sessionId = session == null ? pendingSessionId() : session.getSessionId();
        pendingSessionId = sessionId;
        session = new PhotoSession(photoCount, sessionId);
        effectSession = new PhotoEffectSession(photoCount);
        return session;
    }

    public static synchronized void setVoucherAuthorizationToken(String token) {
        voucherAuthorizationToken = token == null ? "" : token;
    }

    public static synchronized String voucherAuthorizationToken() { return voucherAuthorizationToken; }

    public static synchronized void clearVoucherAuthorization() { voucherAuthorizationToken = ""; }

    public static PhotoSession session() { return session; }

    public static PhotoEffectSession effectSession() {
        if (effectSession == null) {
            effectSession = new PhotoEffectSession(
                    session == null
                            ? CloudFrameSupport.selectedPhotoCount(settings.getPhotoSlotCount())
                            : session.getSlotCount()
            );
        }
        return effectSession;
    }

    public static void setEffectSession(PhotoEffectSession value) { effectSession = value; }
}
