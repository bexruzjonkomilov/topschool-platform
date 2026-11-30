import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import javax.imageio.ImageIO;

/** Sertifikatni rasm qilib chizadi va A4 (landshaft) PDF ichiga joylaydi. */
public class Certificate {
    static final int W = 2105, H = 1488, PASS = 70;
    static final Color NAVY = new Color(0x0B1437);
    static final Color GOLD = new Color(0xB88A2E);
    static final Color GREY = new Color(0x5B6175);
    static final Color PILL_BG = new Color(0xF6ECC4);
    static final Color PILL_BORDER = new Color(0xE2DFC8);
    static final Color LINE_GREY = new Color(0xD8DCE6);

    static String grade(int score) {
        return score >= 86 ? "A’LO" : score >= 71 ? "YAXSHI" : "QONIQARLI";
    }

    static byte[] pdf(Store s, Store.User u, Store.Course c) throws IOException {
        return pdf(s, u, c, "http://192.168.1.17:8090");
    }

    static byte[] pdf(Store s, Store.User u, Store.Course c, String baseUrl) throws IOException {
        int score = u.scores.get(c.id);
        int lessonCount = (int) s.lessons.values().stream().filter(l -> l.courseId == c.id).count();
        String dateStr = (u.scoreDates != null && u.scoreDates.get(c.id) != null && !u.scoreDates.get(c.id).isBlank())
                ? u.scoreDates.get(c.id)
                : LocalDate.now().toString();

        var img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);

        BufferedImage bg = read(firstNonBlank(c.certTemplate, s.certBackground));
        if (bg != null) {
            g.drawImage(bg, 0, 0, W, H, null);
        } else {
            drawBaseTemplate(g, s);
        }

        int curY = 528;
        java.util.List<String> nameLines = wrapLines(g, u.name == null ? "" : u.name.trim(), Font.SANS_SERIF, Font.BOLD, 72, W - 360, 2);
        for (String nl : nameLines) {
            centerSans(g, nl, curY, Font.BOLD, 72, NAVY, 0);
            curY += 76;
        }
        int lineY = curY - 40;
        g.setColor(GOLD);
        g.setStroke(new BasicStroke(3));
        g.drawLine(W / 2 - 470, lineY, W / 2 + 470, lineY);

        curY = lineY + 78;
        String descText = "Top School platformasida \"" + c.title + "\" yo‘nalishining "
                + lessonCount + " ta darsini va yakuniy testni "
                + score + "% (" + score + "/100 ball) "
                + "natija bilan muvaffaqiyatli o‘tganligi va amaliy bilimlarni o‘zlashtirganligi uchun berildi.";
        java.util.List<String> descLines = wrapLines(g, descText, Font.SANS_SERIF, Font.PLAIN, 27, W - 380, 3);
        for (String dl : descLines) {
            centerSans(g, dl, curY, Font.PLAIN, 27, GREY, 0);
            curY += 41;
        }

        int boxW = 1340;
        String courseUpper = (c.title == null ? "" : c.title.toUpperCase().trim());
        java.util.List<String> courseLines = wrapLines(g, courseUpper, Font.SANS_SERIF, Font.BOLD, 38, boxW - 80, 2);
        int boxH = Math.max(112, 46 + courseLines.size() * 44);
        int boxX = (W - boxW) / 2;
        int boxY = Math.min(curY + 20, 900);
        g.setColor(PILL_BG);
        g.fill(new RoundRectangle2D.Float(boxX, boxY, boxW, boxH, 24, 24));
        g.setColor(PILL_BORDER);
        g.setStroke(new BasicStroke(2));
        g.draw(new RoundRectangle2D.Float(boxX, boxY, boxW, boxH, 24, 24));
        int cTextY = boxY + 48 + (courseLines.size() == 1 ? 12 : 0);
        for (String cl : courseLines) {
            centerSans(g, cl, cTextY, Font.BOLD, 38, NAVY, 2);
            cTextY += 44;
        }

        int resY = Math.min(boxY + boxH + 62, 1030);
        centerSans(g, "YAKUNIY IMTIHON NATIJASI: " + score + "% (MUVAFFAQIYATLI O‘TDI • " + grade(score) + ")",
                resY, Font.BOLD, 25, GOLD, 2);

        String certId = Store.buildCertId(s, u, c);
        int leftX = 330;
        int midX = 830;
        int footerTopY = Math.max(resY + 125, 1145);
        int lineBottomY = footerTopY + 27;
        int labelBottomY = lineBottomY + 40;

        textSans(g, dateStr, leftX, footerTopY, Font.BOLD, 30, NAVY, 0);
        g.setColor(LINE_GREY);
        g.setStroke(new BasicStroke(2));
        g.drawLine(leftX - 165, lineBottomY, leftX + 165, lineBottomY);
        textSans(g, "Berilgan sana", leftX, labelBottomY, Font.PLAIN, 23, GREY, 0);

        textMono(g, "ID: " + certId, midX, footerTopY, Font.BOLD | Font.ITALIC, 26, GOLD);
        g.setColor(LINE_GREY);
        g.drawLine(midX - 225, lineBottomY, midX + 225, lineBottomY);
        String studentSummary = "O‘quvchi: " + u.name + " - Ball: " + score + "% (" + grade(score) + ")";
        java.util.List<String> footLines = wrapLines(g, studentSummary, Font.SANS_SERIF, Font.PLAIN, 21, 450, 2);
        int fY = labelBottomY;
        for (String fl : footLines) {
            textSans(g, fl, midX, fY, Font.PLAIN, 21, GREY, 0);
            fY += 25;
        }

        String cleanBase = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.replaceAll("/+$", "") : "http://192.168.1.17:8090";
        String pdfUrl = cleanBase + "/cert?id=" + certId;
        drawQrBlock(g, pdfUrl, 1245, 1045, 185);

        g.dispose();

        var jpg = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", jpg);
        return wrap(jpg.toByteArray());
    }

    private static void drawQrBlock(Graphics2D g, String payload, int x, int y, int size) {
        int pad = 14;
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Float(x - pad, y - pad, size + pad * 2, size + pad * 2 + 28, 16, 16));
        g.setColor(LINE_GREY);
        g.setStroke(new BasicStroke(2));
        g.draw(new RoundRectangle2D.Float(x - pad, y - pad, size + pad * 2, size + pad * 2 + 28, 16, 16));

        boolean[][] qr = QrEncoder.encode(payload);
        int n = qr.length;
        double cell = (double) size / n;
        g.setColor(Color.BLACK);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (qr[r][c]) {
                    int x0 = (int) Math.floor(x + c * cell);
                    int y0 = (int) Math.floor(y + r * cell);
                    int x1 = (int) Math.ceil(x + (c + 1) * cell);
                    int y1 = (int) Math.ceil(y + (r + 1) * cell);
                    g.fillRect(x0, y0, Math.max(1, x1 - x0), Math.max(1, y1 - y0));
                }
            }
        }
        textSans(g, "QR PDF Ochish", x + size / 2, y + size + pad + 18, Font.BOLD, 17, GREY, 0);
    }

    static final class QrEncoder {
        private static final int SIZE = 41;
        private static final int TOTAL_CW = 172;
        private static final int DATA_CW = 136;
        private static final int ECC_CW = 36;
        private static final int[] EXP = new int[256];
        private static final int[] LOG = new int[256];

        static {
            int x = 1;
            for (int i = 0; i < 255; i++) {
                EXP[i] = x;
                LOG[x] = i;
                x <<= 1;
                if ((x & 0x100) != 0) x ^= 0x11D;
            }
            EXP[255] = EXP[0];
        }

        private static int gfMul(int a, int b) {
            if (a == 0 || b == 0) return 0;
            return EXP[(LOG[a] + LOG[b]) % 255];
        }

        static boolean[][] encode(String text) {
            byte[] raw = text.getBytes(StandardCharsets.ISO_8859_1);
            if (raw.length > 130) {
                raw = text.getBytes(StandardCharsets.UTF_8);
            }
            int len = Math.min(raw.length, 130);

            var bits = new ArrayList<Integer>();
            pushBits(bits, 0b0100, 4);
            pushBits(bits, len, 8);
            for (int i = 0; i < len; i++) {
                pushBits(bits, raw[i] & 0xFF, 8);
            }
            int maxBits = DATA_CW * 8;
            pushBits(bits, 0, Math.min(4, maxBits - bits.size()));
            while (bits.size() % 8 != 0) bits.add(0);

            byte[] data = new byte[DATA_CW];
            for (int i = 0; i < DATA_CW; i++) {
                int val = 0;
                for (int b = 0; b < 8; b++) {
                    int idx = i * 8 + b;
                    if (idx < bits.size() && bits.get(idx) == 1) {
                        val |= (1 << (7 - b));
                    }
                }
                data[i] = (byte) val;
            }
            int[] padBytes = {0xEC, 0x11};
            int pIdx = 0;
            for (int i = (bits.size() + 7) / 8; i < DATA_CW; i++) {
                data[i] = (byte) padBytes[pIdx++ % 2];
            }

            byte[] ecc = rsEncode(data, ECC_CW);
            byte[] all = new byte[TOTAL_CW];
            System.arraycopy(data, 0, all, 0, DATA_CW);
            System.arraycopy(ecc, 0, all, DATA_CW, ECC_CW);

            boolean[][] grid = new boolean[SIZE][SIZE];
            boolean[][] isFunc = new boolean[SIZE][SIZE];

            drawFinder(grid, isFunc, 0, 0);
            drawFinder(grid, isFunc, SIZE - 7, 0);
            drawFinder(grid, isFunc, 0, SIZE - 7);
            drawAlignment(grid, isFunc, 34, 34);

            for (int i = 8; i < SIZE - 8; i++) {
                boolean dark = (i % 2 == 0);
                grid[6][i] = dark; isFunc[6][i] = true;
                grid[i][6] = dark; isFunc[i][6] = true;
            }

            grid[33][8] = true;
            isFunc[33][8] = true;
            reserveFormat(isFunc);

            int bitPos = 0;
            int totalBits = TOTAL_CW * 8;
            boolean upward = true;
            for (int col = SIZE - 1; col >= 1; col -= 2) {
                if (col == 6) col--;
                for (int step = 0; step < SIZE; step++) {
                    int r = upward ? (SIZE - 1 - step) : step;
                    for (int dx = 0; dx < 2; dx++) {
                        int c = col - dx;
                        if (isFunc[r][c]) continue;
                        boolean dark = false;
                        if (bitPos < totalBits) {
                            int cw = all[bitPos / 8] & 0xFF;
                            dark = ((cw >> (7 - (bitPos % 8))) & 1) == 1;
                            bitPos++;
                        }
                        if ((r + c) % 2 == 0) dark = !dark;
                        grid[r][c] = dark;
                    }
                }
                upward = !upward;
            }

            placeFormat(grid, formatBits(0b01000));
            return grid;
        }

        private static byte[] rsEncode(byte[] data, int eccLen) {
            int[] gen = new int[eccLen + 1];
            gen[0] = 1;
            for (int i = 0; i < eccLen; i++) {
                int factor = EXP[i];
                for (int j = eccLen; j >= 1; j--) {
                    gen[j] = gen[j] ^ gfMul(gen[j - 1], factor);
                }
            }
            int[] reg = new int[eccLen];
            for (byte b : data) {
                int d = b & 0xFF;
                int top = d ^ reg[0];
                System.arraycopy(reg, 1, reg, 0, eccLen - 1);
                reg[eccLen - 1] = 0;
                for (int i = 0; i < eccLen; i++) {
                    reg[i] ^= gfMul(gen[i + 1], top);
                }
            }
            byte[] out = new byte[eccLen];
            for (int i = 0; i < eccLen; i++) out[i] = (byte) reg[i];
            return out;
        }

        private static int formatBits(int data5) {
            int v = data5 << 10;
            int poly = 0b10100110111;
            for (int i = 14; i >= 10; i--) {
                if (((v >> i) & 1) != 0) {
                    v ^= (poly << (i - 10));
                }
            }
            return ((data5 << 10) | v) ^ 0b101010000010010;
        }

        private static void reserveFormat(boolean[][] isFunc) {
            for (int i = 0; i < 9; i++) {
                if (i < SIZE) { isFunc[8][i] = true; isFunc[i][8] = true; }
            }
            for (int i = 0; i < 8; i++) {
                isFunc[8][SIZE - 1 - i] = true;
                isFunc[SIZE - 1 - i][8] = true;
            }
        }

        private static void placeFormat(boolean[][] g, int bits15) {
            int[][] aroundTopLeft = {
                    {8, 0}, {8, 1}, {8, 2}, {8, 3}, {8, 4}, {8, 5}, {8, 7}, {8, 8},
                    {7, 8}, {5, 8}, {4, 8}, {3, 8}, {2, 8}, {1, 8}, {0, 8}
            };
            for (int i = 0; i < 15; i++) {
                boolean dark = ((bits15 >> (14 - i)) & 1) == 1;
                g[aroundTopLeft[i][0]][aroundTopLeft[i][1]] = dark;
            }
            for (int i = 0; i < 7; i++) {
                boolean dark = ((bits15 >> (14 - i)) & 1) == 1;
                g[SIZE - 1 - i][8] = dark;
            }
            for (int i = 7; i < 15; i++) {
                boolean dark = ((bits15 >> (14 - i)) & 1) == 1;
                g[8][SIZE - 15 + i] = dark;
            }
        }

        private static void drawFinder(boolean[][] g, boolean[][] f, int r0, int c0) {
            for (int r = -1; r <= 7; r++) {
                for (int c = -1; c <= 7; c++) {
                    int rr = r0 + r, cc = c0 + c;
                    if (rr < 0 || cc < 0 || rr >= SIZE || cc >= SIZE) continue;
                    f[rr][cc] = true;
                    boolean dark = (r >= 0 && r <= 6 && c >= 0 && c <= 6)
                            && (r == 0 || r == 6 || c == 0 || c == 6 || (r >= 2 && r <= 4 && c >= 2 && c <= 4));
                    g[rr][cc] = dark;
                }
            }
        }

        private static void drawAlignment(boolean[][] g, boolean[][] f, int cr, int cc) {
            for (int r = -2; r <= 2; r++) {
                for (int c = -2; c <= 2; c++) {
                    int rr = cr + r, cIdx = cc + c;
                    f[rr][cIdx] = true;
                    g[rr][cIdx] = (Math.abs(r) == 2 || Math.abs(c) == 2 || (r == 0 && c == 0));
                }
            }
        }

        private static void pushBits(ArrayList<Integer> out, int val, int count) {
            for (int i = count - 1; i >= 0; i--) {
                out.add((val >> i) & 1);
            }
        }
    }

    private static void drawBaseTemplate(Graphics2D g, Store s) {
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, W, H);

        g.setColor(NAVY);
        g.setStroke(new BasicStroke(24));
        g.drawRect(36, 36, W - 72, H - 72);

        g.setColor(GOLD);
        g.setStroke(new BasicStroke(5));
        g.drawRect(82, 82, W - 164, H - 164);

        g.setColor(LINE_GREY);
        g.setStroke(new BasicStroke(2));
        g.drawRect(102, 102, W - 204, H - 204);

        int badgeW = 200, badgeH = 185;
        int badgeX = (W - badgeW) / 2, badgeY = 120;
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Float(badgeX, badgeY, badgeW, badgeH, 28, 28));
        g.setColor(NAVY);
        g.setStroke(new BasicStroke(8));
        g.draw(new RoundRectangle2D.Float(badgeX, badgeY, badgeW, badgeH, 28, 28));

        BufferedImage logo = read(s.logo);
        if (logo != null) {
            double k = Math.min((badgeW - 36.0) / logo.getWidth(), (badgeH - 36.0) / logo.getHeight());
            int lw = Math.max(1, (int) (logo.getWidth() * k));
            int lh = Math.max(1, (int) (logo.getHeight() * k));
            g.drawImage(logo, badgeX + (badgeW - lw) / 2, badgeY + (badgeH - lh) / 2, lw, lh, null);
        }

        centerSans(g, "TOP SCHOOL ONLAYN MAKTABI", 350, Font.BOLD, 28, NAVY, 4);
        centerSerif(g, "CERTIFICATE OF COMPLETION", 415, Font.BOLD | Font.ITALIC, 62, GOLD);
        centerSans(g, "USHBU SERTIFIKAT QUYIDAGI O‘QUVCHIGA TOPSHIRILADI", 460, Font.PLAIN, 23, GREY, 3);

        int stampCenterX = 1690;
        int stampCenterY = 1135;
        int outerR = 142;
        int innerR = 126;

        g.setColor(Color.WHITE);
        g.fillOval(stampCenterX - outerR, stampCenterY - outerR, outerR * 2, outerR * 2);

        g.setColor(NAVY);
        g.setStroke(new BasicStroke(12));
        g.drawOval(stampCenterX - outerR, stampCenterY - outerR, outerR * 2, outerR * 2);

        g.setColor(GOLD);
        g.setStroke(new BasicStroke(3));
        g.drawOval(stampCenterX - innerR, stampCenterY - innerR, innerR * 2, innerR * 2);

        if (logo != null) {
            double k = Math.min(148.0 / logo.getWidth(), 128.0 / logo.getHeight());
            int sw = Math.max(1, (int) (logo.getWidth() * k));
            int sh = Math.max(1, (int) (logo.getHeight() * k));
            g.drawImage(logo, stampCenterX - sw / 2, stampCenterY - sh / 2 - 12, sw, sh, null);
        }
        centerSansAt(g, "TOP SCHOOL", stampCenterX, stampCenterY + 84, Font.BOLD, 26, NAVY, 2);
        textSans(g, "Rasmiy tasdiq", stampCenterX, 1345, Font.PLAIN, 22, GREY, 0);
    }

    private static java.util.List<String> wrapLines(Graphics2D g, String text, String family, int style, int size, int maxWidth, int maxLines) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null || text.isBlank()) {
            out.add("");
            return out;
        }
        Font font = new Font(family, style, size);
        FontMetrics fm = g.getFontMetrics(font);
        String[] words = text.trim().split("\\s+");
        StringBuilder current = new StringBuilder();
        for (String w : words) {
            if (out.size() >= maxLines) break;
            String candidate = current.length() == 0 ? w : current + " " + w;
            if (fm.stringWidth(candidate) <= maxWidth || current.length() == 0) {
                current = new StringBuilder(candidate);
            } else {
                out.add(current.toString());
                current = new StringBuilder(w);
            }
        }
        if (out.size() < maxLines && current.length() > 0) {
            out.add(current.toString());
        }
        if (out.size() == maxLines && fm.stringWidth(out.get(maxLines - 1)) > maxWidth) {
            String last = out.get(maxLines - 1);
            while (last.length() > 1 && fm.stringWidth(last + "...") > maxWidth) {
                last = last.substring(0, last.length() - 1);
            }
            out.set(maxLines - 1, last + "...");
        }
        return out;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return null;
    }

    private static BufferedImage read(String file) {
        if (file == null || file.isBlank()) return null;
        try { return ImageIO.read(Store.UPLOADS.resolve(file).toFile()); }
        catch (IOException e) { return null; }
    }

    private static void centerSans(Graphics2D g, String t, int y, int style, int size, Color color, int tracking) {
        text(g, Font.SANS_SERIF, t, W / 2, y, style, size, color, tracking);
    }

    private static void centerSansAt(Graphics2D g, String t, int cx, int y, int style, int size, Color color, int tracking) {
        text(g, Font.SANS_SERIF, t, cx, y, style, size, color, tracking);
    }

    private static void centerSerif(Graphics2D g, String t, int y, int style, int size, Color color) {
        text(g, Font.SERIF, t, W / 2, y, style, size, color, 0);
    }

    private static void textSans(Graphics2D g, String t, int cx, int y, int style, int size, Color color, int tracking) {
        text(g, Font.SANS_SERIF, t, cx, y, style, size, color, tracking);
    }

    private static void textMono(Graphics2D g, String t, int cx, int y, int style, int size, Color color) {
        text(g, Font.MONOSPACED, t, cx, y, style, size, color, 0);
    }

    private static void text(Graphics2D g, String family, String t, int cx, int y, int style, int size, Color color, int tracking) {
        if (t == null) t = "";
        Font f = new Font(family, style, size);
        Rectangle2D r = f.getStringBounds(t, g.getFontRenderContext());
        int maxW = W - 260;
        if (r.getWidth() > maxW && r.getWidth() > 0) {
            f = f.deriveFont((float) (size * maxW / r.getWidth()));
            r = f.getStringBounds(t, g.getFontRenderContext());
        }
        g.setFont(f);
        g.setColor(color);
        if (tracking <= 0) {
            g.drawString(t, (float) (cx - r.getWidth() / 2), y);
        } else {
            double totalW = r.getWidth() + Math.max(0, t.length() - 1) * tracking;
            float curX = (float) (cx - totalW / 2);
            for (int i = 0; i < t.length(); i++) {
                String ch = String.valueOf(t.charAt(i));
                g.drawString(ch, curX, y);
                curX += (float) f.getStringBounds(ch, g.getFontRenderContext()).getWidth() + tracking;
            }
        }
    }

    private static byte[] wrap(byte[] jpg) throws IOException {
        var out = new ByteArrayOutputStream();
        var offsets = new ArrayList<Integer>();
        String draw = "q 842 0 0 595 0 0 cm /Im Do Q";
        put(out, "%PDF-1.4\n");
        offsets.add(out.size()); put(out, "1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n");
        offsets.add(out.size()); put(out, "2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n");
        offsets.add(out.size()); put(out, "3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 842 595]/Resources<</XObject<</Im 4 0 R>>>>/Contents 5 0 R>>endobj\n");
        offsets.add(out.size()); put(out, "4 0 obj<</Type/XObject/Subtype/Image/Width " + W + "/Height " + H
                + "/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length " + jpg.length + ">>stream\n");
        out.write(jpg); put(out, "\nendstream endobj\n");
        offsets.add(out.size()); put(out, "5 0 obj<</Length " + draw.length() + ">>stream\n" + draw + "\nendstream endobj\n");
        int xref = out.size();
        put(out, "xref\n0 6\n0000000000 65535 f \n");
        for (int o : offsets) put(out, String.format("%010d 00000 n \n", o));
        put(out, "trailer<</Size 6/Root 1 0 R>>\nstartxref\n" + xref + "\n%%EOF");
        return out.toByteArray();
    }

    private static void put(OutputStream o, String s) throws IOException {
        o.write(s.getBytes(StandardCharsets.US_ASCII));
    }
}
