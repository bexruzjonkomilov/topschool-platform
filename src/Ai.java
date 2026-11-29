import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Ai {
    static final String[] MODELS = {"gemini-3.8-flash"};
    static final String API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    static final int DAILY_LIMIT = 30;
    private static final Map<String, Integer> used = new HashMap<>();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    static String ask(Store.User me, String lessons, Map<String, String> f) throws Exception {
        Path keyFile = Store.DIR.resolve("ai-key.txt");
        if (!Files.exists(keyFile)) {
            throw new Main.Fail(400, "AI hali ulanmagan (data/ai-key.txt yo‘q)");
        }
        String apiKey = Files.readString(keyFile).trim();
        if (apiKey.isEmpty()) {
            throw new Main.Fail(400, "data/ai-key.txt bo‘sh");
        }

        String question = Main.need(f, "message").trim();
        if (question.isEmpty()) {
            throw new Main.Fail(400, "Savol matni bo‘sh bo‘lishi mumkin emas");
        }
        if (question.length() > 2000) {
            throw new Main.Fail(400, "Savol juda uzun");
        }

        synchronized (used) {
            if ("STUDENT".equals(me.role) && used.merge(me.id + "|" + LocalDate.now(), 1, Integer::sum) > DAILY_LIMIT) {
                throw new Main.Fail(429, "Bugungi savollar limiti tugadi");
            }
        }

        String system = "Sen Top School Academy o‘quv yordamchisisan. Faqat matn ko‘rinishida, "
                + "o‘zbek tilida sodda, aniq va tushunarli javob ber. "
                + "Faqat o‘quv yo‘nalishlariga oid savollarga javob ber: SMM, Targetolog, Moliyaviy tushuncha, "
                + "Buxgalteriya, Kompyuter savodxonligi, Sun'iy intellekt, Grafik dizaynerlik, "
                + "Maqola va tezis yozish, Sotuv strategiyalari va Trading. "
                + "Ishonching komil bo‘lmasa, buni ochiq ayt va o‘qituvchidan so‘rashni tavsiya qil; "
                + "hech narsani o‘ylab topma. Student imtihon yoki test savolini yechib berishni so‘rasa, "
                + "tayyor javobni aytma, mavzuni tushuntir.\n"
                + "Studentning darslari:\n" + cut(lessons, 2000);

        StringBuilder conv = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            String q = f.get("q" + i);
            String a = f.get("a" + i);
            if (q == null || a == null || q.isBlank() || a.isBlank()) {
                continue;
            }
            conv.append("{\"role\":\"user\",\"parts\":[{\"text\":").append(Json.write(cut(q, 800))).append("}]},");
            conv.append("{\"role\":\"model\",\"parts\":[{\"text\":").append(Json.write(cut(a, 1200))).append("}]},");
        }
        conv.append("{\"role\":\"user\",\"parts\":[{\"text\":").append(Json.write(question)).append("}]}");

        String payload = "{"
                + "\"system_instruction\":{\"parts\":[{\"text\":" + Json.write(system) + "}]},"
                + "\"contents\":[" + conv + "],"
                + "\"generationConfig\":{\"temperature\":0.3,\"maxOutputTokens\":700}"
                + "}";

        int lastStatus = 502;
        boolean networkIssue = false;

        for (String model : MODELS) {
            String url = API_BASE + model + ":generateContent?key=" + apiKey;
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            int attempts = 6;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                HttpResponse<String> r;
                try {
                    r = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (IOException e) {
                    networkIssue = true;
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    System.out.println("AI aloqa xatosi [" + model + ", " + attempt + "-urinish]: " + msg);
                    if (attempt < attempts) {
                        sleepMs(1000L);
                        continue;
                    }
                    break;
                }

                if (r.statusCode() == 200) {
                    String parsed = extractText(r.body());
                    return parsed.isBlank() ? "Javob olinmadi, savolni boshqacha yozib ko‘ring." : parsed.trim();
                }

                lastStatus = r.statusCode();
                System.out.println("AI xatosi [" + model + ", " + attempt + "-urinish] " + r.statusCode() + ": " + r.body());

                if (r.statusCode() == 503 || r.statusCode() == 429 || r.statusCode() >= 500) {
                    if (attempt < attempts) {
                        sleepMs(1200L);
                        continue;
                    }
                    break;
                }
                throw new Main.Fail(502, "AI javob bermadi (xato " + r.statusCode() + ")");
            }
        }

        if (networkIssue) {
            throw new Main.Fail(502, "Gemini server javobi kechikdi (yuklama yuqori). Birozdan keyin qayta yuboring");
        }
        throw new Main.Fail(502, "Gemini vaqtincha band, birozdan keyin qayta urinib ko‘ring (xato " + lastStatus + ")");
    }

    private static void sleepMs(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static String extractText(String body) {
        Matcher m = Pattern.compile("\"text\"\\s*:\\s*\"((?:[^\"\\\\]++|\\\\.)*+)\"").matcher(body);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String part = unescape(m.group(1));
            if (!part.isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(part);
            }
        }
        return sb.toString();
    }

    static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (i + 1 >= s.length()) {
                b.append('\\');
                break;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 'n' -> b.append('\n');
                case 'r' -> b.append('\r');
                case 't' -> b.append('\t');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'u' -> {
                    if (i + 4 < s.length()) {
                        b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                        i += 4;
                    } else {
                        b.append("\\u");
                    }
                }
                default -> b.append(n);
            }
        }
        return b.toString();
    }
}