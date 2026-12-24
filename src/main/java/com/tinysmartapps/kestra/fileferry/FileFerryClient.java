package com.tinysmartapps.kestra.fileferry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.HttpResponse;
import io.kestra.core.http.client.HttpClient;
import io.kestra.core.http.client.HttpClientException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.TimeoutConfiguration;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

final class FileFerryClient {
    static final String GATEWAY = "https://gateway.ephemeral-files.appcache.net/v1/files/";
    static final int PART_SIZE = 4 * 1024 * 1024;
    private static final Pattern PART_URL = Pattern.compile(
        "https://[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.ephemeral-files\\.appcache\\.net/v1/files/part");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final ObjectMapper JSON = new ObjectMapper();

    @FunctionalInterface
    interface Transport {
        JsonNode send(String url, String key, Map<String, Object> body) throws IOException, InterruptedException;
    }

    private final String token;
    private final Transport transport;

    FileFerryClient(String token, HttpClient client) {
        this(token, (url, key, body) -> send(client, url, key, body));
    }

    FileFerryClient(String token, Transport transport) {
        if (token == null || !TOKEN.matcher(token.strip()).matches()) {
            throw new IllegalArgumentException("Provide a valid FileFerry upload token.");
        }
        this.token = token.strip();
        this.transport = transport;
    }

    static HttpClient open(RunContext context) throws IllegalVariableEvaluationException {
        return new HttpClient(context, HttpConfiguration.builder()
            .timeout(TimeoutConfiguration.builder()
                .connectTimeout(Property.ofValue(Duration.ofSeconds(15)))
                .readIdleTimeout(Property.ofValue(Duration.ofSeconds(120)))
                .build())
            .followRedirects(Property.ofValue(false))
            .allowFailed(Property.ofValue(true))
            .build());
    }

    private static JsonNode send(HttpClient client, String url, String key, Map<String, Object> body)
        throws IOException {
        Map<String, List<String>> headers = Map.of("X-Api-Key", List.of(key), "Accept", List.of("application/json"));
        HttpRequest request = body == null
            ? HttpRequest.of(URI.create(url), headers)
            : HttpRequest.of(URI.create(url), "POST", HttpRequest.JsonRequestBody.of(body), headers);
        HttpResponse<String> response;
        try {
            response = client.request(request, String.class);
        } catch (HttpClientException | IllegalVariableEvaluationException ignored) {
            throw new IOException("Could not reach FileFerry. Check network access and HTTP policy.");
        }
        String content = response.getBody();
        return parse(response.getStatus().getCode(), content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8));
    }

    static JsonNode parse(int status, byte[] bytes) throws IOException {
        if (status < 200 || status >= 300) {
            throw new IOException(switch (status) {
                case 401, 403 -> "FileFerry denied access. Check the upload token and permissions.";
                case 402 -> "Insufficient FileFerry credits.";
                case 413 -> "File exceeds the upload limit.";
                case 429 -> "FileFerry rate limit reached. Try again later.";
                default -> "FileFerry request failed (HTTP " + status + ").";
            });
        }
        // Error payloads and parser diagnostics may include secrets.
        try {
            JsonNode result = JSON.readTree(bytes);
            if (result != null && result.path("success").isBoolean() && result.path("success").booleanValue()) {
                return result;
            }
        } catch (IOException ignored) {
            throw new IOException("Invalid JSON response from FileFerry.");
        }
        throw new IOException("FileFerry did not confirm the operation.");
    }

    GetCredits.Output credits() throws IOException, InterruptedException {
        JsonNode response = transport.send(GATEWAY + "quota", token, null);
        return new GetCredits.Output(balance(response, "remainingStorageByteDays"), balance(response, "remainingBandwidthBytes"));
    }

    private static long balance(JsonNode response, String name) throws IOException {
        JsonNode value = response.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IOException("FileFerry returned an invalid balance.");
        }
        return value.longValue();
    }

    ShareFile.Output share(InputStream source, long size, String name, int days, String password,
                           boolean direct, String logo) throws IOException, InterruptedException {
        if (size <= 0) {
            throw new IllegalArgumentException("Select a non-empty file.");
        }
        if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
            || name.matches("(?s).*[\\x00-\\x1f<>:\"/\\\\|?*].*")) {
            throw new IllegalArgumentException("Provide a file name without a directory or reserved characters.");
        }
        if (days < 1 || days > 365) {
            throw new IllegalArgumentException("keepForDays must be between 1 and 365.");
        }
        Map<String, Object> reservation = new HashMap<>();
        reservation.put("fileName", name);
        reservation.put("length", size);
        reservation.put("daysToExpire", days);
        if (!direct) {
            reservation.put("whiteLabelId", "FileFerry");
        }
        if (password != null && !password.isBlank()) {
            if (password.strip().equals(token)) {
                throw new IllegalArgumentException("Use a download password different from your upload token.");
            }
            reservation.put("password", password);
        }
        if (logo != null && !logo.isBlank()) {
            if (!validLogo(logo.strip())) {
                throw new IllegalArgumentException("Provide an HTTPS logo URL without credentials.");
            }
            reservation.put("logoUri", logo.strip());
        }

        JsonNode ticket = transport.send(GATEWAY + "reserve", token, reservation);
        String part = ticket.path("satelliteUriToUploadParts").textValue();
        String id = ticket.path("objectId").textValue();
        String key = ticket.path("satelliteToken").textValue();
        if (part == null || !PART_URL.matcher(part).matches()
            || id == null || !TOKEN.matcher(id).matches()
            || key == null || !TOKEN.matcher(key).matches() || key.equals(token)) {
            throw new IOException("Invalid FileFerry upload ticket.");
        }
        String base = part.substring(0, part.length() - "part".length());
        if (!(base + "hash").equals(ticket.path("satelliteUriToCalculateHash").textValue())
            || !(base + "finish").equals(ticket.path("satelliteUriToFinishUpload").textValue())) {
            throw new IOException("Mismatched FileFerry upload endpoints.");
        }

        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long offset = 0;
        while (offset < size) {
            int length = (int) Math.min(PART_SIZE, size - offset);
            byte[] chunk = source.readNBytes(length);
            if (chunk.length != length) {
                throw new IOException("File ended before its declared length.");
            }
            digest.update(chunk);
            transport.send(part, key, Map.of(
                "objectId", id, "offset", offset, "data", Base64.getEncoder().encodeToString(chunk)));
            offset += length;
        }
        if (source.read() != -1) {
            throw new IOException("File exceeds its declared length.");
        }
        Map<String, Object> ref = Map.of("objectId", id);
        String hash = transport.send(base + "hash", key, ref).path("hash").textValue();
        if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(hash)) {
            throw new IOException("SHA-256 verification failed. The file was not published.");
        }
        String url = transport.send(base + "finish", key, ref).path("downloadUri").textValue();
        if (!(base + "download?id=" + id).equals(url)) {
            throw new IOException("Unexpected FileFerry download URL.");
        }
        return new ShareFile.Output(url, name, size, days);
    }

    private static boolean validLogo(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && uri.getPort() != 0 && uri.getPort() <= 65535;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }
}
