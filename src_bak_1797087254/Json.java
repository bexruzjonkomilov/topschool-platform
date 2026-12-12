import java.util.*;

/** Kichik JSON yozuvchi (tashqi kutubxonasiz). */
public class Json {
    static Map<String, Object> obj(Object... kv) {
        var m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static String write(Object o) {
        if (o == null) return "null";
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        if (o instanceof Map<?, ?> m) {
            var j = new StringJoiner(",", "{", "}");
            m.forEach((k, v) -> j.add(write(k.toString()) + ":" + write(v)));
            return j.toString();
        }
        if (o instanceof Collection<?> c) {
            var j = new StringJoiner(",", "[", "]");
            c.forEach(v -> j.add(write(v)));
            return j.toString();
        }
        var b = new StringBuilder("\"");
        for (char ch : o.toString().toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 32) b.append(String.format("\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }
}
