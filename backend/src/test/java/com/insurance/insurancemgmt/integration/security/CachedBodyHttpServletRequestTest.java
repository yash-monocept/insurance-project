package com.insurance.insurancemgmt.integration.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CachedBodyHttpServletRequestTest {

    @Test
    void buffersWithinLimitAndExposesReplayableBody() throws Exception {
        byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks/claim-survey");
        request.setContent(body);

        CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(request, 1024);

        assertThat(wrapped.getCachedBody()).isEqualTo(body);
        assertThat(wrapped.getContentLength()).isEqualTo(body.length);
        assertThat(wrapped.getContentLengthLong()).isEqualTo(body.length);
        assertThat(wrapped.getInputStream().readAllBytes()).isEqualTo(body);
        assertThat(wrapped.getReader().readLine()).isEqualTo("{\"ok\":true}");

        byte[] copy = wrapped.getCachedBody();
        copy[0] = 'X';
        assertThat(wrapped.getCachedBody()).isEqualTo(body);
    }

    @Test
    void acceptsABodyOfExactlyTheConfiguredLimit() throws Exception {
        byte[] body = "12345".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/integration/callbacks");
        request.setContent(body);

        CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(request, 5);

        assertThat(wrapped.getCachedBody()).isEqualTo(body);
        assertThat(CachedBodyHttpServletRequest.readBounded(new ByteArrayInputStream(body), 5))
                .isEqualTo(body);
    }

    @Test
    void rejectsDeclaredContentLengthAboveTheLimitBeforeReading() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/partner/callbacks/claim-survey");
        request.setContent("123456".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> new CachedBodyHttpServletRequest(request, 5))
                .isInstanceOf(RequestBodyTooLargeException.class)
                .hasMessageContaining("5 bytes")
                .extracting(ex -> ((RequestBodyTooLargeException) ex).getMaxBytes())
                .isEqualTo(5);
    }

    @Test
    void boundedReadRejectsStreamedBodyOverTheLimit() {
        byte[] body = "123456".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() ->
                CachedBodyHttpServletRequest.readBounded(new ByteArrayInputStream(body), 5))
                .isInstanceOf(RequestBodyTooLargeException.class)
                .hasMessageContaining("5 bytes");
    }

    @Test
    void rejectsNonPositiveLimits() {
        assertThatThrownBy(() -> CachedBodyHttpServletRequest.readBounded(
                new ByteArrayInputStream(new byte[0]), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CachedBodyHttpServletRequest(
                new MockHttpServletRequest("POST", "/api/partner/callbacks"), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
