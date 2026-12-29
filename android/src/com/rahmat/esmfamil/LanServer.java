package com.rahmat.esmfamil;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * سرور کوچک برای بازی بدون انترنت: خود بازی را به موبایل دوم می‌دهد
 * و پیام‌های بازیکنان را (MQTT روی WebSocket) میان‌شان می‌رساند.
 * فقط از جاوای معمولی استفاده می‌کند تا روی کمپیوتر هم آزمایش شود.
 */
public class LanServer {
    private static final int MAX_CLIENTS = 24, MAX_PACKET = 512 * 1024;
    private final byte[] page;
    private final Set<Client> clients = new CopyOnWriteArraySet<>();
    private final Set<Socket> sockets = new CopyOnWriteArraySet<>();
    private ServerSocket server;

    public LanServer(byte[] html) {
        String text = new String(html, java.nio.charset.StandardCharsets.UTF_8);
        // به مرورگرِ موبایل دوم می‌فهماند که باید به همین موبایل وصل شود
        text = text.replaceFirst("<meta charset=\"utf-8\">", "<meta charset=\"utf-8\"><script>window.LAN_GUEST=true</script>");
        page = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** اولین درگاه آزاد را از port باز می‌کند و شماره‌اش را برمی‌گرداند. */
    public synchronized int start(int port) throws IOException {
        if (server != null) return server.getLocalPort();
        IOException last = null;
        for (int p = port; p < port + 10; p++) {
            ServerSocket s = new ServerSocket();
            try {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(p));
                server = s;
                thread(() -> accept(s));
                return p;
            } catch (IOException e) {
                last = e;
                s.close();
            }
        }
        throw last;
    }

    public synchronized void stop() {
        if (server == null) return;
        close(server);
        server = null;
        for (Socket s : sockets) close(s);
        sockets.clear();
        clients.clear();
    }

    private void accept(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket socket = s.accept();
                if (sockets.size() >= MAX_CLIENTS) {
                    close(socket);
                    continue;
                }
                sockets.add(socket);
                thread(() -> serve(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        Client client = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(60000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            OutputStream out = socket.getOutputStream();
            String request = line(in), key = null, header;
            int count = 0;
            while (!(header = line(in)).isEmpty()) {
                if (++count > 60) return;
                int colon = header.indexOf(':');
                if (colon > 0 && header.substring(0, colon).equalsIgnoreCase("Sec-WebSocket-Key"))
                    key = header.substring(colon + 1).trim();
            }
            String[] parts = request.split(" ");
            if (parts.length < 2 || !parts[0].equals("GET")) return;
            if (key == null) {
                String path = parts[1].split("\\?")[0];
                boolean home = path.equals("/") || path.equals("/index.html");
                byte[] body = home ? page : new byte[0];
                out.write(("HTTP/1.1 " + (home ? "200 OK" : "404 Not Found")
                        + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length
                        + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
                out.write(body);
                out.flush();
                return;
            }
            byte[] sha = MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII"));
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + base64(sha) + "\r\nSec-WebSocket-Protocol: mqtt\r\n\r\n").getBytes("US-ASCII"));
            out.flush();
            client = new Client(socket, out);
            clients.add(client);
            thread(client::write);
            read(client, in);
        } catch (Exception ignored) {
            // قطع شدن یک موبایل نباید بازی دیگران را خراب کند
        } finally {
            if (client != null) {
                clients.remove(client);
                client.queue.clear();
                client.queue.offer(new byte[0]);
            }
            sockets.remove(socket);
            close(socket);
        }
    }

    /** قاب‌های WebSocket را می‌خواند و بسته‌های MQTT را از آن‌ها جدا می‌کند. */
    private void read(Client client, DataInputStream in) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        while (true) {
            int first = in.readUnsignedByte(), second = in.readUnsignedByte();
            int op = first & 15;
            long length = second & 127;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if (length < 0 || length > MAX_PACKET || (second & 128) == 0) return;
            byte[] mask = new byte[4], body = new byte[(int) length];
            in.readFully(mask);
            in.readFully(body);
            for (int i = 0; i < body.length; i++) body[i] ^= mask[i & 3];
            if (op == 8) return;
            if (op == 9) client.send(frame(10, body));
            if (op > 2) continue;
            data.write(body);
            if (data.size() > MAX_PACKET * 2) return;
            byte[] buf = data.toByteArray();
            int used = 0;
            while (buf.length - used >= 2) {
                int i = used + 1, size = 0, shift = 0, d;
                do {
                    if (i >= buf.length || shift > 21) {
                        d = -1;
                        break;
                    }
                    d = buf[i++] & 255;
                    size |= (d & 127) << shift;
                    shift += 7;
                } while ((d & 128) != 0);
                if (d == -1) break;
                if (size > MAX_PACKET) return;
                if (buf.length - i < size) break;
                byte[] content = new byte[size];
                System.arraycopy(buf, i, content, 0, size);
                if (!packet(client, (buf[used] & 255) >> 4, content)) return;
                used = i + size;
            }
            data.reset();
            data.write(buf, used, buf.length - used);
        }
    }

    private boolean packet(Client client, int type, byte[] body) throws IOException {
        if (type == 1) client.send(frame(2, new byte[]{0x20, 2, 0, 0}));
        else if (type == 8 && body.length > 4) {
            int length = ((body[2] & 255) << 8) | (body[3] & 255);
            client.topics.add(new String(body, 4, length, "UTF-8"));
            client.send(frame(2, new byte[]{(byte) 0x90, 3, body[0], body[1], 0}));
        } else if (type == 3 && body.length > 2) {
            int length = ((body[0] & 255) << 8) | (body[1] & 255);
            String topic = new String(body, 2, length, "UTF-8");
            byte[] out = null;
            for (Client other : clients) {
                if (!other.topics.contains(topic)) continue;
                if (out == null) out = frame(2, publish(body));
                other.send(out);
            }
        } else if (type == 12) client.send(frame(2, new byte[]{(byte) 0xD0, 0}));
        else return type != 14;
        return true;
    }

    private static byte[] publish(byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x30);
        int n = body.length;
        do {
            int d = n & 127;
            n >>= 7;
            out.write(n > 0 ? d | 128 : d);
        } while (n > 0);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static byte[] frame(int op, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(128 | op);
        int n = body.length;
        if (n < 126) out.write(n);
        else if (n < 65536) {
            out.write(126);
            out.write(n >> 8);
            out.write(n);
        } else {
            out.write(127);
            for (int shift = 56; shift >= 0; shift -= 8) out.write((int) ((long) n >> shift));
        }
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static class Client {
        final Set<String> topics = new CopyOnWriteArraySet<>();
        final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(400);
        private final Socket socket;
        private final OutputStream out;

        Client(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        void send(byte[] bytes) {
            if (!queue.offer(bytes)) close(socket);
        }

        void write() {
            try {
                byte[] bytes;
                while ((bytes = queue.take()).length > 0) {
                    out.write(bytes);
                    out.flush();
                }
            } catch (Exception e) {
                close(socket);
            }
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0 || text.length() > 4096) throw new IOException("bad request");
            if (c != '\r') text.append((char) c);
        }
        return text.toString();
    }

    // java.util.Base64 روی اندروید ۷ نیست
    private static String base64(byte[] b) {
        String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int n = (b[i] & 255) << 16 | (i + 1 < b.length ? (b[i + 1] & 255) << 8 : 0) | (i + 2 < b.length ? b[i + 2] & 255 : 0);
            text.append(abc.charAt(n >> 18)).append(abc.charAt(n >> 12 & 63))
                    .append(i + 1 < b.length ? abc.charAt(n >> 6 & 63) : '=')
                    .append(i + 2 < b.length ? abc.charAt(n & 63) : '=');
        }
        return text.toString();
    }

    private static void thread(Runnable task) {
        Thread t = new Thread(task, "esm-lan");
        t.setDaemon(true);
        t.start();
    }

    private static void close(AutoCloseable c) {
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }
}
