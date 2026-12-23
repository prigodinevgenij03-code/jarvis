package com.jarvis.assistant.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointsTest {
    @Test fun onlyHttpsOrExactLoopbackHttpWithoutEmbeddedCredentialsIsSecure() {
        assertTrue(Endpoints.secure("https://api.example.com/v1"))
        assertFalse(Endpoints.secure("http://api.example.com/v1"))
        assertTrue(Endpoints.secure("http://localhost:8080/v1"))
        assertTrue(Endpoints.secure("http://127.0.0.1:8080/v1"))
        assertFalse(Endpoints.secure("http://127.2.3.4:8080/v1"))
        assertFalse(Endpoints.secure("http://192.168.1.10:8080/v1"))
        assertFalse(Endpoints.secure("https://user:pass@example.com/v1"))
        assertFalse(Endpoints.secure("https://api.example.com/v1?token=secret"))
        assertFalse(Endpoints.secure("https://api.example.com/v1#fragment"))
    }

    @Test fun loopbackRecognitionIsStrict() {
        assertTrue(Endpoints.isLoopback("http://localhost:8080"))
        assertTrue(Endpoints.isLoopback("http://127.0.0.1:8080"))
        assertTrue(Endpoints.isLoopback("http://127.2.3.4:8080"))
        assertFalse(Endpoints.isLoopback("http://192.168.1.10:8080"))
        assertFalse(Endpoints.isLoopback("http://example.com:8080"))
        assertFalse(Endpoints.isLoopback("http://127.0.0.999:8080"))
    }
}
