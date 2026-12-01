package com.phomoria.ui;

import com.phomoria.app.ApplicationFrame;
import com.phomoria.app.AppContext;
import com.phomoria.cloud.PaymentProviderService;
import com.phomoria.cloud.CloudConfigManager;
import com.phomoria.debug.DebugLog;
import com.phomoria.theme.ThemeBackgroundPanel;
import com.phomoria.theme.ThemeButton;
import com.phomoria.theme.ThemeConfig;
import com.phomoria.theme.ThemeManager;
import javax.swing.*;
import java.awt.*;

/** Start page whose background and button geometry are controlled by the external theme. */
public final class StartScreen extends JPanel {
    private final ThemeBackgroundPanel background;
    private final ThemeButton pay;
    private final ThemeButton settings;
    private final JButton voucher;

    public StartScreen(ApplicationFrame frame) {
        setLayout(new BorderLayout());
        background = new ThemeBackgroundPanel("start", 0.25f);
        background.setLayout(null);
        pay = new ThemeButton("start-payment", "BAYAR & MULAI FOTO");
        settings = new ThemeButton("start-settings", "SETTINGS");
        voucher = new JButton("GUNAKAN VOUCHER");
        voucher.setFont(new Font("SansSerif", Font.BOLD, 18));
        pay.setFont(new Font("SansSerif", Font.BOLD, 22));
        settings.setFont(new Font("SansSerif", Font.BOLD, 16));
        background.add(pay);
        background.add(settings);
        background.add(voucher);
        add(background, BorderLayout.CENTER);
        pay.addActionListener(e -> {
            AppContext.clearVoucherAuthorization();
            pay.setEnabled(false);
            new SwingWorker<String, Void>() {
                @Override protected String doInBackground() throws Exception {
                    // Legacy installations without a Cloud login retain the Midtrans default.
                    if (CloudConfigManager.getConfig().getToken().isBlank()) {
                        return "midtrans";
                    }
                    return new PaymentProviderService().getProvider();
                }

                @Override protected void done() {
                    pay.setEnabled(true);
                    try {
                        String provider = get();
                        if ("doku".equalsIgnoreCase(provider)) {
                            new DokuPaymentDialog(frame, frame::showFrameSelection).setVisible(true);
                        } else {
                            new PaymentDialog(frame, frame::showFrameSelection).setVisible(true);
                        }
                    } catch (Exception ex) {
                        DebugLog.error("Could not resolve account payment provider. Payment was not started.", ex);
                        JOptionPane.showMessageDialog(
                                frame,
                                "Tidak dapat membaca pengaturan payment gateway akun.\n"
                                        + "Pembayaran belum dimulai untuk mencegah penggunaan provider yang salah.\n\n"
                                        + rootMessage(ex),
                                "Payment Gateway",
                                JOptionPane.ERROR_MESSAGE
                        );
                    }
                }
            }.execute();
        });
        voucher.addActionListener(e -> new VoucherDialog(frame, frame::showFrameSelection).setVisible(true));
        settings.addActionListener(e -> frame.showSettings());
        background.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) { layoutThemeElements(); }
        });
        layoutThemeElements();
    }

    private static String rootMessage(Exception ex) {
        Throwable cause = ex;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private void layoutThemeElements() {
        ThemeConfig config = ThemeManager.config();
        double sx = background.getWidth() / (double) config.designWidth;
        double sy = background.getHeight() / (double) config.designHeight;
        ThemeConfig.Element p = config.elements.get("start-payment");
        ThemeConfig.Element s = config.elements.get("start-settings");
        if (p != null) pay.setBounds((int)(p.x*sx), (int)(p.y*sy), Math.max(1,(int)(p.width*sx)), Math.max(1,(int)(p.height*sy)));
        if (s != null) settings.setBounds((int)(s.x*sx), (int)(s.y*sy), Math.max(1,(int)(s.width*sx)), Math.max(1,(int)(s.height*sy)));
        if (p != null) {
            int x = (int)(p.x*sx), y = (int)(p.y*sy);
            int w = Math.max(1, (int)(p.width*sx)), h = Math.max(1, (int)(p.height*sy));
            voucher.setBounds(x, y + h + Math.max(8, (int)(12*sy)), w, Math.max(42, (int)(h*0.72)));
        }
    }
}
