package dev.runsat.daymark;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

final class MobileClient {
    static final String ORIGIN = BuildConfig.DAYMARK_ORIGIN;
    private static final int MAX_REQUEST_BYTES = 1024 * 1024;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    static final class Failure extends IOException {
        final int status;
        final String code;
        final long retryMillis;
        Failure(int status, String code, long retryMillis) {
            super("Daymark API request failed");
            this.status = status;
            this.code = code;
            this.retryMillis = retryMillis;
        }
    }

    JSONObject request(String path, JSONObject payload, String token) throws Exception {
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("\\") || path.contains("#")) {
            throw new IllegalArgumentException("Invalid Daymark endpoint");
        }
        URL url = new URL(ORIGIN + "/api/v1" + path);
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(25_000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (payload != null) {
                byte[] encoded = payload.toString().getBytes(StandardCharsets.UTF_8);
                if (encoded.length > MAX_REQUEST_BYTES) throw new Failure(413, "request_too_large", 0);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(encoded.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(encoded);
                }
            }
            int status = connection.getResponseCode();
            if (status == 204) return new JSONObject();
            if (status >= 200 && status < 300) return read(connection.getInputStream());
            String retryAfter = connection.getHeaderField("Retry-After");
            String code = "request_failed";
            try {
                code = read(connection.getErrorStream()).optString("error", code);
            } catch (Exception ignored) {
                // A proxy error may return HTML instead of the API envelope.
            }
            throw new Failure(status, code, retrySeconds(retryAfter) * 1000);
        } finally {
            connection.disconnect();
        }
    }

    static long retrySeconds(String value) {
        if (value == null) return 0;
        try {
            return Math.min(86_400L, Math.max(0L, Long.parseLong(value)));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static JSONObject read(InputStream stream) throws Exception {
        if (stream == null) return new JSONObject();
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MAX_RESPONSE_BYTES) throw new IOException("API response exceeded the device limit");
                output.write(buffer, 0, count);
            }
            try {
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            } catch (JSONException malformed) {
                throw new IOException("Incomplete or invalid Daymark API response", malformed);
            }
        }
    }
}
