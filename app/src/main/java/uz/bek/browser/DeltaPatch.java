package uz.bek.browser;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/**
 * Собирает новый APK из установленного по дельте от CI (формат — в scripts/make_delta.py).
 * Результат проверяется по sha256 и по размеру; при любом несовпадении — исключение.
 */
final class DeltaPatch {

    private static final int OP_END = 0;
    private static final int OP_COPY = 1;
    private static final int OP_LITERAL = 2;

    private DeltaPatch() {
    }

    static void apply(File oldApk, File delta, File out) throws IOException {
        MessageDigest md = sha256();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                     new GZIPInputStream(new FileInputStream(delta), 64 * 1024), 256 * 1024));
             RandomAccessFile old = new RandomAccessFile(oldApk, "r");
             OutputStream o = new BufferedOutputStream(new FileOutputStream(out, false), 256 * 1024)) {

            byte[] magic = new byte[4];
            in.readFully(magic);
            if (magic[0] != 'B' || magic[1] != 'K' || magic[2] != 'D' || magic[3] != '1') {
                throw new IOException("неизвестный формат дельты");
            }
            long newSize = in.readLong();
            byte[] expected = new byte[32];
            in.readFully(expected);

            byte[] buf = new byte[256 * 1024];
            long written = 0;
            while (true) {
                int op = in.readUnsignedByte();
                if (op == OP_END) {
                    break;
                } else if (op == OP_COPY) {
                    long off = in.readLong();
                    long len = in.readLong();
                    old.seek(off);
                    while (len > 0) {
                        int n = (int) Math.min(buf.length, len);
                        old.readFully(buf, 0, n);
                        o.write(buf, 0, n);
                        md.update(buf, 0, n);
                        len -= n;
                        written += n;
                    }
                } else if (op == OP_LITERAL) {
                    long len = in.readLong();
                    while (len > 0) {
                        int n = (int) Math.min(buf.length, len);
                        in.readFully(buf, 0, n);
                        o.write(buf, 0, n);
                        md.update(buf, 0, n);
                        len -= n;
                        written += n;
                    }
                } else {
                    throw new IOException("повреждённая дельта (операция " + op + ")");
                }
            }
            if (written != newSize) {
                throw new IOException("дельта дала " + written + " байт вместо " + newSize);
            }
            if (!Arrays.equals(md.digest(), expected)) {
                throw new IOException("контрольная сумма после сборки не совпала");
            }
        }
    }

    static String sha256Hex(File f) throws IOException {
        MessageDigest md = sha256();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}
