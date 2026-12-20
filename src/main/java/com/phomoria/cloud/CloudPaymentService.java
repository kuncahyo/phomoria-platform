package com.phomoria.cloud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.phomoria.app.AppContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class CloudPaymentService {
    public static final class ApiException extends IOException {
        private final int statusCode;

        public ApiException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public record Payment(
            String transactionId,
            String qrContent,
            String status,
            int amount,
            String expiresAt
    ) {}

    public Payment createPayment() throws Exception {
        DeviceInfo device = DeviceManager.getDevice();
        if (device == null || device.getUuid() == null || device.getUuid().isBlank()) {
            throw new IllegalStateException("Identitas perangkat belum tersedia.");
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("device_uuid", device.getUuid());
        payload.addProperty("client_session_id", AppContext.pendingSessionId());

        JsonObject data = send("POST", "/api/payments", payload.toString()).getAsJsonObject("data");
        String transactionId = string(data, "transaction_id");
        if (transactionId.isBlank()) {
            throw new IOException("Phomoria Cloud tidak mengembalikan ID transaksi DOKU.");
        }

        return new Payment(
                transactionId,
                string(data, "qr_content"),
                string(data, "status"),
                data.has("amount") ? data.get("amount").getAsInt() : 0,
                string(data, "expires_at")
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

    public void cancelPayment(String transactionId) throws Exception {
        send("POST", "/api/payments/" + transactionId + "/cancel", "{}");
    }

    private static String string(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsString() : "";
    }

    private JsonObject send(String method, String path, String body) throws Exception {
        CloudConfig config = CloudConfigManager.getConfig();
        String token = config.getToken();
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Perangkat belum login ke akun Phomoria.");
        }
        String server = config.getServer();
        if (server == null || server.isBlank()) {
            throw new IllegalStateException("Alamat Phomoria Cloud belum dikonfigurasi.");
        }

        String url = server.replaceAll("/+$", "") + path;
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token);

        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }

        HttpResponse<String> response = HTTP.send(
                builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonObject json;
        try {
            json = JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (RuntimeException ex) {
            throw new IOException("Respons pembayaran Phomoria Cloud tidak valid (HTTP "
                    + response.statusCode() + ").");
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300
                || !json.has("success") || !json.get("success").getAsBoolean()) {
            String message = string(json, "message");
            throw new ApiException(response.statusCode(), message.isBlank()
                    ? "Permintaan pembayaran ditolak (HTTP " + response.statusCode() + ")."
                    : message);
        }
        return json;
    }
}
