package com.phomoria.cloud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class PaymentProviderService {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public String getProvider() throws Exception {
        JsonObject response = send("GET", null);
        String provider = response.getAsJsonObject("data").get("provider").getAsString();
        return "doku".equalsIgnoreCase(provider) ? "doku" : "midtrans";
    }

    public String updateProvider(String provider) throws Exception {
        if (!"midtrans".equals(provider) && !"doku".equals(provider)) {
            throw new IllegalArgumentException("Provider pembayaran tidak dikenal.");
        }
        JsonObject body = new JsonObject();
        body.addProperty("provider", provider);
        JsonObject response = send("PUT", body.toString());
        String saved = response.getAsJsonObject("data").get("provider").getAsString();
        return "doku".equalsIgnoreCase(saved) ? "doku" : "midtrans";
    }

    private JsonObject send(String method, String body) throws Exception {
        CloudConfig config = CloudConfigManager.getConfig();
        String token = config.getToken();
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Perangkat belum login ke akun Phomoria.");
        }
        String server = config.getServer();
        if (server == null || server.isBlank()) {
            throw new IllegalStateException("Alamat Phomoria Cloud belum dikonfigurasi.");
        }

        String url = server.replaceAll("/+$", "") + "/api/account/payment-provider";
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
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
            throw new IOException("Respons pengaturan provider tidak valid (HTTP "
                    + response.statusCode() + ").");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300
                || !json.has("success") || !json.get("success").getAsBoolean()) {
            String message = json.has("message") && !json.get("message").isJsonNull()
                    ? json.get("message").getAsString()
                    : "Permintaan pengaturan provider ditolak (HTTP " + response.statusCode() + ").";
            throw new IOException(message);
        }
        return json;
    }
}
