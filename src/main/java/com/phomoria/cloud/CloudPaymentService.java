package com.phomoria.cloud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.phomoria.app.AppContext;
import com.phomoria.session.PhotoSession;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class CloudPaymentService {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public record Payment(String transactionId, String checkoutUrl, String status, int amount) {}

    public Payment createPayment() throws Exception {
        DeviceInfo device = DeviceManager.getDevice();
        PhotoSession session = AppContext.session();
        if (session == null || session.getSessionId().isBlank()) {
            throw new IllegalStateException("Sesi foto belum siap. Silakan kembali ke halaman awal.");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("device_uuid", device.getUuid());
        // Reuse the photo session ID so the paid transaction can be bound to its later upload.
        payload.addProperty("client_session_id", session.getSessionId());

        JsonObject json = send("POST", "/api/payments", payload.toString());
        JsonObject data = json.getAsJsonObject("data");
        String transactionId = data.get("transaction_id").getAsString();
        String checkoutUrl = data.has("checkout_url") && !data.get("checkout_url").isJsonNull()
                ? data.get("checkout_url").getAsString() : "";
        if (transactionId.isBlank()) {
            throw new IOException("Phomoria Cloud tidak mengembalikan ID transaksi DOKU.");
        }
        return new Payment(
                transactionId,
                checkoutUrl,
                data.get("status").getAsString(),
                data.get("amount").getAsInt()
        );
    }

    public String checkStatus(String transactionId) throws Exception {
        JsonObject json = send("GET", "/api/payments/" + transactionId, null);
        return json.getAsJsonObject("data").get("status").getAsString();
    }

    public String refreshStatus(String transactionId) throws Exception {
        JsonObject json = send("POST", "/api/payments/" + transactionId + "/refresh", "{}");
        return json.getAsJsonObject("data").get("status").getAsString();
    }

    private JsonObject send(String method, String path, String body) throws Exception {
        CloudConfig config = CloudConfigManager.getConfig();
        String token = config.getToken();
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Perangkat belum login ke akun Phomoria.");
        }

        String url = config.getServer().replaceAll("/+$", "") + path;
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token);

        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }

        HttpResponse<String> response = HTTP.send(
                builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );

        JsonObject json;
        try {
            json = JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (RuntimeException ex) {
            throw new IOException("Respons pembayaran Phomoria Cloud tidak valid (HTTP "
                    + response.statusCode() + ").");
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300
                || !json.has("success") || !json.get("success").getAsBoolean()) {
            String message = json.has("message")
                    ? json.get("message").getAsString()
                    : "Permintaan pembayaran ditolak (HTTP " + response.statusCode() + ").";
            throw new IOException(message);
        }
        return json;
    }
}
