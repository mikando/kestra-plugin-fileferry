package com.tinysmartapps.kestra.fileferry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FileFerryClientTest {
    private static final String BASE = "https://eu.ephemeral-files.appcache.net/v1/files/";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ABC_HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private final ObjectNode ticket = JSON.createObjectNode()
        .put("objectId", "demo").put("satelliteToken", "temporary")
        .put("satelliteUriToUploadParts", BASE + "part")
        .put("satelliteUriToCalculateHash", BASE + "hash")
        .put("satelliteUriToFinishUpload", BASE + "finish");
    private final List<String> calls = new ArrayList<>();
    private final List<Map<String, Object>> bodies = new ArrayList<>();
    private String hash = ABC_HASH;

    private final FileFerryClient client = new FileFerryClient("account", (url, key, body) -> {
        String op = url.substring(url.lastIndexOf('/') + 1);
        calls.add(op);
        bodies.add(body);
        boolean gateway = op.equals("quota") || op.equals("reserve");
        assertEquals(gateway ? "account" : "temporary", key);
        assertEquals((gateway ? FileFerryClient.GATEWAY : BASE) + op, url);
        if (!gateway) {
            assertEquals("demo", body.get("objectId"));
        }
        return switch (op) {
            case "quota" -> JSON.createObjectNode().put("remainingStorageByteDays", 4200000000L)
                .put("remainingBandwidthBytes", 0);
            case "reserve" -> ticket;
            case "part" -> JSON.createObjectNode();
            case "hash" -> JSON.createObjectNode().put("hash", hash);
            case "finish" -> JSON.createObjectNode().put("downloadUri", BASE + "download?id=demo");
            default -> throw new AssertionError(op);
        };
    });

    private ShareFile.Output upload() throws Exception {
        return client.share(new ByteArrayInputStream("abc".getBytes()), 3, "report.csv", 1, " ", false, null);
    }

    @Test
    void reportsLongAndZeroBalances() throws Exception {
        assertEquals(new GetCredits.Output(4200000000L, 0), client.credits());
        assertNull(bodies.getFirst());
    }

    @Test
    void reservesBrandedLinkAndVerifiesBeforeFinishing() throws Exception {
        assertEquals(new ShareFile.Output(BASE + "download?id=demo", "report.csv", 3, 1), upload());
        assertEquals(List.of("reserve", "part", "hash", "finish"), calls);
        assertEquals(Map.of("fileName", "report.csv", "daysToExpire", 1, "length", 3L,
            "whiteLabelId", "FileFerry"), bodies.getFirst());
        assertEquals("YWJj", bodies.get(1).get("data"));
    }

    @Test
    void directLinkWithLogoAndPassword() throws Exception {
        client.share(new ByteArrayInputStream("abc".getBytes()), 3, "résumé.pdf", 365,
            "recipient", true, "https://example.com/brand.png");
        assertEquals(Map.of("fileName", "résumé.pdf", "length", 3L, "daysToExpire", 365,
            "password", "recipient", "logoUri", "https://example.com/brand.png"), bodies.getFirst());
        assertFalse(bodies.subList(1, bodies.size()).toString().contains("recipient"));
    }

    @Test
    void splitsBinaryAtFourMiBAndKeepsExactOffsets() throws Exception {
        byte[] data = new byte[4 * 1024 * 1024 + 1];
        data[data.length - 1] = (byte) 255;
        hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        client.share(new ByteArrayInputStream(data), data.length, "x.bin", 1, null, false, null);
        assertEquals(List.of("reserve", "part", "part", "hash", "finish"), calls);
        assertEquals(0L, bodies.get(1).get("offset"));
        assertEquals(4194304, Base64.getDecoder().decode((String) bodies.get(1).get("data")).length);
        assertEquals(4194304L, bodies.get(2).get("offset"));
        assertEquals("/w==", bodies.get(2).get("data"));
    }

    @Test
    void refusesUntrustedDestinationAndAccountKeyReuse() {
        ticket.put("satelliteUriToUploadParts", "https://example.org/v1/files/part");
        assertThrows(IOException.class, this::upload);
        ticket.put("satelliteUriToUploadParts", BASE + "part").put("satelliteToken", "account");
        assertThrows(IOException.class, this::upload);
        assertEquals(List.of("reserve", "reserve"), calls);
    }

    @Test
    void wrongHashStopsPublication() {
        hash = "wrong";
        assertThrows(IOException.class, this::upload);
        assertFalse(calls.contains("finish"));
    }

    @Test
    void sizeChangesStopPublication() {
        for (long size : List.of(2L, 4L)) {
            assertThrows(IOException.class, () -> client.share(new ByteArrayInputStream("abc".getBytes()),
                size, "item", 1, null, false, null));
        }
        assertFalse(calls.contains("finish"));
    }

    @Test
    void rejectsInvalidOptionsBeforeReservation() {
        var data = new ByteArrayInputStream(new byte[1]);
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 0, "x", 1, null, false, null));
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 1, "../x", 1, null, false, null));
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 1, "x", 366, null, false, null));
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 1, "x", 0, null, false, null));
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 1, "x", 1, "account", false, null));
        assertThrows(IllegalArgumentException.class, () -> client.share(data, 1, "x", 1, null, false, "https://user@a.com"));
        assertTrue(calls.isEmpty());
    }

    @Test
    void limitsInputToKestraStorage() {
        assertEquals("/a/b", ShareFile.storageUri("kestra:///a/b").getPath());
        for (String invalid : List.of("https://example.com/file", "file:///tmp/file", "kestra://external/a", "a")) {
            assertThrows(IllegalArgumentException.class, () -> ShareFile.storageUri(invalid));
        }
    }

    @Test
    void redactsServerErrorsAndRejectsRedirects() {
        for (int status : List.of(200, 302, 401, 402, 403, 413, 429, 500)) {
            IOException error = assertThrows(IOException.class,
                () -> FileFerryClient.parse(status, "private-value".getBytes()));
            assertFalse(error.getMessage().contains("private-value"));
            assertNull(error.getCause());
        }
        assertThrows(IOException.class, () -> FileFerryClient.parse(200, "{\"success\":false}".getBytes()));
    }
}
