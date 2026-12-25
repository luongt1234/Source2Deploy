package com.source2deploy.buildservice;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class RegistryImageVerifierTest {
    @Test
    void detectsHistoryAndCompressedDataAcrossBufferBoundaries() throws IOException {
        assertThrows(AssertionError.class, () -> RegistryImageVerifier.checkCanaries(
                "history=s2d-output-canary".getBytes(StandardCharsets.UTF_8)));
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(new byte[65530]);
            gzip.write("s2d-private-canary".getBytes(StandardCharsets.UTF_8));
        }
        assertThrows(AssertionError.class, () -> RegistryImageVerifier.checkCanaries(bytes.toByteArray()));
        RegistryImageVerifier.checkCanaries(new byte[65555]);
    }
}
