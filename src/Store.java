import java.io.*;
import java.nio.file.*;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Barcha ma'lumotlar: data/db.bin faylida saqlanadi. */
public class Store implements Serializable {
    private static final long serialVersionUID = 1L;
    static final Path DIR = Path.of("data");
    static final Path UPLOADS = DIR.resolve("uploads");
    static final Path BACKUPS = Path.of("backups");

    // >>> OWNER PAROLINI SHU YERGA YOZING (kamida 6 belgi) <<<
    static final String OWNER_PAROL = "bexruzjon01";

    public static class User implements Serializable {
        private static final long serialVersionUID = 1L;
        int id; String login, name, role; byte[] salt, hash;
        Set<Integer> courses = new HashSet<>();
        Set<Integer> completedLessons = new HashSet<>();
        Map<Integer, Integer> scores = new HashMap<>();
        Map<Integer, String> scoreDates = new HashMap<>();
    }

    public static class Course implements Serializable {
        private static final long serialVersionUID = 1L;
        int id; String title, icon;
        String certTemplate;
        String certCode;
    }

    public static class Lesson implements Serializable {
        private static final long serialVersionUID = 1L;
        int id, courseId; String title, text, video;
    }

    public static class Assignment implements Serializable {
        private static final long serialVersionUID = 1L;
        int id, courseId; String title, description, dueDate;
    }

    public static class Submission implements Serializable {
        private static final long serialVersionUID = 1L;
        int id, assignmentId, studentId;
        String answer, link, updatedAt, feedback;
        Integer grade;
    }

    public static class AuditEntry implements Serializable {
        private static final long serialVersionUID = 1L;
        String time, actor, role, action, detail;
    }

    int nextId = 1;
    final Map<Integer, User> users = new LinkedHashMap<>();
    final Map<Integer, Course> courses = new LinkedHashMap<>();
    final Map<Integer, Lesson> lessons = new LinkedHashMap<>();
    final Map<String, String> attendance = new HashMap<>();
    final Map<Integer, Assignment> assignments = new LinkedHashMap<>();
    final Map<String, Submission> submissions = new LinkedHashMap<>();
    final List<AuditEntry> auditLogs = new ArrayList<>();
    String homeVideo, logo, certBackground;

    static String normalizeAttendance(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Boolean b) return b ? "PRESENT" : "ABSENT";
        String s = String.valueOf(raw).trim().toUpperCase();
        return switch (s) {
            case "PRESENT", "BOR", "K", "1", "TRUE" -> "PRESENT";
            case "EXCUSED", "SABABLI", "S", "2" -> "EXCUSED";
            case "ABSENT", "NB", "YOQ", "YO‘Q", "0", "FALSE" -> "ABSENT";
            default -> null;
        };
    }

    static String buildCertId(Store s, User u, Course c) {
        String code = (c.certCode != null && !c.certCode.isBlank())
                ? c.certCode.toUpperCase()
                : String.format("C%02d", c.id);
        String dateStr = (u.scoreDates != null && u.scoreDates.get(c.id) != null && !u.scoreDates.get(c.id).isBlank())
                ? u.scoreDates.get(c.id)
                : LocalDate.now().toString();
        String year = dateStr.length() >= 4 ? dateStr.substring(0, 4) : String.valueOf(LocalDate.now().getYear());
        return "TS-" + year + "-" + code + "-" + String.format("%04d", u.id);
    }

    void addAudit(User actor, String action, String detail) {
        if (auditLogs == null) return;
        var e = new AuditEntry();
        e.time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        e.actor = actor != null ? actor.name + " (@" + actor.login + ")" : "Tizim";
        e.role = actor != null ? actor.role : "SYSTEM";
        e.action = action;
        e.detail = detail;
        auditLogs.add(0, e);
        if (auditLogs.size() > 500) {
            auditLogs.subList(500, auditLogs.size()).clear();
        }
    }

    private static <T> void ensureField(Store target, String fieldName, T defaultValue) {
        try {
            var f = Store.class.getDeclaredField(fieldName);
            f.setAccessible(true);
            if (f.get(target) == null) {
                f.set(target, defaultValue);
            }
        } catch (ReflectiveOperationException ignored) { }
    }

    static Store load() throws Exception {
        Files.createDirectories(UPLOADS);
        Files.createDirectories(BACKUPS);
        Path seedDir = Path.of("seed-data");
        Path seedUploads = seedDir.resolve("uploads");
        if (Files.isDirectory(seedUploads)) {
            try (var stream = Files.list(seedUploads)) {
                stream.filter(Files::isRegularFile).forEach(srcFile -> {
                    Path dstFile = UPLOADS.resolve(srcFile.getFileName());
                    if (!Files.exists(dstFile)) {
                        try {
                            Files.copy(srcFile, dstFile, StandardCopyOption.REPLACE_EXISTING);
                        } catch (Exception ignored) {}
                    }
                });
            }
        }
        Path db = DIR.resolve("db.bin");
        Path seedDb = seedDir.resolve("db.bin");
        Path exam = DIR.resolve("exam.bin");
        Path seedExam = seedDir.resolve("exam.bin");
        if (!Files.exists(db) && Files.exists(seedDb)) {
            Files.copy(seedDb, db, StandardCopyOption.REPLACE_EXISTING);
        }
        if (!Files.exists(exam) && Files.exists(seedExam)) {
            Files.copy(seedExam, exam, StandardCopyOption.REPLACE_EXISTING);
        }
        Store s;
        if (Files.exists(db)) {
            try (var in = new ObjectInputStream(Files.newInputStream(db))) {
                s = (Store) in.readObject();
            }
        } else {
            s = new Store();
            String[][] list = {
                    {"📱", "SMM", "SMM"},
                    {"🎯", "Targetolog", "TRG"},
                    {"💰", "Moliyaviy tushuncha", "FIN"},
                    {"📊", "Buxgalteriya yo‘nalishi", "ACC"},
                    {"💻", "Kompyuter savodxonligi", "CMP"},
                    {"🤖", "Sun’iy intellekt darslari", "AI"},
                    {"🎨", "Grafik dizaynerlik", "DSN"},
                    {"📝", "Maqola va tezis yozish ko‘nikmalari", "ART"},
                    {"🚀", "Sotuv strategiyalari", "SLS"}};
            for (String[] c : list) {
                Course course = s.addCourse(c[1], c[0]);
                course.certCode = c[2];
            }
            s.addUser("owner", "Platforma egasi", "OWNER", OWNER_PAROL);
        }

        ensureField(s, "users", new LinkedHashMap<Integer, User>());
        ensureField(s, "courses", new LinkedHashMap<Integer, Course>());
        ensureField(s, "lessons", new LinkedHashMap<Integer, Lesson>());
        ensureField(s, "attendance", new HashMap<String, String>());
        ensureField(s, "assignments", new LinkedHashMap<Integer, Assignment>());
        ensureField(s, "submissions", new LinkedHashMap<String, Submission>());
        ensureField(s, "auditLogs", new ArrayList<AuditEntry>());

        for (User u : s.users.values()) {
            if (u.courses == null) u.courses = new HashSet<>();
            if (u.completedLessons == null) u.completedLessons = new HashSet<>();
            if (u.scores == null) u.scores = new HashMap<>();
            if (u.scoreDates == null) u.scoreDates = new HashMap<>();
        }
        for (Course c : s.courses.values()) {
            if (c.certCode == null || c.certCode.isBlank()) {
                c.certCode = "C" + c.id;
            }
        }

        setPassword(s.findLogin("owner"), OWNER_PAROL);
        s.save();
        s.backupNow();
        System.out.println("Owner login: owner (parol: Store.java dagi OWNER_PAROL)");
        return s;
    }

    synchronized void save() throws IOException {
        Path tmp = DIR.resolve("db.tmp");
        try (var out = new ObjectOutputStream(Files.newOutputStream(tmp))) {
            out.writeObject(this);
        }
        Path dbFile = DIR.resolve("db.bin");
        Files.move(tmp, dbFile, StandardCopyOption.REPLACE_EXISTING);
    }

    synchronized Path backupNow() throws IOException {
        Files.createDirectories(BACKUPS);
        Path dbFile = DIR.resolve("db.bin");
        if (!Files.exists(dbFile)) save();
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        Path target = BACKUPS.resolve("db-" + stamp + ".bin");
        Files.copy(dbFile, target, StandardCopyOption.REPLACE_EXISTING);
        cleanOldBackups(30);
        return target;
    }

    private void cleanOldBackups(int keepCount) {
        try (var stream = Files.list(BACKUPS)) {
            List<Path> files = stream
                    .filter(p -> p.getFileName().toString().startsWith("db-") && p.getFileName().toString().endsWith(".bin"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            for (int i = keepCount; i < files.size(); i++) {
                Files.deleteIfExists(files.get(i));
            }
        } catch (IOException ignored) { }
    }

    Course addCourse(String title, String icon) {
        Course c = new Course();
        c.id = nextId++; c.title = title; c.icon = icon;
        c.certCode = "C" + c.id;
        courses.put(c.id, c);
        return c;
    }

    User addUser(String login, String name, String role, String password) throws Exception {
        User u = new User();
        u.id = nextId++; u.login = login; u.name = name; u.role = role;
        setPassword(u, password);
        users.put(u.id, u);
        return u;
    }

    User findLogin(String login) {
        return users.values().stream().filter(u -> u.login.equalsIgnoreCase(login)).findFirst().orElse(null);
    }

    static void setPassword(User u, String password) throws Exception {
        u.salt = new byte[16];
        new SecureRandom().nextBytes(u.salt);
        u.hash = hash(password, u.salt);
    }

    static byte[] hash(String password, byte[] salt) throws Exception {
        KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 120_000, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    static String randomText(int n) {
        String abc = "abcdefghjkmnpqrstuvwxyz23456789";
        var r = new SecureRandom();
        var b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(abc.charAt(r.nextInt(abc.length())));
        return b.toString();
    }
}