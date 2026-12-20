package com.phomoria.ui;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.phomoria.app.AppContext;
import com.phomoria.cloud.CloudPaymentService;
import com.phomoria.debug.DebugLog;
import com.phomoria.theme.ThemeDialogSupport;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import javax.swing.*;

public final class DokuPaymentDialog extends JDialog {
    private final Runnable paymentSuccess;
    private final JLabel qr = new JLabel("Menghubungkan ke pembayaran...", SwingConstants.CENTER);
    private final JLabel note = new JLabel("Menunggu QRIS dari DOKU", SwingConstants.CENTER);
    private final JLabel countdown = new JLabel("--:--", SwingConstants.RIGHT);
    private final JButton cancel = new JButton("BATAL");
    private final JButton voucher = new JButton("VOUCHER");
    private final Timer pollTimer;
    private final Timer countdownTimer;
    private final CloudPaymentService service = new CloudPaymentService();

    private CloudPaymentService.Payment payment;
    private boolean closing;
    private boolean creating;
    private boolean paid;
    private boolean polling;
    private boolean expirationPending;
    private boolean terminal;
    private boolean pollFailureLogged;
    private boolean voucherFallbackAllowed;
    private int remainingSeconds;
    private int pollsSinceRefresh;
    private String lastLoggedPaymentStatus = "";
    private volatile long refreshBackoffUntilNanos;
    private static final int REFRESH_EVERY_POLLS = 6;
    private static final long REFRESH_RATE_LIMIT_BACKOFF_NANOS = Duration.ofSeconds(60).toNanos();
    private Timer expiryGraceTimer;

    public DokuPaymentDialog(JFrame owner, Runnable paymentSuccess) {
        super(owner, "Pembayaran QRIS DOKU", true);
        this.paymentSuccess = paymentSuccess;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);

        JPanel content = ThemeDialogSupport.createPanel("payment-dialog");
        JLabel title = new JLabel("", SwingConstants.CENTER);
        title.setFont(new Font("SansSerif", Font.BOLD, 22));
        qr.setFont(new Font("SansSerif", Font.PLAIN, 16));
        note.setFont(new Font("SansSerif", Font.BOLD, 16));
        countdown.setFont(new Font("SansSerif", Font.BOLD, 18));
        voucher.setFont(new Font("SansSerif", Font.BOLD, 12));

        ThemeDialogSupport.add(content, "payment-dialog-title", title,
                "SCAN QR UNTUK PEMBAYARAN", 20, 12, 460, 36, true);
        ThemeDialogSupport.add(content, "payment-dialog-qr", qr,
                "QRIS", 70, 60, 360, 360, false);
        ThemeDialogSupport.add(content, "payment-dialog-countdown", countdown,
                "--:--", 360, 60, 110, 28, false);
        ThemeDialogSupport.add(content, "payment-dialog-voucher", voucher,
                "VOUCHER", 350, 385, 120, 34, true);
        ThemeDialogSupport.add(content, "payment-dialog-note", note,
                "Menunggu pembayaran", 20, 450, 460, 48, false);
        ThemeDialogSupport.add(content, "payment-dialog-cancel", cancel,
                "BATAL", 180, 510, 140, 36, true);

        voucher.setFocusable(false);
        voucher.setEnabled(false);
        setContentPane(content);
        pack();
        setLocationRelativeTo(owner);

        cancel.addActionListener(e -> closeDialog());
        voucher.addActionListener(e -> openVoucherDialog(owner));
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { closeDialog(); }
        });

        pollTimer = new Timer(2500, e -> pollStatus());
        countdownTimer = new Timer(1000, e -> handleCountdownTick());
        beginPayment();
    }

    private void beginPayment() {
        creating = true;
        cancel.setEnabled(false);
        new SwingWorker<CloudPaymentService.Payment, Void>() {
            @Override protected CloudPaymentService.Payment doInBackground() throws Exception {
                return service.createPayment();
            }

            @Override protected void done() {
                creating = false;
                if (closing) return;
                try {
                    payment = get();
                    DebugLog.info("DOKU payment created. transaction=" + maskTransactionId(payment.transactionId())
                            + ", amount=" + payment.amount() + ", status=" + payment.status()
                            + ", qrAvailable=" + !payment.qrContent().isBlank()
                            + ", expiresAt=" + payment.expiresAt());
                    lastLoggedPaymentStatus = payment.status() == null ? "" : payment.status();
                    String totalText = java.text.NumberFormat
                            .getCurrencyInstance(new java.util.Locale("id", "ID"))
                            .format(payment.amount());
                    note.setText("Total: " + totalText + "  •  Scan QRIS untuk membayar");

                    if ("PAID".equalsIgnoreCase(payment.status())) {
                        completePayment();
                        return;
                    }

                    if (!payment.qrContent().isBlank()) {
                        showQr(payment.qrContent());
                        voucher.setEnabled(true);
                        cancel.setEnabled(true);
                        remainingSeconds = calculateRemainingSeconds(payment.expiresAt());
                        updateCountdown();
                        countdownTimer.start();
                    } else {
                        qr.setText("QRIS BELUM TERSEDIA");
                        note.setText("Status pembuatan QRIS belum dapat dipastikan. Sistem akan memeriksa transaksi yang sama; jangan membuat sesi pembayaran baru.");
                        cancel.setEnabled(true);
                    }
                    pollTimer.start();
                } catch (Exception ex) {
                    DebugLog.error("DOKU payment creation failed.", ex);
                    String error = rootMessage(ex);
                    if (error.contains("status EXPIRED") || error.contains("status CANCELLED")) {
                        AppContext.beginNewSessionId();
                        note.setText("Transaksi sebelumnya sudah berakhir. Silakan mulai pembayaran baru.");
                    } else {
                        note.setText("<html><div style='text-align:center'>" + escape(error) + "</div></html>");
                    }
                    qr.setText("QRIS TIDAK DAPAT DIBUAT");
                    cancel.setText("TUTUP");
                    cancel.setEnabled(true);
                    voucherFallbackAllowed = isDefinitiveNoTransactionRejection(ex);
                    voucher.setEnabled(voucherFallbackAllowed);
                    if (voucherFallbackAllowed) {
                        note.setText("<html><div style='text-align:center'>"
                                + escape(error)
                                + "<br><br>Gunakan voucher jika tersedia, atau pilih Midtrans melalui pengaturan provider.</div></html>");
                    }
                }
            }
        }.execute();
    }

    private void showQr(String content) throws WriterException {
        Map<EncodeHintType, Object> hints = Map.of(EncodeHintType.MARGIN, 1);
        var matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 340, 340, hints);
        BufferedImage image = MatrixToImageWriter.toBufferedImage(matrix);
        qr.setText(null);
        qr.setIcon(new ImageIcon(image));
    }

    private int calculateRemainingSeconds(String expiresAt) {
        if (expiresAt == null || expiresAt.isBlank()) return 15 * 60;
        try {
            Instant expiry = OffsetDateTime.parse(expiresAt).toInstant();
            return (int) Math.max(1, Duration.between(Instant.now(), expiry).getSeconds());
        } catch (RuntimeException ex) {
            return 15 * 60;
        }
    }

    private void openVoucherDialog(JFrame owner) {
        if (closing || paid) return;

        // HTTP 422 from the create endpoint is returned before a payment
        // transaction is persisted, so there is no DOKU QR to expire.
        if (payment == null) {
            if (!voucherFallbackAllowed) return;
            closing = true;
            stopTimers();
            dispose();
            new VoucherDialog(owner, paymentSuccess).setVisible(true);
            return;
        }

        voucher.setEnabled(false);
        cancel.setEnabled(false);
        pollTimer.stop();
        countdownTimer.stop();
        note.setText("Membatalkan QRIS DOKU sebelum memeriksa voucher...");

        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                try {
                    service.cancelPayment(payment.transactionId());
                    return "CANCELLED";
                } catch (Exception cancelError) {
                    String latest = service.checkStatus(payment.transactionId());
                    if ("PAID".equalsIgnoreCase(latest)) return "PAID";
                    if ("CANCELLED".equalsIgnoreCase(latest) || "FAILED".equalsIgnoreCase(latest)) return latest;
                    throw cancelError;
                }
            }

            @Override protected void done() {
                if (closing) return;
                try {
                    String status = get();
                    if ("PAID".equalsIgnoreCase(status)) {
                        completePayment();
                        return;
                    }

                    // A new session ID is allocated only after DOKU confirms that the
                    // old QR is terminal. Voucher authorization will bind to this new ID.
                    terminal = true;
                    closing = true;
                    stopTimers();
                    AppContext.beginNewSessionId();
                    dispose();
                    new VoucherDialog(owner, paymentSuccess).setVisible(true);
                } catch (Exception ex) {
                    voucher.setEnabled(true);
                    cancel.setEnabled(true);
                    if (!expirationPending) countdownTimer.start();
                    pollTimer.start();
                    note.setText("DOKU belum mengonfirmasi pembatalan QRIS. Voucher belum dapat digunakan.");
                    DebugLog.error("Could not expire DOKU QRIS before voucher authorization.", ex);
                    JOptionPane.showMessageDialog(DokuPaymentDialog.this,
                            "QRIS belum berhasil dibatalkan di DOKU. Voucher belum dibuka agar tidak terjadi dua pembayaran aktif.\n\n"
                                    + rootMessage(ex),
                            "Pembatalan QRIS", JOptionPane.WARNING_MESSAGE);
                }
            }
        }.execute();
    }

    private void pollStatus() {
        if (polling || closing || payment == null) return;
        polling = true;
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                // Keep inexpensive local status checks frequent, but call the provider
                // refresh endpoint less often to stay comfortably below Cloud's throttle.
                if (System.nanoTime() < refreshBackoffUntilNanos) {
                    return service.checkStatus(payment.transactionId());
                }

                pollsSinceRefresh++;
                if (pollsSinceRefresh >= REFRESH_EVERY_POLLS) {
                    pollsSinceRefresh = 0;
                    long startedNanos = System.nanoTime();
                    String transaction = maskTransactionId(payment.transactionId());
                    DebugLog.info("DOKU provider refresh requested. transaction=" + transaction);
                    try {
                        String status = service.refreshStatus(payment.transactionId());
                        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
                        DebugLog.info("DOKU provider refresh completed. transaction=" + transaction
                                + ", status=" + status + ", elapsedMs=" + elapsedMs);
                        return status;
                    } catch (Exception ex) {
                        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
                        CloudPaymentService.ApiException apiException = findApiException(ex);
                        DebugLog.warn("DOKU provider refresh failed. transaction=" + transaction
                                + ", httpStatus=" + (apiException == null ? "unknown" : apiException.getStatusCode())
                                + ", elapsedMs=" + elapsedMs + ", message=" + rootMessage(ex));
                        throw ex;
                    }
                }
                return service.checkStatus(payment.transactionId());
            }

            @Override protected void done() {
                polling = false;
                if (closing) return;
                try {
                    String status = get();
                    pollFailureLogged = false;
                    if (status != null && !status.equalsIgnoreCase(lastLoggedPaymentStatus)) {
                        DebugLog.info("DOKU payment status changed. transaction="
                                + maskTransactionId(payment.transactionId())
                                + ", previous=" + (lastLoggedPaymentStatus.isBlank() ? "unknown" : lastLoggedPaymentStatus)
                                + ", current=" + status);
                        lastLoggedPaymentStatus = status;
                    }
                    if ("PAID".equalsIgnoreCase(status)) {
                        completePayment();
                    } else if (isTerminal(status)) {
                        terminal = true;
                        stopTimers();
                        qr.setIcon(null);
                        qr.setText("TRANSAKSI " + status);
                        note.setText("Transaksi QRIS berakhir dengan status " + status
                                + ". Tutup jendela untuk kembali ke halaman awal.");
                        voucher.setEnabled(false);
                        cancel.setText("TUTUP");
                    }
                } catch (Exception ex) {
                    CloudPaymentService.ApiException apiException = findApiException(ex);
                    if (apiException != null && apiException.getStatusCode() == 429) {
                        // A 429 is a temporary refresh limit, not a payment failure.
                        // Continue GET status checks and pause provider refresh attempts.
                        refreshBackoffUntilNanos = System.nanoTime() + REFRESH_RATE_LIMIT_BACKOFF_NANOS;
                        pollsSinceRefresh = 0;
                        DebugLog.warn("DOKU refresh rate limited (HTTP 429). transaction="
                                + maskTransactionId(payment.transactionId()) + ", backoffSeconds=60"
                                + "; local status checks continue.");
                        note.setText("Pemeriksaan pembayaran tetap berjalan. Sinkronisasi DOKU dijeda sebentar...");
                    } else {
                        note.setText("Koneksi terganggu. Status pembayaran akan diperiksa kembali...");
                    }
                    if (!pollFailureLogged) {
                        DebugLog.error("DOKU QRIS payment status polling failed.", ex);
                        pollFailureLogged = true;
                    }
                }
            }
        }.execute();
    }

    private boolean isTerminal(String status) {
        return "EXPIRED".equalsIgnoreCase(status)
                || "CANCELLED".equalsIgnoreCase(status)
                || "FAILED".equalsIgnoreCase(status);
    }

    private void completePayment() {
        if (closing) return;
        paid = true;
        closing = true;
        stopTimers();
        dispose();
        paymentSuccess.run();
    }

    private void closeDialog() {
        if (closing) return;
        if (creating) {
            note.setText("QRIS sedang dibuat. Tunggu hingga proses selesai sebelum menutup popup.");
            return;
        }
        if (payment == null || paid || terminal || isTerminal(payment.status())) {
            closing = true;
            stopTimers();
            if (terminal || (payment != null && isTerminal(payment.status()))) {
                AppContext.beginNewSessionId();
            }
            dispose();
            return;
        }

        // Expire the provider QR before returning to the start screen.
        cancel.setEnabled(false);
        voucher.setEnabled(false);
        pollTimer.stop();
        countdownTimer.stop();
        note.setText("Meminta DOKU membatalkan QRIS...");
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                try {
                    service.cancelPayment(payment.transactionId());
                    return "CANCELLED";
                } catch (Exception cancelError) {
                    String latest = service.checkStatus(payment.transactionId());
                    if ("PAID".equalsIgnoreCase(latest)
                            || "CANCELLED".equalsIgnoreCase(latest)
                            || "FAILED".equalsIgnoreCase(latest)) {
                        return latest;
                    }
                    throw cancelError;
                }
            }

            @Override protected void done() {
                if (closing) return;
                try {
                    String status = get();
                    if ("PAID".equalsIgnoreCase(status)) {
                        completePayment();
                        return;
                    }
                    terminal = true;
                    closing = true;
                    stopTimers();
                    AppContext.beginNewSessionId();
                    dispose();
                } catch (Exception ex) {
                    DebugLog.error("Could not cancel DOKU QRIS when closing payment dialog.", ex);
                    int answer = JOptionPane.showConfirmDialog(
                            DokuPaymentDialog.this,
                            "DOKU belum mengonfirmasi pembatalan QRIS. Jika ditutup, transaksi lama mungkin masih dapat dibayar.\n\n"
                                    + "Tutup popup tanpa membatalkan transaksi?",
                            "Pembatalan QRIS belum terkonfirmasi",
                            JOptionPane.YES_NO_OPTION,
                            JOptionPane.WARNING_MESSAGE);
                    if (answer == JOptionPane.YES_OPTION) {
                        closing = true;
                        stopTimers();
                        // Keep the same session ID so a second payment cannot be created.
                        dispose();
                    } else {
                        cancel.setEnabled(true);
                        voucher.setEnabled(payment != null && !payment.qrContent().isBlank());
                        if (!expirationPending) countdownTimer.start();
                        pollTimer.start();
                        note.setText("QRIS masih aktif. Status pembayaran tetap dipantau.");
                    }
                }
            }
        }.execute();
    }

    private void handleCountdownTick() {
        if (expirationPending) return;
        remainingSeconds--;
        updateCountdown();
        if (remainingSeconds <= 0) beginFinalPaymentCheck();
    }

    private void beginFinalPaymentCheck() {
        if (closing || expirationPending || payment == null) return;
        expirationPending = true;
        countdownTimer.stop();
        countdown.setText("00:00");
        countdown.setForeground(new Color(210, 55, 55));
        note.setText("Waktu QR habis. Memastikan status pembayaran terakhir...");
        pollTimer.setInitialDelay(0);
        pollTimer.start();
        pollStatus();

        expiryGraceTimer = new Timer(60000, e -> {
            if (closing || paid || terminal) return;
            note.setText("QRIS sudah melewati waktu berlaku, tetapi DOKU belum mengonfirmasi status akhirnya. Tetap periksa status; jangan membuat transaksi baru agar tidak terjadi pembayaran ganda.");
        });
        expiryGraceTimer.setRepeats(false);
        expiryGraceTimer.start();
    }

    private void updateCountdown() {
        int seconds = Math.max(0, remainingSeconds);
        countdown.setText(String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60));
        countdown.setForeground(seconds <= 60 ? new Color(210, 55, 55) : new Color(70, 70, 70));
    }

    private void stopTimers() {
        pollTimer.stop();
        countdownTimer.stop();
        if (expiryGraceTimer != null) {
            expiryGraceTimer.stop();
            expiryGraceTimer = null;
        }
    }

    private static String maskTransactionId(String transactionId) {
        if (transactionId == null || transactionId.isBlank()) return "unknown";
        int visible = Math.min(6, transactionId.length());
        return "..." + transactionId.substring(transactionId.length() - visible);
    }

    private static CloudPaymentService.ApiException findApiException(Throwable throwable) {
        Throwable cause = throwable;
        while (cause != null) {
            if (cause instanceof CloudPaymentService.ApiException apiException) {
                return apiException;
            }
            cause = cause.getCause();
        }
        return null;
    }

    private boolean isDefinitiveNoTransactionRejection(Exception exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof CloudPaymentService.ApiException apiException) {
                return apiException.getStatusCode() == 422;
            }
            cause = cause.getCause();
        }
        return false;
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
