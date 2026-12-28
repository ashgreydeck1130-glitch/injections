package ai.injections.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.stream.Stream;

/** Extracts the base64 embedded agent into a fresh random temp directory. */
public final class TempPayload {
    private static final String RESOURCE = "/ai/injections/agent.b64";

    private TempPayload() {
    }

    public static Path extract() throws IOException {
        byte[] jar = agentBytes();
        Path dir = Files.createTempDirectory("injections-");
        Path payload = dir.resolve("agent.jar");
        Files.write(payload, jar);
        payload.toFile().deleteOnExit();
        dir.toFile().deleteOnExit();
        return payload;
    }

    /** Decodes the shaded agent JAR embedded in Injections.jar. */
    public static byte[] agentBytes() throws IOException {
        InputStream in = TempPayload.class.getResourceAsStream(RESOURCE);
        if (in == null) {
            throw new IOException("embedded agent resource is missing: " + RESOURCE);
        }
        byte[] encoded;
        try {
            encoded = readAll(in);
        } finally {
            in.close();
        }
        if (encoded.length == 0) {
            throw new IOException("embedded agent resource is empty: " + RESOURCE);
        }
        try {
            return Base64.getMimeDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new IOException("embedded agent is not valid base64: " + e.getMessage(), e);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** Best-effort removal of the payload directory and its marker. */
    public static void deleteQuietly(Path payload) {
        if (payload == null) {
            return;
        }
        Path dir = payload.getParent();
        if (dir == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    p.toFile().deleteOnExit();
                }
            });
        } catch (IOException ignored) {
            dir.toFile().deleteOnExit();
        }
    }

    public static String ascii(byte[] data) {
        return new String(data, StandardCharsets.US_ASCII);
    }
}
