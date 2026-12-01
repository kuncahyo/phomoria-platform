package com.phomoria.ui;

import com.phomoria.cloud.CloudPaymentService;
import com.phomoria.debug.DebugLog;

import javax.swing.*;
import java.awt.*;
import java.net.URI;
import java.text.NumberFormat;
import java.util.Locale;

public final class DokuPaymentDialog extends JDialog {
    private final Runnable paymentSuccess;
    private final JLabel message = new JLabel("Menghubungkan ke Phomoria Cloud...", SwingConstants.CENTER);
    private final JLabel amount = new JLabel(" ", SwingConstants.CENTER);
    private final JButton openCheckout = new JButton("BUKA HALAMAN PEMBAYARAN");
    private final JButton close = new JButton("TUTUP");
    private final Timer pollTimer;
    private final CloudPaymentService service = new CloudPaymentService();
    private CloudPaymentService.Payment payment;
    private boolean polling;
    private boolean closing;
    private boolean paid;
    private boolean pollFailureLogged;
    private int pollsSinceProviderRefresh;

    public DokuPaymentDialog(JFrame owner, Runnable paymentSuccess) {
        super(owner, "Pembayaran DOKU", true);
        this.paymentSuccess = paymentSuccess;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(520, 300);
        setLocationRelativeTo(owner);
        setLayout(new BorderLayout(12, 12));

        JLabel title = new JLabel("PEMBAYARAN MELALUI DOKU", SwingConstants.CENTER);
        title.setFont(new Font("SansSerif", Font.BOLD, 21));
        message.setFont(new Font("SansSerif", Font.PLAIN, 15));
        amount.setFont(new Font("SansSerif", Font.BOLD, 18));

        JPanel center = new JPanel(new GridLayout(3, 1, 8, 8));
        center.setBorder(BorderFactory.createEmptyBorder(20, 24, 12, 24));
        center.add(message);
        center.add(amount);
        openCheckout.setEnabled(false);
        center.add(openCheckout);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER));
        buttons.add(close);

        add(title, BorderLayout.NORTH);
        add(center, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);

        openCheckout.addActionListener(e -> openCheckout());
        close.addActionListener(e -> closeDialog());
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { closeDialog(); }
        });

        pollTimer = new Timer(3000, e -> pollStatus());
        beginPayment();
    }

    private void beginPayment() {
        close.setEnabled(false);
        new SwingWorker<CloudPaymentService.Payment, Void>() {
            @Override protected CloudPaymentService.Payment doInBackground() throws Exception {
                return service.createPayment();
            }

            @Override protected void done() {
                if (closing) return;
                try {
                    payment = get();
                    amount.setText("Total: " + NumberFormat.getCurrencyInstance(new Locale("id", "ID"))
                            .format(payment.amount()));
                    close.setEnabled(true);

                    if ("PAID".equalsIgnoreCase(payment.status())) {
                        paid = true;
                        closing = true;
                        dispose();
                        paymentSuccess.run();
                        return;
                    }

                    if (payment.checkoutUrl() != null && !payment.checkoutUrl().isBlank()) {
                        message.setText("Halaman pembayaran DOKU siap. Selesaikan pembayaran di browser.");
                        openCheckout.setEnabled(true);
                        openCheckout();
                    } else {
                        message.setText("Status pembuatan pembayaran sedang diverifikasi. Jangan membuat sesi baru...");
                        openCheckout.setEnabled(false);
                    }
                    pollTimer.start();
                } catch (Exception ex) {
                    showError(rootMessage(ex));
                }
            }
        }.execute();
    }

    private void openCheckout() {
        if (payment == null || payment.checkoutUrl() == null || payment.checkoutUrl().isBlank()) return;
        try {
            if (!Desktop.isDesktopSupported()) {
                throw new IllegalStateException("Browser tidak dapat dibuka otomatis pada perangkat ini.");
            }
            Desktop.getDesktop().browse(URI.create(payment.checkoutUrl()));
        } catch (Exception ex) {
            message.setText("<html><div style='text-align:center'>Gagal membuka browser. Klik tombol lagi atau hubungi admin.</div></html>");
            DebugLog.error("Could not open DOKU checkout URL.", ex);
            JOptionPane.showMessageDialog(this,
                    "Tidak dapat membuka halaman pembayaran DOKU:\n" + rootMessage(ex),
                    "DOKU", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void pollStatus() {
        if (polling || closing || payment == null) return;
        polling = true;
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                pollsSinceProviderRefresh++;
                if (pollsSinceProviderRefresh >= 20) {
                    pollsSinceProviderRefresh = 0;
                    return service.refreshStatus(payment.transactionId());
                }
                return service.checkStatus(payment.transactionId());
            }

            @Override protected void done() {
                polling = false;
                if (closing) return;
                try {
                    String status = get();
                    pollFailureLogged = false;
                    if ("PAID".equalsIgnoreCase(status)) {
                        paid = true;
                        closing = true;
                        pollTimer.stop();
                        dispose();
                        paymentSuccess.run();
                    } else if ("EXPIRED".equalsIgnoreCase(status)
                            || "CANCELLED".equalsIgnoreCase(status)
                            || "FAILED".equalsIgnoreCase(status)) {
                        pollTimer.stop();
                        showError("Transaksi DOKU berakhir dengan status: " + status);
                    } else {
                        message.setText("Menunggu konfirmasi pembayaran dari DOKU...");
                    }
                } catch (Exception ex) {
                    message.setText("Koneksi terganggu. Status pembayaran akan diperiksa kembali...");
                    if (!pollFailureLogged) {
                        DebugLog.error("DOKU payment status polling failed.", ex);
                        pollFailureLogged = true;
                    }
                }
            }
        }.execute();
    }

    private void closeDialog() {
        if (closing) return;
        if (payment != null && !paid) {
            int answer = JOptionPane.showConfirmDialog(
                    this,
                    "Menutup jendela tidak membatalkan transaksi DOKU. Transaksi dapat tetap dibayar sampai kedaluwarsa. Tutup sekarang?",
                    "Transaksi masih berjalan",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (answer != JOptionPane.YES_OPTION) return;
        }
        closing = true;
        pollTimer.stop();
        dispose();
    }

    private void showError(String text) {
        pollTimer.stop();
        message.setText("<html><div style='text-align:center'>" + escape(text) + "</div></html>");
        openCheckout.setEnabled(payment != null);
        close.setEnabled(true);
    }

    private static String rootMessage(Exception ex) {
        Throwable cause = ex;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
