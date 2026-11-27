package com.kumo.browser.webapk;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Creates an unsigned APK from the template: rewrites strings in the binary AndroidManifest.xml
 * (package name, label) and replaces the icon PNG. Pure Java so it can be unit tested on the JVM.
 */
public final class WebApkBuilder {
    private WebApkBuilder() {}

    public static final String PLACEHOLDER_PACKAGE = "com.kumo.webapk.placeholder";
    public static final String PLACEHOLDER_LABEL = "KUMO_WEBAPK_LABEL";

    /** Build the unsigned APK into {@code out}. */
    public static void build(InputStream template, OutputStream out, Map<String, String> replacements,
                             byte[] iconPng) throws IOException {
        ZipInputStream zin = new ZipInputStream(template);
        ZipOutputStream zout = new ZipOutputStream(out);
        ZipEntry e;
        while ((e = zin.getNextEntry()) != null) {
            String name = e.getName();
            if (name.startsWith("META-INF/")) continue;
            byte[] data = readAll(zin);
            if (name.equals("AndroidManifest.xml")) {
                data = patchStrings(data, replacements);
            } else if (iconPng != null && name.endsWith(".png") && isPng(data)) {
                data = iconPng;
            }
            boolean store = name.equals("resources.arsc") || name.endsWith(".png");
            ZipEntry ne = new ZipEntry(name);
            ne.setTime(0);
            if (store) {
                CRC32 crc = new CRC32();
                crc.update(data);
                ne.setMethod(ZipEntry.STORED);
                ne.setSize(data.length);
                ne.setCompressedSize(data.length);
                ne.setCrc(crc.getValue());
            } else {
                ne.setMethod(ZipEntry.DEFLATED);
            }
            zout.putNextEntry(ne);
            zout.write(data);
            zout.closeEntry();
        }
        zout.finish();
        zout.flush();
    }

    private static boolean isPng(byte[] d) {
        return d.length > 8 && (d[0] & 0xff) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G';
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    // ---------------------------------------------------------------------------------------
    // Binary XML (AXML) string pool rewriting
    // ---------------------------------------------------------------------------------------

    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int UTF8_FLAG = 1 << 8;

    /** Replaces whole strings in the AXML string pool (exact matches only). */
    public static byte[] patchStrings(byte[] axml, Map<String, String> replacements) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        int fileHeaderSize = b.getShort(2) & 0xffff;
        int pos = fileHeaderSize;
        int chunkType = b.getShort(pos) & 0xffff;
        if (chunkType != RES_STRING_POOL_TYPE) throw new IOException("string pool not found");
        int headerSize = b.getShort(pos + 2) & 0xffff;
        int chunkSize = b.getInt(pos + 4);
        int stringCount = b.getInt(pos + 8);
        int styleCount = b.getInt(pos + 12);
        int flags = b.getInt(pos + 16);
        int stringsStart = b.getInt(pos + 20);
        int stylesStart = b.getInt(pos + 24);
        boolean utf8 = (flags & UTF8_FLAG) != 0;

        List<String> strings = new ArrayList<>(stringCount);
        int offsetsPos = pos + headerSize;
        for (int i = 0; i < stringCount; i++) {
            int off = b.getInt(offsetsPos + i * 4);
            strings.add(readString(b, pos + stringsStart + off, utf8));
        }
        // style data (rarely present in manifests) is kept as-is
        byte[] styleOffsets = new byte[styleCount * 4];
        System.arraycopy(axml, offsetsPos + stringCount * 4, styleOffsets, 0, styleOffsets.length);
        byte[] styleData = new byte[0];
        if (styleCount > 0 && stylesStart > 0) {
            styleData = new byte[chunkSize - stylesStart];
            System.arraycopy(axml, pos + stylesStart, styleData, 0, styleData.length);
        }

        boolean changed = false;
        for (int i = 0; i < strings.size(); i++) {
            String r = replacements.get(strings.get(i));
            if (r != null) { strings.set(i, r); changed = true; }
        }
        if (!changed) throw new IOException("placeholders not found in manifest");

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[stringCount];
        for (int i = 0; i < stringCount; i++) {
            offsets[i] = data.size();
            writeString(data, strings.get(i), utf8);
        }
        while (data.size() % 4 != 0) data.write(0);
        byte[] strData = data.toByteArray();

        int newStringsStart = headerSize + stringCount * 4 + styleCount * 4;
        int newStylesStart = styleCount > 0 ? newStringsStart + strData.length : 0;
        int newChunkSize = newStringsStart + strData.length + styleData.length;

        ByteBuffer nb = ByteBuffer.allocate(axml.length - chunkSize + newChunkSize).order(ByteOrder.LITTLE_ENDIAN);
        nb.put(axml, 0, pos);
        // chunk header
        nb.putShort((short) RES_STRING_POOL_TYPE);
        nb.putShort((short) headerSize);
        nb.putInt(newChunkSize);
        nb.putInt(stringCount);
        nb.putInt(styleCount);
        nb.putInt(flags & ~1); // clear SORTED flag
        nb.putInt(newStringsStart);
        nb.putInt(newStylesStart);
        for (int i = 28; i < headerSize; i++) nb.put(axml[pos + i]);
        for (int off : offsets) nb.putInt(off);
        nb.put(styleOffsets);
        nb.put(strData);
        nb.put(styleData);
        nb.put(axml, pos + chunkSize, axml.length - pos - chunkSize);
        nb.putInt(4, nb.capacity()); // file size
        return nb.array();
    }

    private static String readString(ByteBuffer b, int p, boolean utf8) {
        if (utf8) {
            int[] r = decodeLength8(b, p);      // char count
            p += r[1];
            int[] r2 = decodeLength8(b, p);     // byte count
            p += r2[1];
            byte[] bytes = new byte[r2[0]];
            for (int i = 0; i < bytes.length; i++) bytes[i] = b.get(p + i);
            return new String(bytes, StandardCharsets.UTF_8);
        } else {
            int len = b.getShort(p) & 0xffff;
            p += 2;
            if ((len & 0x8000) != 0) {
                len = ((len & 0x7fff) << 16) | (b.getShort(p) & 0xffff);
                p += 2;
            }
            char[] c = new char[len];
            for (int i = 0; i < len; i++) c[i] = (char) (b.getShort(p + i * 2) & 0xffff);
            return new String(c);
        }
    }

    private static int[] decodeLength8(ByteBuffer b, int p) {
        int v = b.get(p) & 0xff;
        if ((v & 0x80) != 0) return new int[]{((v & 0x7f) << 8) | (b.get(p + 1) & 0xff), 2};
        return new int[]{v, 1};
    }

    private static void writeLength8(ByteArrayOutputStream o, int len) {
        if (len > 0x7f) { o.write(((len >> 8) & 0x7f) | 0x80); o.write(len & 0xff); }
        else o.write(len);
    }

    private static void writeString(ByteArrayOutputStream o, String s, boolean utf8) {
        if (utf8) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            writeLength8(o, s.length());
            writeLength8(o, bytes.length);
            o.write(bytes, 0, bytes.length);
            o.write(0);
        } else {
            int len = s.length();
            if (len > 0x7fff) {
                int hi = ((len >> 16) & 0x7fff) | 0x8000;
                o.write(hi & 0xff); o.write(hi >> 8);
            }
            o.write(len & 0xff); o.write((len >> 8) & 0xff);
            for (int i = 0; i < len; i++) { char c = s.charAt(i); o.write(c & 0xff); o.write(c >> 8); }
            o.write(0); o.write(0);
        }
    }
}
