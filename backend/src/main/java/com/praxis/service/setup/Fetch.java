package com.praxis.service.setup;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * An HTTPS GET for the large downloads of "Set up AI", that tries every address
 * a host has until one answers, as curl and browsers do. Java's HttpClient tries
 * only the first, and a CDN address that one network cannot reach (seen with
 * GitHub's release host) then fails the whole download while the others work.
 *
 * Plain HTTP/1.1 over a TLS socket with the JDK's own certificate and hostname
 * checks; redirects followed (GitHub and Hugging Face both redirect to a CDN).
 */
final class Fetch {

    static final int CONNECT_MS = 5_000;
    static final int READ_MS = 60_000;
    private static final int MAX_REDIRECTS = 6;

    /** status, lower-case header names, and the body (close it). */
    record Response(int status, Map<String, String> headers, InputStream body) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            body.close();
        }
    }

    private Fetch() {}

    static Response get(URI uri, Map<String, String> extra) throws IOException {
        for (int hop = 0; ; hop++) {
            Response r = once(uri, extra);
            int s = r.status();
            if (s == 301 || s == 302 || s == 303 || s == 307 || s == 308) {
                String location = r.headers().get("location");
                r.close();
                if (location == null || hop >= MAX_REDIRECTS) throw new IOException("too many redirects from " + uri.getHost());
                uri = uri.resolve(location);
                continue;
            }
            return r;
        }
    }

    private static Response once(URI uri, Map<String, String> extra) throws IOException {
        if (!"https".equals(uri.getScheme())) throw new IOException("only https: " + uri);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        IOException last = null;
        for (InetAddress address : addresses(host)) {
            Socket raw = new Socket();
            try {
                raw.connect(new InetSocketAddress(address, port), CONNECT_MS);
                raw.setSoTimeout(READ_MS);
                SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
                SSLParameters p = tls.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");   // the certificate must name this host
                p.setServerNames(List.of(new SNIHostName(host)));
                tls.setSSLParameters(p);
                tls.startHandshake();
                return exchange(tls, uri, host, extra);
            } catch (IOException e) {
                last = e;
                try {
                    raw.close();
                } catch (IOException ignored) {
                    // the next address
                }
            }
        }
        throw last != null ? last : new IOException("no address for " + host);
    }

    /** IPv4 first (some networks route IPv6 badly), then IPv6. */
    private static List<InetAddress> addresses(String host) throws IOException {
        List<InetAddress> v4 = new ArrayList<>();
        List<InetAddress> v6 = new ArrayList<>();
        for (InetAddress a : InetAddress.getAllByName(host)) (a.getAddress().length == 4 ? v4 : v6).add(a);
        v4.addAll(v6);
        return v4;
    }

    private static Response exchange(SSLSocket s, URI uri, String host, Map<String, String> extra) throws IOException {
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
        StringBuilder req = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append("\r\n")
                .append("Accept: */*\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n");
        extra.forEach((k, v) -> req.append(k).append(": ").append(v).append("\r\n"));
        req.append("\r\n");
        OutputStream out = s.getOutputStream();
        out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        InputStream in = new BufferedInputStream(s.getInputStream(), 1 << 16);
        String status = line(in);
        String[] parts = status.split(" ", 3);
        if (parts.length < 2 || !parts[0].startsWith("HTTP/")) throw new IOException("not an HTTP answer from " + host);
        int code = Integer.parseInt(parts[1]);
        Map<String, String> headers = new HashMap<>();
        for (String h = line(in); !h.isEmpty(); h = line(in)) {
            int colon = h.indexOf(':');
            if (colon > 0) headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
        }
        InputStream body;
        if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
            body = new Chunked(in);
        } else if (headers.containsKey("content-length")) {
            body = new Bounded(in, Long.parseLong(headers.get("content-length")));
        } else {
            body = in;
        }
        InputStream closing = new FilterInputStream(body) {
            @Override
            public void close() throws IOException {
                s.close();
            }
        };
        return new Response(code, headers, closing);
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 16_384) throw new IOException("header line too long");
        }
        if (c == -1 && b.size() == 0) throw new IOException("the connection closed early");
        return b.toString(StandardCharsets.ISO_8859_1);
    }

    /** At most {@code left} bytes, then end: Content-Length. */
    private static final class Bounded extends FilterInputStream {
        private long left;

        Bounded(InputStream in, long length) {
            super(in);
            this.left = length;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int c = super.read();
            if (c >= 0) left--;
            return c;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = super.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new IOException("the connection closed with " + left + " bytes still to come");
            left -= n;
            return n;
        }
    }

    /** Transfer-Encoding: chunked. */
    private static final class Chunked extends InputStream {
        private final InputStream in;
        private long left;
        private boolean done;

        Chunked(InputStream in) {
            this.in = in;
        }

        private boolean next() throws IOException {
            if (done) return false;
            if (left == 0) {
                String size = line(in);
                int semi = size.indexOf(';');
                left = Long.parseLong((semi >= 0 ? size.substring(0, semi) : size).trim(), 16);
                if (left == 0) {
                    while (!line(in).isEmpty()) { /* trailers */ }
                    done = true;
                    return false;
                }
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (!next()) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new IOException("the connection closed inside a chunk");
            left -= n;
            if (left == 0) line(in);   // the CRLF after each chunk
            return n;
        }
    }
}
