package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TtsBaseUrlSchemeTest {

    @Test
    void schemelessLocalAddressesGetHttp() {
        assertEquals("http://127.0.0.1:8808", TtsClient.withScheme("127.0.0.1:8808"));
        assertEquals("http://127.0.0.1:8000/v1", TtsClient.withScheme("127.0.0.1:8000/v1"));
        assertEquals("http://127.0.0.1:9880", TtsClient.withScheme("localhost:9880"));
    }

    @Test
    void explicitSchemesAndSlashesAreKept() {
        assertEquals("http://127.0.0.1:8808", TtsClient.withScheme("http://127.0.0.1:8808/"));
        assertEquals("https://api.siliconflow.cn/v1", TtsClient.withScheme("https://api.siliconflow.cn/v1"));
    }

    @Test
    void localhostResolvesToTheLoopbackIpv4TheServicesBind() {
        assertEquals("http://127.0.0.1:8808", TtsClient.withScheme("localhost:8808"));
        assertEquals("http://127.0.0.1:8808", TtsClient.withScheme("http://localhost:8808"));
        assertEquals("http://127.0.0.1:8000/v1", TtsClient.withScheme("http://localhost:8000/v1"));
    }
}
