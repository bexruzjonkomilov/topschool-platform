import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Ai {
    static final String[] MODELS = {"gemini-3.5-flash-lite", "gemini-3.5-flash"};
    static final String API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    static String ask(Store.User me, String lessons, Map<String, String> f) throws Exception {
        String apiKey = "";
        Path keyFile = Store.DIR.resolve("ai-key.txt");
        if (Files.exists(keyFile)) {
            apiKey = Files.readString(keyFile).trim();
        }
        if (apiKey.isEmpty()) {
            String envKey = System.getenv("GEMINI_API_KEY");
            if (envKey != null) {
                apiKey = envKey.trim();
            }
        }
        if (apiKey.isEmpty()) {
            throw new Main.Fail(400, "AI hali ulanmagan (GEMINI_API_KEY yoki data/ai-key.txt yo‘q)");
        }

        String question = Main.need(f, "message").trim();
        if (question.isEmpty()) {
            throw new Main.Fail(400, "Savol matni bo‘sh bo‘lishi mumkin emas");
        }
        if (question.length() > 4000) {
            throw new Main.Fail(400, "Savol juda uzun");
        }

        String system = "Sen Top School Academy o‘quv yordamchisisan. "
                + "O‘quvchiga istalgan vaqtda, aniq, xatosiz, tushunarli va o‘zbek tilida tezkor javob ber. "
                + "Zarur bo‘lganda internetdagi dolzarb va tekshirilgan ma'lumotlardan foydalan. "
                + "Agar o‘quvchi murakkab mavzu yoki masala so‘rasa, avval sodda qilib tushuntir va aniq xulosa ber.\n"
                + "Studentning darslari:\n" + cut(lessons, 2000);

        StringBuilder conv = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            String q = f.get("q" + i);
            String a = f.get("a" + i);
            if (q == null || a == null || q.isBlank() || a.isBlank()) {
                continue;
            }
            conv.append("{\"role\":\"user\",\"parts\":[{\"text\":").append(Json.write(cut(q, 1000))).append("}]},");
            conv.append("{\"role\":\"model\",\"parts\":[{\"text\":").append(Json.write(cut(a, 1500))).append("}]},");
        }
        conv.append("{\"role\":\"user\",\"parts\":[{\"text\":").append(Json.write(question)).append("}]}");

        String payload = "{"
                + "\"system_instruction\":{\"parts\":[{\"text\":" + Json.write(system) + "}]},"
                + "\"contents\":[" + conv + "],"
                + "\"tools\":[{\"google_search\":{}}],"
                + "\"generationConfig\":{\"temperature\":0.3,\"maxOutputTokens\":2048}"
                + "}";

        int lastStatus = 502;
        boolean networkIssue = false;
        String lastErrorDetail = "";

        for (String model : MODELS) {
            String url = API_BASE + model + ":generateContent?key=" + apiKey;
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(25))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            int attempts = 2;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                HttpResponse<String> r;
                try {
                    r = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (IOException e) {
                    networkIssue = true;
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    System.out.println("AI aloqa xatosi [" + model + ", " + attempt + "-urinish]: " + msg);
                    if (attempt < attempts) {
                        sleepMs(400L);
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
                lastErrorDetail = r.body();

                if (r.statusCode() == 503 || r.statusCode() == 429 || r.statusCode() >= 500) {
                    if (attempt < attempts) {
                        sleepMs(500L);
                        continue;
                    }
                    break;
                }
                break;
            }
        }

        if (networkIssue) {
            throw new Main.Fail(502, "Internet yoki Gemini serverga ulanishda vaqtinchalik kechikish bo‘ldi. Qayta yuboring.");
        }
        String detail = lastErrorDetail == null ? "" : lastErrorDetail.replaceAll("\\s+", " ").trim();
        if (detail.length() > 300) detail = detail.substring(0, 300) + "...";
        throw new Main.Fail(502, "AI vaqtincha javob bermadi (xato " + lastStatus + "). " + (detail.isEmpty() ? "Kalit yoki kvotani tekshiring." : detail));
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
