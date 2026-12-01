package com.phomoria.ui;

import com.phomoria.cloud.CloudPaymentService;
import com.phomoria.app.AppContext;
import com.phomoria.debug.DebugLog;
import javax.swing.*;
import java.awt.*;
import java.net.URI;
import java.text.NumberFormat;
import java.util.Locale;

public final class DokuPaymentDialog extends JDialog {
    private final Runnable paymentSuccess;
    private final JLabel message = new JLabel("Pilih metode untuk memulai sesi foto.", SwingConstants.CENTER);
    private final JLabel amount = new JLabel(" ", SwingConstants.CENTER);
    private final JButton payWithDoku = new JButton("BAYAR DENGAN DOKU");
    private final JButton useVoucher = new JButton("GUNAKAN VOUCHER");
    private final JButton openCheckout = new JButton("BUKA HALAMAN PEMBAYARAN");
    private final JButton close = new JButton("TUTUP");
    private final Timer pollTimer;
    private final CloudPaymentService service = new CloudPaymentService();
    private CloudPaymentService.Payment payment;
    private boolean polling;
    private boolean closing;
    private boolean paid;
    private boolean terminal;
    private boolean pollFailureLogged;
    private int pollsSinceProviderRefresh;

    public DokuPaymentDialog(JFrame owner, Runnable paymentSuccess) {
        super(owner, "Pembayaran DOKU", true);
        this.paymentSuccess = paymentSuccess;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(540, 330);
        setLocationRelativeTo(owner);
        setLayout(new BorderLayout(12, 12));

        JLabel title = new JLabel("PEMBAYARAN", SwingConstants.CENTER);
        title.setFont(new Font("SansSerif", Font.BOLD, 21));
        message.setFont(new Font("SansSerif", Font.PLAIN, 15));
        amount.setFont(new Font("SansSerif", Font.BOLD, 18));

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setBorder(BorderFactory.createEmptyBorder(22, 28, 16, 28));
        message.setAlignmentX(Component.CENTER_ALIGNMENT);
        amount.setAlignmentX(Component.CENTER_ALIGNMENT);
        payWithDoku.setAlignmentX(Component.CENTER_ALIGNMENT);
        useVoucher.setAlignmentX(Component.CENTER_ALIGNMENT);
        openCheckout.setAlignmentX(Component.CENTER_ALIGNMENT);
        openCheckout.setEnabled(false);
        openCheckout.setVisible(false);
        center.add(message);
        center.add(Box.createVerticalStrut(12));
        center.add(amount);
        center.add(Box.createVerticalStrut(18));
        center.add(payWithDoku);
        center.add(Box.createVerticalStrut(8));
        center.add(useVoucher);
        center.add(Box.createVerticalStrut(8));
        center.add(openCheckout);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER));
        buttons.add(close);
        add(title, BorderLayout.NORTH);
        add(center, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);

        payWithDoku.addActionListener(e -> beginPayment());
        useVoucher.addActionListener(e -> openVoucherDialog(owner));
        openCheckout.addActionListener(e -> openCheckout());
        close.addActionListener(e -> closeDialog());
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { closeDialog(); }
        });
        pollTimer = new Timer(3000, e -> pollStatus());
    }

    private void openVoucherDialog(JFrame owner) {
        if (closing || payment != null) return;
        useVoucher.setEnabled(false);
        VoucherDialog dialog = new VoucherDialog(owner, () -> {
            closing = true;
            dispose();
            paymentSuccess.run();
        });
        dialog.setVisible(true);
        if (!closing) useVoucher.setEnabled(true);
    }

    private void beginPayment() {
        if (closing || payment != null) return;
        payWithDoku.setEnabled(false);
        useVoucher.setEnabled(false);
        close.setEnabled(false);
        message.setText("Menghubungkan ke Phomoria Cloud dan membuat pembayaran DOKU...");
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
                    payWithDoku.setVisible(false);
                    useVoucher.setVisible(false);
                    if ("PAID".equalsIgnoreCase(payment.status())) {
                        completePayment();
                        return;
                    }
                    if (payment.checkoutUrl() != null && !payment.checkoutUrl().isBlank()) {
                        message.setText("Halaman pembayaran DOKU siap. Selesaikan pembayaran di browser.");
                        openCheckout.setVisible(true);
                        openCheckout.setEnabled(true);
                        openCheckout();
                    } else {
                        message.setText("Status pembuatan pembayaran sedang diverifikasi. Jangan membuat sesi baru...");
                    }
                    pollTimer.start();
                } catch (Exception ex) {
                    String error = rootMessage(ex);
                    if (error.contains("status EXPIRED") || error.contains("status CANCELLED")) {
                        AppContext.beginNewSessionId();
                        message.setText("Transaksi sebelumnya sudah berakhir. Silakan mulai pembayaran baru.");
                    } else {
                        message.setText("<html><div style='text-align:center'>"
                                + escape(error) + "</div></html>");
                    }
                    payWithDoku.setEnabled(true);
                    useVoucher.setEnabled(true);
                    close.setEnabled(true);
                    DebugLog.error("Could not create DOKU checkout.", ex);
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
                        completePayment();
                    } else if ("EXPIRED".equalsIgnoreCase(status) || "CANCELLED".equalsIgnoreCase(status)) {
                        terminal = true;
                        pollTimer.stop();
                        message.setText("Transaksi DOKU berakhir dengan status: " + status
                                + ". Kembali ke halaman awal untuk memulai sesi baru.");
                        openCheckout.setEnabled(false);
                        close.setText("TUTUP");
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

    private void completePayment() {
        if (closing) return;
        paid = true;
        closing = true;
        pollTimer.stop();
        dispose();
        paymentSuccess.run();
    }

    private void closeDialog() {
        if (closing) return;
        if (payment != null && !paid && !terminal) {
            int answer = JOptionPane.showConfirmDialog(
                    this,
                    "Menutup jendela tidak membatalkan transaksi DOKU. Transaksi dapat tetap dibayar sampai kedaluwarsa. Tutup sekarang?",
                    "Transaksi masih berjalan",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) return;
        }
        closing = true;
        pollTimer.stop();
        if (terminal) AppContext.beginNewSessionId();
        dispose();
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
