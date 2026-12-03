import java.io.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Barcha ma'lumotlar PostgreSQL bazasida doimiy saqlanadi. */
public class Store implements Serializable {
    private static final long serialVersionUID = 1L;
    static final Path DIR = Path.of("data");
    static final Path UPLOADS = DIR.resolve("uploads");
    static final Path BACKUPS = Path.of("backups");

    // >>> OWNER BOSHLANG'ICH PAROLI (kamida 6 belgi) <<<
    static final String OWNER_PAROL = System.getenv().getOrDefault("OWNER_PASSWORD", "bexruzjon01");

    // PostgreSQL standart sozlamalari (env o'zgaruvchilar bilan ustiga yoziladi)
    static final String DB_URL  = System.getenv().getOrDefault("DB_URL",  "jdbc:postgresql://localhost:5432/topschool");
    static final String DB_USER = System.getenv().getOrDefault("DB_USER", "topschool_user");
    static final String DB_PASS = System.getenv().getOrDefault("DB_PASS", "topschool123");

    private transient volatile boolean dirty = false;
    private transient volatile long lastBackupMillis = 0L;

    public static class User implements Serializable {
        private static final long serialVersionUID = 1L;
        int id; String login, name, role; byte[] salt, hash;
        Set<Integer> courses = new LinkedHashSet<>();
        Set<Integer> completedLessons = new LinkedHashSet<>();
        Map<Integer, Integer> scores = new LinkedHashMap<>();
        Map<Integer, String> scoreDates = new LinkedHashMap<>();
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
    final Map<String, String> attendance = new LinkedHashMap<>();
    final Map<Integer, Assignment> assignments = new LinkedHashMap<>();
    final Map<String, Submission> submissions = new LinkedHashMap<>();
    final List<AuditEntry> auditLogs = new ArrayList<>();
    String homeVideo, logo, certBackground;

    static Connection connect() throws SQLException {
        String rawUrl = System.getenv().getOrDefault("DB_URL", DB_URL).trim();
        String envUser = System.getenv("DB_USER");
        String envPass = System.getenv("DB_PASS");

        String jdbcUrl = rawUrl;
        String user = (envUser != null && !envUser.isBlank()) ? envUser.trim() : DB_USER;
        String pass = (envPass != null && !envPass.isBlank()) ? envPass.trim() : DB_PASS;

        if (rawUrl.startsWith("postgres://") || rawUrl.startsWith("postgresql://")) {
            boolean schemePostgresql = rawUrl.startsWith("postgresql://");
            String withoutScheme = schemePostgresql
                    ? rawUrl.substring("postgresql://".length())
                    : rawUrl.substring("postgres://".length());

            int atIdx = withoutScheme.indexOf('@');
            if (atIdx > 0) {
                String userInfo = withoutScheme.substring(0, atIdx);
                String hostAndDb = withoutScheme.substring(atIdx + 1);
                int colonIdx = userInfo.indexOf(':');
                if (colonIdx > 0) {
                    if (envUser == null || envUser.isBlank()) user = userInfo.substring(0, colonIdx);
                    if (envPass == null || envPass.isBlank()) pass = userInfo.substring(colonIdx + 1);
                } else if (envUser == null || envUser.isBlank()) {
                    user = userInfo;
                }
                jdbcUrl = "jdbc:postgresql://" + hostAndDb;
            } else {
                jdbcUrl = "jdbc:postgresql://" + withoutScheme;
            }
        } else if (!rawUrl.startsWith("jdbc:")) {
            jdbcUrl = "jdbc:postgresql://" + rawUrl;
        }

        if (jdbcUrl.contains("render.com") && !jdbcUrl.contains("sslmode=")) {
            jdbcUrl = jdbcUrl + (jdbcUrl.contains("?") ? "&sslmode=require" : "?sslmode=require");
        }

        return DriverManager.getConnection(jdbcUrl, user, pass);
    }

    void markDirty() {
        this.dirty = true;
    }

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
        markDirty();
    }

    static void initSchema(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    id INT PRIMARY KEY,
                    login VARCHAR(100) UNIQUE NOT NULL,
                    name VARCHAR(200) NOT NULL,
                    role VARCHAR(30) NOT NULL,
                    salt BYTEA NOT NULL,
                    hash BYTEA NOT NULL
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS courses (
                    id INT PRIMARY KEY,
                    title VARCHAR(255) NOT NULL,
                    icon VARCHAR(32),
                    cert_template TEXT,
                    cert_code VARCHAR(32)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS user_courses (
                    user_id INT REFERENCES users(id) ON DELETE CASCADE,
                    course_id INT REFERENCES courses(id) ON DELETE CASCADE,
                    PRIMARY KEY (user_id, course_id)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS lessons (
                    id INT PRIMARY KEY,
                    course_id INT REFERENCES courses(id) ON DELETE CASCADE,
                    title VARCHAR(255) NOT NULL,
                    text TEXT,
                    video TEXT
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS user_completed_lessons (
                    user_id INT REFERENCES users(id) ON DELETE CASCADE,
                    lesson_id INT REFERENCES lessons(id) ON DELETE CASCADE,
                    PRIMARY KEY (user_id, lesson_id)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS user_scores (
                    user_id INT REFERENCES users(id) ON DELETE CASCADE,
                    course_id INT REFERENCES courses(id) ON DELETE CASCADE,
                    score INT NOT NULL,
                    score_date VARCHAR(32),
                    PRIMARY KEY (user_id, course_id)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS attendance (
                    course_id INT REFERENCES courses(id) ON DELETE CASCADE,
                    att_date VARCHAR(32) NOT NULL,
                    user_id INT REFERENCES users(id) ON DELETE CASCADE,
                    status VARCHAR(20) NOT NULL,
                    PRIMARY KEY (course_id, att_date, user_id)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS assignments (
                    id INT PRIMARY KEY,
                    course_id INT REFERENCES courses(id) ON DELETE CASCADE,
                    title VARCHAR(255) NOT NULL,
                    description TEXT,
                    due_date VARCHAR(32)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS submissions (
                    id INT PRIMARY KEY,
                    assignment_id INT REFERENCES assignments(id) ON DELETE CASCADE,
                    student_id INT REFERENCES users(id) ON DELETE CASCADE,
                    answer TEXT,
                    link TEXT,
                    updated_at VARCHAR(32),
                    feedback TEXT,
                    grade INT,
                    UNIQUE (assignment_id, student_id)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS audit_logs (
                    id SERIAL PRIMARY KEY,
                    time VARCHAR(32) NOT NULL,
                    actor VARCHAR(200),
                    role VARCHAR(30),
                    action VARCHAR(80),
                    detail TEXT
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS settings (
                    key VARCHAR(100) PRIMARY KEY,
                    value TEXT
                )
            """);
            st.execute("CREATE INDEX IF NOT EXISTS idx_lessons_course ON lessons(course_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_attendance_user ON attendance(user_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_submissions_assignment ON submissions(assignment_id)");
        }
    }

    static Store load() throws Exception {
        Class.forName("org.postgresql.Driver");
        Files.createDirectories(DIR);
        Files.createDirectories(UPLOADS);
        try {
            Files.createDirectories(BACKUPS);
        } catch (IOException ignored) { }

        Store s = new Store();
        try (Connection c = connect()) {
            initSchema(c);

            boolean hasCoursesOrUsers;
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT (SELECT COUNT(*) FROM users) + (SELECT COUNT(*) FROM courses)")) {
                rs.next();
                hasCoursesOrUsers = rs.getInt(1) > 0;
            }

            if (!hasCoursesOrUsers) {
                Path oldBin = DIR.resolve("db.bin");
                if (Files.exists(oldBin)) {
                    try (var in = new ObjectInputStream(new BufferedInputStream(Files.newInputStream(oldBin)))) {
                        Store loaded = (Store) in.readObject();
                        if (loaded != null) {
                            s = loaded;
                            System.out.println("Eski data/db.bin ma'lumotlari PostgreSQL ga ko'chirildi!");
                        }
                    } catch (Exception ex) {
                        System.err.println("Eski db.bin o'qilmadi, boshlang'ich tuzilma yaratiladi: " + ex.getMessage());
                    }
                }
                if (s.courses.isEmpty()) {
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
                    for (String[] item : list) {
                        Course course = s.addCourse(item[1], item[0]);
                        course.certCode = item[2];
                    }
                }
                if (s.findLogin("owner") == null) {
                    s.addUser("owner", "Platforma egasi", "OWNER", OWNER_PAROL);
                }
                s.save();
                return s;
            }

            int maxId = 0;

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, title, icon, cert_template, cert_code FROM courses ORDER BY id")) {
                while (rs.next()) {
                    Course course = new Course();
                    course.id = rs.getInt("id");
                    course.title = rs.getString("title");
                    course.icon = rs.getString("icon");
                    course.certTemplate = rs.getString("cert_template");
                    course.certCode = rs.getString("cert_code");
                    s.courses.put(course.id, course);
                    maxId = Math.max(maxId, course.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, login, name, role, salt, hash FROM users ORDER BY id")) {
                while (rs.next()) {
                    User u = new User();
                    u.id = rs.getInt("id");
                    u.login = rs.getString("login");
                    u.name = rs.getString("name");
                    u.role = rs.getString("role");
                    u.salt = rs.getBytes("salt");
                    u.hash = rs.getBytes("hash");
                    s.users.put(u.id, u);
                    maxId = Math.max(maxId, u.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT user_id, course_id FROM user_courses")) {
                while (rs.next()) {
                    User u = s.users.get(rs.getInt("user_id"));
                    if (u != null) u.courses.add(rs.getInt("course_id"));
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, course_id, title, text, video FROM lessons ORDER BY id")) {
                while (rs.next()) {
                    Lesson l = new Lesson();
                    l.id = rs.getInt("id");
                    l.courseId = rs.getInt("course_id");
                    l.title = rs.getString("title");
                    l.text = rs.getString("text");
                    l.video = rs.getString("video");
                    s.lessons.put(l.id, l);
                    maxId = Math.max(maxId, l.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT user_id, lesson_id FROM user_completed_lessons")) {
                while (rs.next()) {
                    User u = s.users.get(rs.getInt("user_id"));
                    if (u != null) u.completedLessons.add(rs.getInt("lesson_id"));
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT user_id, course_id, score, score_date FROM user_scores")) {
                while (rs.next()) {
                    User u = s.users.get(rs.getInt("user_id"));
                    if (u != null) {
                        int cid = rs.getInt("course_id");
                        u.scores.put(cid, rs.getInt("score"));
                        u.scoreDates.put(cid, rs.getString("score_date"));
                    }
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT course_id, att_date, user_id, status FROM attendance")) {
                while (rs.next()) {
                    String key = rs.getInt("course_id") + "|" + rs.getString("att_date") + "|" + rs.getInt("user_id");
                    s.attendance.put(key, rs.getString("status"));
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, course_id, title, description, due_date FROM assignments ORDER BY id")) {
                while (rs.next()) {
                    Assignment a = new Assignment();
                    a.id = rs.getInt("id");
                    a.courseId = rs.getInt("course_id");
                    a.title = rs.getString("title");
                    a.description = rs.getString("description");
                    a.dueDate = rs.getString("due_date");
                    s.assignments.put(a.id, a);
                    maxId = Math.max(maxId, a.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, assignment_id, student_id, answer, link, updated_at, feedback, grade FROM submissions ORDER BY id")) {
                while (rs.next()) {
                    Submission sub = new Submission();
                    sub.id = rs.getInt("id");
                    sub.assignmentId = rs.getInt("assignment_id");
                    sub.studentId = rs.getInt("student_id");
                    sub.answer = rs.getString("answer");
                    sub.link = rs.getString("link");
                    sub.updatedAt = rs.getString("updated_at");
                    sub.feedback = rs.getString("feedback");
                    int g = rs.getInt("grade");
                    sub.grade = rs.wasNull() ? null : g;
                    s.submissions.put(sub.assignmentId + "|" + sub.studentId, sub);
                    maxId = Math.max(maxId, sub.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT time, actor, role, action, detail FROM audit_logs ORDER BY id ASC LIMIT 500")) {
                while (rs.next()) {
                    AuditEntry e = new AuditEntry();
                    e.time = rs.getString("time");
                    e.actor = rs.getString("actor");
                    e.role = rs.getString("role");
                    e.action = rs.getString("action");
                    e.detail = rs.getString("detail");
                    s.auditLogs.add(e);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT key, value FROM settings")) {
                while (rs.next()) {
                    switch (rs.getString("key")) {
                        case "homeVideo" -> s.homeVideo = rs.getString("value");
                        case "logo" -> s.logo = rs.getString("value");
                        case "certBackground" -> s.certBackground = rs.getString("value");
                    }
                }
            }

            s.nextId = maxId + 1;
            if (s.findLogin("owner") == null) {
                s.addUser("owner", "Platforma egasi", "OWNER", OWNER_PAROL);
                s.save();
            }
        }

        System.out.println("PostgreSQL bazasi muvaffaqiyatli ulandi!");
        return s;
    }

    synchronized void save() throws IOException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                try (Statement st = c.createStatement()) {
                    st.execute("TRUNCATE TABLE user_courses, user_completed_lessons, user_scores, attendance, submissions, assignments, lessons, users, courses, audit_logs, settings RESTART IDENTITY");
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO courses (id, title, icon, cert_template, cert_code) VALUES (?, ?, ?, ?, ?)")) {
                    for (Course item : courses.values()) {
                        ps.setInt(1, item.id);
                        ps.setString(2, item.title);
                        ps.setString(3, item.icon);
                        ps.setString(4, item.certTemplate);
                        ps.setString(5, item.certCode);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO users (id, login, name, role, salt, hash) VALUES (?, ?, ?, ?, ?, ?)")) {
                    for (User u : users.values()) {
                        ps.setInt(1, u.id);
                        ps.setString(2, u.login);
                        ps.setString(3, u.name);
                        ps.setString(4, u.role);
                        ps.setBytes(5, u.salt);
                        ps.setBytes(6, u.hash);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_courses (user_id, course_id) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                    for (User u : users.values()) {
                        if (u.courses == null) continue;
                        for (Integer cid : u.courses) {
                            if (!courses.containsKey(cid)) continue;
                            ps.setInt(1, u.id);
                            ps.setInt(2, cid);
                            ps.addBatch();
                        }
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO lessons (id, course_id, title, text, video) VALUES (?, ?, ?, ?, ?)")) {
                    for (Lesson l : lessons.values()) {
                        if (!courses.containsKey(l.courseId)) continue;
                        ps.setInt(1, l.id);
                        ps.setInt(2, l.courseId);
                        ps.setString(3, l.title);
                        ps.setString(4, l.text);
                        ps.setString(5, l.video);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_completed_lessons (user_id, lesson_id) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                    for (User u : users.values()) {
                        if (u.completedLessons == null) continue;
                        for (Integer lid : u.completedLessons) {
                            if (!lessons.containsKey(lid)) continue;
                            ps.setInt(1, u.id);
                            ps.setInt(2, lid);
                            ps.addBatch();
                        }
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_scores (user_id, course_id, score, score_date) VALUES (?, ?, ?, ?)")) {
                    for (User u : users.values()) {
                        if (u.scores == null) continue;
                        for (var e : u.scores.entrySet()) {
                            if (!courses.containsKey(e.getKey()) || e.getValue() == null) continue;
                            ps.setInt(1, u.id);
                            ps.setInt(2, e.getKey());
                            ps.setInt(3, e.getValue());
                            ps.setString(4, u.scoreDates != null ? u.scoreDates.get(e.getKey()) : null);
                            ps.addBatch();
                        }
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO attendance (course_id, att_date, user_id, status) VALUES (?, ?, ?, ?)")) {
                    for (var e : attendance.entrySet()) {
                        String[] p = e.getKey().split("\\|");
                        if (p.length != 3) continue;
                        int cid = Integer.parseInt(p[0]);
                        int uid = Integer.parseInt(p[2]);
                        if (!courses.containsKey(cid) || !users.containsKey(uid)) continue;
                        ps.setInt(1, cid);
                        ps.setString(2, p[1]);
                        ps.setInt(3, uid);
                        ps.setString(4, e.getValue());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO assignments (id, course_id, title, description, due_date) VALUES (?, ?, ?, ?, ?)")) {
                    for (Assignment a : assignments.values()) {
                        if (!courses.containsKey(a.courseId)) continue;
                        ps.setInt(1, a.id);
                        ps.setInt(2, a.courseId);
                        ps.setString(3, a.title);
                        ps.setString(4, a.description);
                        ps.setString(5, a.dueDate);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO submissions (id, assignment_id, student_id, answer, link, updated_at, feedback, grade) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (Submission sub : submissions.values()) {
                        if (!assignments.containsKey(sub.assignmentId) || !users.containsKey(sub.studentId)) continue;
                        ps.setInt(1, sub.id);
                        ps.setInt(2, sub.assignmentId);
                        ps.setInt(3, sub.studentId);
                        ps.setString(4, sub.answer);
                        ps.setString(5, sub.link);
                        ps.setString(6, sub.updatedAt);
                        ps.setString(7, sub.feedback);
                        if (sub.grade == null) ps.setNull(8, Types.INTEGER);
                        else ps.setInt(8, sub.grade);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO audit_logs (time, actor, role, action, detail) VALUES (?, ?, ?, ?, ?)")) {
                    for (AuditEntry e : auditLogs) {
                        ps.setString(1, e.time);
                        ps.setString(2, e.actor);
                        ps.setString(3, e.role);
                        ps.setString(4, e.action);
                        ps.setString(5, e.detail);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO settings (key, value) VALUES (?, ?)")) {
                    if (homeVideo != null) { ps.setString(1, "homeVideo"); ps.setString(2, homeVideo); ps.addBatch(); }
                    if (logo != null) { ps.setString(1, "logo"); ps.setString(2, logo); ps.addBatch(); }
                    if (certBackground != null) { ps.setString(1, "certBackground"); ps.setString(2, certBackground); ps.addBatch(); }
                    ps.executeBatch();
                }

                c.commit();
                this.dirty = false;
            } catch (Exception ex) {
                c.rollback();
                throw ex;
            }
        } catch (SQLException e) {
            throw new IOException("PostgreSQL ga saqlashda xatolik: " + e.getMessage(), e);
        }
    }

    synchronized void saveIfDirty() throws IOException {
        if (this.dirty) {
            save();
        }
    }

    synchronized Path backupNow() throws IOException {
        Files.createDirectories(BACKUPS);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        Path target = BACKUPS.resolve("pg-snapshot-" + stamp + ".bin");
        try (var out = new ObjectOutputStream(new BufferedOutputStream(Files.newOutputStream(target)))) {
            out.writeObject(this);
        } catch (IOException e) {
            System.err.println("Backup yozishda ogohlantirish (asosiy baza PostgreSQL da saqlangan): " + e.getMessage());
            return target;
        }
        this.lastBackupMillis = System.currentTimeMillis();
        cleanOldBackups(50);
        return target;
    }

    synchronized void backupIfNeeded(long minIntervalMillis) throws IOException {
        long now = System.currentTimeMillis();
        if (now - this.lastBackupMillis >= minIntervalMillis) {
            backupNow();
        }
    }

    private void cleanOldBackups(int keepCount) {
        try (var stream = Files.list(BACKUPS)) {
            List<Path> files = stream
                    .filter(p -> p.getFileName().toString().startsWith("pg-snapshot-") && p.getFileName().toString().endsWith(".bin"))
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
        markDirty();
        return c;
    }

    User addUser(String login, String name, String role, String password) throws Exception {
        User u = new User();
        u.id = nextId++; u.login = login; u.name = name; u.role = role;
        setPassword(u, password);
        users.put(u.id, u);
        markDirty();
        return u;
    }

    User findLogin(String login) {
        if (login == null) return null;
        return users.values().stream().filter(u -> login.equalsIgnoreCase(u.login)).findFirst().orElse(null);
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
