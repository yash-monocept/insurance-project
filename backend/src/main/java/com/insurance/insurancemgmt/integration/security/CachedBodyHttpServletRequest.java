package com.insurance.insurancemgmt.integration.security;

import com.insurance.insurancemgmt.integration.config.IntegrationProperties;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Buffers the raw request body once so the HMAC filter can verify the exact
 * bytes sent while the downstream controller can still read the body. The
 * buffer is bounded (M12) so an unauthenticated caller cannot force unbounded
 * memory allocation by streaming an oversized payload.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    private final byte[] body;

    public CachedBodyHttpServletRequest(HttpServletRequest request) throws IOException {
        this(request, IntegrationProperties.DEFAULT_MAX_REQUEST_BYTES);
    }

    public CachedBodyHttpServletRequest(HttpServletRequest request, int maxBodyBytes) throws IOException {
        super(request);
        if (maxBodyBytes <= 0) {
            throw new IllegalArgumentException("maxBodyBytes must be positive");
        }
        if (request.getContentLengthLong() > maxBodyBytes) {
            throw new RequestBodyTooLargeException(maxBodyBytes);
        }
        this.body = readBounded(request.getInputStream(), maxBodyBytes);
    }

    /**
     * Reads at most {@code maxBytes} from the stream, failing as soon as the
     * next byte would exceed the limit instead of buffering further input.
     */
    public static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] chunk = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(chunk)) != -1) {
            if (read > maxBytes - total) {
                throw new RequestBodyTooLargeException(maxBytes);
            }
            out.write(chunk, 0, read);
            total += read;
        }
        return out.toByteArray();
    }

    public byte[] getCachedBody() {
        return body.clone();
    }

    @Override
    public ServletInputStream getInputStream() {
        return new ByteArrayServletInputStream(body);
    }

    @Override
    public BufferedReader getReader() {
        Charset charset = getCharacterEncoding() == null
                ? StandardCharsets.UTF_8
                : Charset.forName(getCharacterEncoding());
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    private static final class ByteArrayServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream input;

        private ByteArrayServletInputStream(byte[] body) {
            this.input = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return input.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return input.read(b, off, len);
        }

        @Override
        public boolean isFinished() {
            return input.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            if (readListener == null) {
                throw new IllegalArgumentException("readListener is required");
            }
            // The body is already fully buffered; synchronous MVC reads do not
            // register non-blocking listeners.
        }
    }
}
