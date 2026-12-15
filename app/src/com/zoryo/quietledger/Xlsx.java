package com.zoryo.quietledger;

import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

/**
 * 读 xlsx。不引第三方库——项目里没有 Gradle，加一个依赖要手工搬一堆 AAR，
 * 而 xlsx 只是「一个 zip 里几张 XML」，自己拆反而不容易出错。
 *
 * <p>只做账单需要的那点事：取第一张工作表、按行列还原成字符串二维数组。
 * 图表、样式、合并单元格统统不管。
 */
final class Xlsx {

    private Xlsx() {
    }

    static boolean looksLikeZip(byte[] b) {
        return b != null && b.length > 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
    }

    /**
     * @return 行 × 列 的文本
     * @throws IllegalStateException 不是 xlsx，或者是个带密码的压缩包
     */
    static List<List<String>> read(byte[] raw) throws Exception {
        Map<String, byte[]> files = unzip(raw);
        byte[] sheet = null;
        for (String name : files.keySet()) {
            if (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml")) {
                sheet = files.get(name);
                break;
            }
        }
        if (sheet == null) throw new IllegalStateException("不是 xlsx：里面没有工作表");
        List<String> shared = files.containsKey("xl/sharedStrings.xml")
                ? parseShared(files.get("xl/sharedStrings.xml"))
                : new ArrayList<String>();
        return parseSheet(sheet, shared);
    }

    /** 这个 zip 里有哪些条目（用来判断压缩包里装的是 csv 还是 xlsx） */
    static List<String> entries(byte[] raw) {
        List<String> out = new ArrayList<>();
        try {
            ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(raw));
            try {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    out.add(normalize(e.getName()));
                }
            } finally {
                zis.close();
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 从压缩包里取某一个条目 */
    static byte[] entryBytes(byte[] raw, String want) throws Exception {
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(raw));
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (normalize(e.getName()).equals(want)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
                    return bos.toByteArray();
                }
            }
        } finally {
            zis.close();
        }
        return null;
    }

    private static Map<String, byte[]> unzip(byte[] raw) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(raw));
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
                files.put(normalize(e.getName()), bos.toByteArray());
                if (files.size() > 400) break;
            }
        } finally {
            zis.close();
        }
        if (files.isEmpty()) {
            // 带密码的 zip，ZipInputStream 一个条目都读不出来，走到这里
            throw new IllegalStateException("这个压缩包打不开，可能是有密码的那种");
        }
        return files;
    }

    private static String normalize(String name) {
        String s = name == null ? "" : name.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        return s;
    }

    private static List<String> parseShared(byte[] xml) throws Exception {
        final List<String> out = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        SAXParser p = newFactory().newSAXParser();
        p.parse(new ByteArrayInputStream(xml), new DefaultHandler() {
            private boolean inSi, inT;

            @Override
            public void startElement(String uri, String local, String q, Attributes a) {
                if ("si".equals(q)) {
                    inSi = true;
                    cur.setLength(0);
                } else if ("t".equals(q)) {
                    inT = true;
                }
            }

            @Override
            public void endElement(String uri, String local, String q) {
                if ("t".equals(q)) {
                    inT = false;
                } else if ("si".equals(q)) {
                    out.add(cur.toString());
                    inSi = false;
                }
            }

            @Override
            public void characters(char[] ch, int s, int len) {
                if (inSi && inT) cur.append(ch, s, len);
            }
        });
        return out;
    }

    private static List<List<String>> parseSheet(byte[] xml, final List<String> shared) throws Exception {
        final List<List<String>> rows = new ArrayList<>();
        SAXParser p = newFactory().newSAXParser();
        p.parse(new ByteArrayInputStream(xml), new DefaultHandler() {
            private List<String> row;
            private int col = -1;
            private String type;
            private final StringBuilder v = new StringBuilder();
            private final StringBuilder t = new StringBuilder();
            private boolean inV, inT;

            @Override
            public void startElement(String uri, String name, String q, Attributes a) {
                if ("row".equals(q)) {
                    row = new ArrayList<>();
                } else if ("c".equals(q)) {
                    col = colOf(a.getValue("r"));
                    type = a.getValue("t");
                    v.setLength(0);
                    t.setLength(0);
                    inV = false;
                    inT = false;
                } else if ("v".equals(q)) {
                    inV = true;
                } else if ("t".equals(q)) {
                    inT = true;
                }
            }

            @Override
            public void endElement(String uri, String name, String q) {
                if ("v".equals(q)) {
                    inV = false;
                } else if ("t".equals(q)) {
                    inT = false;
                } else if ("c".equals(q)) {
                    String text;
                    if ("s".equals(type)) {
                        int idx = num(v.toString(), -1);
                        text = idx >= 0 && idx < shared.size() ? shared.get(idx) : "";
                    } else if ("inlineStr".equals(type)) {
                        text = t.toString();
                    } else {
                        text = v.toString();
                    }
                    put(row, col, text);
                    col = -1;
                } else if ("row".equals(q)) {
                    if (row != null) rows.add(row);
                    row = null;
                }
            }

            @Override
            public void characters(char[] ch, int s, int len) {
                if (inV) v.append(ch, s, len);
                if (inT) t.append(ch, s, len);
            }
        });
        return rows;
    }

    private static SAXParserFactory newFactory() throws Exception {
        SAXParserFactory f = SAXParserFactory.newInstance();
        f.setNamespaceAware(false);
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
            // 有的实现不认这个特性，不影响读本地账单
        }
        return f;
    }

    /** 把 "B12" 里的列位算成下标：A=0, Z=25, AA=26 */
    static int colOf(String ref) {
        if (ref == null || ref.isEmpty()) return 0;
        int c = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = ref.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                c = c * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                c = c * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return c - 1;
    }

    private static void put(List<String> row, int col, String text) {
        if (row == null || col < 0) return;
        // 中间的空单元格要补齐，否则列会往左串位——账单串列比丢一行更难受
        while (row.size() <= col) row.add("");
        row.set(col, text == null ? "" : text);
    }

    private static int num(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}