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
    private static final long serialVersionUID = 2L;
    static final Path DIR = Path.of("data");
    static final Path UPLOADS = DIR.resolve("uploads");
    static final Path BACKUPS = Path.of("backups");

    static final String OWNER_PAROL = System.getenv().getOrDefault("OWNER_PASSWORD", "bexruzjon01");
    static final String DB_URL  = System.getenv().getOrDefault("DB_URL",  "jdbc:postgresql://localhost:5432/topschool");
    static final String DB_USER = System.getenv().getOrDefault("DB_USER", "topschool_user");
    static final String DB_PASS = System.getenv().getOrDefault("DB_PASS", "topschool123");

    private transient volatile boolean dirty = false;
    private transient volatile long lastBackupMillis = 0L;

    public static class User implements Serializable {
        private static final long serialVersionUID = 2L;
        int id;
        String login, name, role;
        byte[] salt, hash;

        // Kengaytirilgan profil va ota-ona ma'lumotlari
        String phone = "";
        String region = "";
        String district = "";
        String address = "";
        String parentName = "";
        String parentPhone = "";
        String parentTelegram = "";
        int streakDays = 0;
        String lastStudyDate = "";

        // Coin balansi: faqat tasdiqlangan coinlar sarflashga/yechishga tayyor
        int pendingCoins = 0;
        int verifiedCoins = 0;

        Set<Integer> courses = new LinkedHashSet<>();
        Set<Integer> completedLessons = new LinkedHashSet<>();
        Map<Integer, Integer> scores = new LinkedHashMap<>();
        Map<Integer, String> scoreDates = new LinkedHashMap<>();
    }

    public static class Course implements Serializable {
        private static final long serialVersionUID = 2L;
        int id;
        String title, icon;
        String certTemplate;
        String certCode;
    }

    public static class Lesson implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, courseId;
        String title, text, video;
        String checkQuestion = "";
        String checkAnswer = "";
    }

    public static class Assignment implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, courseId;
        String title, description, dueDate;
        int earlyBonusCoins = 10;
    }

    public static class Submission implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, assignmentId, studentId;
        String answer, link, updatedAt, feedback;
        Integer grade;
        boolean coinAwarded = false;
    }

    public static class CoinTx implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, userId, amount;
        String status; // PENDING, VERIFIED, REJECTED, SPENT, PENALTY
        String reason, createdAt;
    }

    public static class ParentAlert implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, studentId;
        String parentPhone, parentName, channel, message, createdAt;
        boolean sent;
    }

    public static class StudentNews implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, authorId;
        String authorName, title, body, status, createdAt;
        int rewardCoins;
    }

    public static class Vacancy implements Serializable {
        private static final long serialVersionUID = 2L;
        int id;
        String company, title, location, salary, requirements, status;
        int minScore;
    }

    public static class VacancyApplication implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, vacancyId, studentId;
        String note, status, appliedAt;
    }

    public static class AuditEntry implements Serializable {
        private static final long serialVersionUID = 2L;
        String time, actor, role, action, detail;
    }

    int nextId = 1;
    int coinRateUzs = 1000; // 1 verified coin = 1000 so'm (Owner sozlaydi)
    int maxDiscountPct = 25; // Kurs to'loviga maksimal chegirma %
    final Map<Integer, User> users = new LinkedHashMap<>();
    final Map<Integer, Course> courses = new LinkedHashMap<>();
    final Map<Integer, Lesson> lessons = new LinkedHashMap<>();
    final Map<String, String> attendance = new LinkedHashMap<>();
    final Map<Integer, Assignment> assignments = new LinkedHashMap<>();
    final Map<String, Submission> submissions = new LinkedHashMap<>();
    final List<CoinTx> coinTxs = new ArrayList<>();
    final List<ParentAlert> parentAlerts = new ArrayList<>();
    final Map<Integer, StudentNews> newsItems = new LinkedHashMap<>();
    final Map<Integer, Vacancy> vacancies = new LinkedHashMap<>();
    final List<VacancyApplication> vacancyApps = new ArrayList<>();
    final List<AuditEntry> auditLogs = new ArrayList<>();
    String homeVideo, logo, certBackground;

    static Connection connect() throws SQLException {
        String envDbUrl = System.getenv("DB_URL");
        String envDatabaseUrl = System.getenv("DATABASE_URL");
        String rawUrl = (envDbUrl != null && !envDbUrl.isBlank())
                ? envDbUrl.trim()
                : ((envDatabaseUrl != null && !envDatabaseUrl.isBlank()) ? envDatabaseUrl.trim() : DB_URL).trim();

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

    void markDirty() { this.dirty = true; }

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

    void addCoinTx(User u, int amount, String status, String reason) {
        if (u == null || amount == 0) return;
        if ("PENDING".equals(status)) {
            u.pendingCoins = Math.max(0, u.pendingCoins + amount);
        } else if ("VERIFIED".equals(status)) {
            u.verifiedCoins = Math.max(0, u.verifiedCoins + amount);
        } else if ("SPENT".equals(status) || "PENALTY".equals(status)) {
            u.verifiedCoins = Math.max(0, u.verifiedCoins - Math.abs(amount));
        }
        CoinTx tx = new CoinTx();
        tx.id = nextId++;
        tx.userId = u.id;
        tx.amount = amount;
        tx.status = status;
        tx.reason = reason;
        tx.createdAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        coinTxs.add(0, tx);
        if (coinTxs.size() > 1000) {
            coinTxs.subList(1000, coinTxs.size()).clear();
        }
        markDirty();
    }

    void queueParentAlert(User student, String channel, String message) {
        if (student == null) return;
        ParentAlert pa = new ParentAlert();
        pa.id = nextId++;
        pa.studentId = student.id;
        pa.parentName = student.parentName != null ? student.parentName : "";
        pa.parentPhone = student.parentPhone != null ? student.parentPhone : "";
        pa.channel = channel;
        pa.message = message;
        pa.createdAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        pa.sent = false;
        parentAlerts.add(0, pa);
        if (parentAlerts.size() > 500) {
            parentAlerts.subList(500, parentAlerts.size()).clear();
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
                    hash BYTEA NOT NULL,
                    phone VARCHAR(40) DEFAULT '',
                    region VARCHAR(100) DEFAULT '',
                    district VARCHAR(100) DEFAULT '',
                    address TEXT DEFAULT '',
                    parent_name VARCHAR(200) DEFAULT '',
                    parent_phone VARCHAR(40) DEFAULT '',
                    parent_telegram VARCHAR(100) DEFAULT '',
                    streak_days INT DEFAULT 0,
                    last_study_date VARCHAR(32) DEFAULT '',
                    pending_coins INT DEFAULT 0,
                    verified_coins INT DEFAULT 0
                )
            """);
            for (String alter : List.of(
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS phone VARCHAR(40) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS region VARCHAR(100) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS district VARCHAR(100) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS address TEXT DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS parent_name VARCHAR(200) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS parent_phone VARCHAR(40) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS parent_telegram VARCHAR(100) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS streak_days INT DEFAULT 0",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS last_study_date VARCHAR(32) DEFAULT ''",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS pending_coins INT DEFAULT 0",
                    "ALTER TABLE users ADD COLUMN IF NOT EXISTS verified_coins INT DEFAULT 0"
            )) {
                st.execute(alter);
            }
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
                    video TEXT,
                    check_question TEXT DEFAULT '',
                    check_answer TEXT DEFAULT ''
                )
            """);
            st.execute("ALTER TABLE lessons ADD COLUMN IF NOT EXISTS check_question TEXT DEFAULT ''");
            st.execute("ALTER TABLE lessons ADD COLUMN IF NOT EXISTS check_answer TEXT DEFAULT ''");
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
                    due_date VARCHAR(32),
                    early_bonus_coins INT DEFAULT 10
                )
            """);
            st.execute("ALTER TABLE assignments ADD COLUMN IF NOT EXISTS early_bonus_coins INT DEFAULT 10");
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
                    coin_awarded BOOLEAN DEFAULT FALSE,
                    UNIQUE (assignment_id, student_id)
                )
            """);
            st.execute("ALTER TABLE submissions ADD COLUMN IF NOT EXISTS coin_awarded BOOLEAN DEFAULT FALSE");
            st.execute("""
                CREATE TABLE IF NOT EXISTS coin_transactions (
                    id INT PRIMARY KEY,
                    user_id INT REFERENCES users(id) ON DELETE CASCADE,
                    amount INT NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    reason TEXT,
                    created_at VARCHAR(32)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS parent_alerts (
                    id INT PRIMARY KEY,
                    student_id INT REFERENCES users(id) ON DELETE CASCADE,
                    parent_phone VARCHAR(40),
                    parent_name VARCHAR(200),
                    channel VARCHAR(32),
                    message TEXT,
                    created_at VARCHAR(32),
                    sent BOOLEAN DEFAULT FALSE
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS student_news (
                    id INT PRIMARY KEY,
                    author_id INT REFERENCES users(id) ON DELETE CASCADE,
                    author_name VARCHAR(200),
                    title VARCHAR(255),
                    body TEXT,
                    status VARCHAR(32),
                    created_at VARCHAR(32),
                    reward_coins INT DEFAULT 0
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS vacancies (
                    id INT PRIMARY KEY,
                    company VARCHAR(200),
                    title VARCHAR(200),
                    location VARCHAR(200),
                    salary VARCHAR(120),
                    requirements TEXT,
                    status VARCHAR(32),
                    min_score INT DEFAULT 70
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS vacancy_applications (
                    id INT PRIMARY KEY,
                    vacancy_id INT REFERENCES vacancies(id) ON DELETE CASCADE,
                    student_id INT REFERENCES users(id) ON DELETE CASCADE,
                    note TEXT,
                    status VARCHAR(32),
                    applied_at VARCHAR(32)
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
        }
    }

    private static void syncSeedUploads() {
        Path seedUploads = Path.of("seed-data", "uploads");
        if (!Files.isDirectory(seedUploads)) return;
        try (var stream = Files.list(seedUploads)) {
            stream.filter(Files::isRegularFile).forEach(src -> {
                Path dst = UPLOADS.resolve(src.getFileName());
                try {
                    if (!Files.exists(dst) || Files.size(dst) == 0L) {
                        Files.copy(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
    }

    static Store load() throws Exception {
        Class.forName("org.postgresql.Driver");
        Files.createDirectories(DIR);
        Files.createDirectories(UPLOADS);
        syncSeedUploads();
        try { Files.createDirectories(BACKUPS); } catch (IOException ignored) { }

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
                for (Course course : s.courses.values()) {
                    for (int idx = 1; idx <= 3; idx++) {
                        Lesson l = new Lesson();
                        l.id = s.nextId++;
                        l.courseId = course.id;
                        l.title = course.title + " — " + idx + "-dars";
                        l.text = course.title + " yo‘nalishi bo‘yicha " + idx + "-mavzu asosiy tushunchalari va amaliy ko‘rsatmalari.";
                        l.video = "";
                        l.checkQuestion = course.title + " bo‘yicha " + idx + "-darsda nima o‘rganildi?";
                        l.checkAnswer = "Asosiy tushunchalar va amaliyot";
                        s.lessons.put(l.id, l);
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
                 ResultSet rs = st.executeQuery("SELECT * FROM users ORDER BY id")) {
                while (rs.next()) {
                    User u = new User();
                    u.id = rs.getInt("id");
                    u.login = rs.getString("login");
                    u.name = rs.getString("name");
                    u.role = rs.getString("role");
                    u.salt = rs.getBytes("salt");
                    u.hash = rs.getBytes("hash");
                    u.phone = nvl(rs.getString("phone"));
                    u.region = nvl(rs.getString("region"));
                    u.district = nvl(rs.getString("district"));
                    u.address = nvl(rs.getString("address"));
                    u.parentName = nvl(rs.getString("parent_name"));
                    u.parentPhone = nvl(rs.getString("parent_phone"));
                    u.parentTelegram = nvl(rs.getString("parent_telegram"));
                    u.streakDays = rs.getInt("streak_days");
                    u.lastStudyDate = nvl(rs.getString("last_study_date"));
                    u.pendingCoins = rs.getInt("pending_coins");
                    u.verifiedCoins = rs.getInt("verified_coins");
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
                 ResultSet rs = st.executeQuery("SELECT * FROM lessons ORDER BY id")) {
                while (rs.next()) {
                    Lesson l = new Lesson();
                    l.id = rs.getInt("id");
                    l.courseId = rs.getInt("course_id");
                    l.title = rs.getString("title");
                    l.text = rs.getString("text");
                    l.video = rs.getString("video");
                    l.checkQuestion = nvl(rs.getString("check_question"));
                    l.checkAnswer = nvl(rs.getString("check_answer"));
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
                    s.attendance.put(rs.getInt("course_id") + "|" + rs.getString("att_date") + "|" + rs.getInt("user_id"), rs.getString("status"));
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM assignments ORDER BY id")) {
                while (rs.next()) {
                    Assignment a = new Assignment();
                    a.id = rs.getInt("id");
                    a.courseId = rs.getInt("course_id");
                    a.title = rs.getString("title");
                    a.description = rs.getString("description");
                    a.dueDate = rs.getString("due_date");
                    a.earlyBonusCoins = rs.getInt("early_bonus_coins");
                    s.assignments.put(a.id, a);
                    maxId = Math.max(maxId, a.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM submissions ORDER BY id")) {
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
                    sub.coinAwarded = rs.getBoolean("coin_awarded");
                    s.submissions.put(sub.assignmentId + "|" + sub.studentId, sub);
                    maxId = Math.max(maxId, sub.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM coin_transactions ORDER BY id DESC LIMIT 1000")) {
                while (rs.next()) {
                    CoinTx tx = new CoinTx();
                    tx.id = rs.getInt("id");
                    tx.userId = rs.getInt("user_id");
                    tx.amount = rs.getInt("amount");
                    tx.status = rs.getString("status");
                    tx.reason = rs.getString("reason");
                    tx.createdAt = rs.getString("created_at");
                    s.coinTxs.add(tx);
                    maxId = Math.max(maxId, tx.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM parent_alerts ORDER BY id DESC LIMIT 500")) {
                while (rs.next()) {
                    ParentAlert pa = new ParentAlert();
                    pa.id = rs.getInt("id");
                    pa.studentId = rs.getInt("student_id");
                    pa.parentPhone = nvl(rs.getString("parent_phone"));
                    pa.parentName = nvl(rs.getString("parent_name"));
                    pa.channel = nvl(rs.getString("channel"));
                    pa.message = nvl(rs.getString("message"));
                    pa.createdAt = nvl(rs.getString("created_at"));
                    pa.sent = rs.getBoolean("sent");
                    s.parentAlerts.add(pa);
                    maxId = Math.max(maxId, pa.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM student_news ORDER BY id DESC")) {
                while (rs.next()) {
                    StudentNews n = new StudentNews();
                    n.id = rs.getInt("id");
                    n.authorId = rs.getInt("author_id");
                    n.authorName = nvl(rs.getString("author_name"));
                    n.title = nvl(rs.getString("title"));
                    n.body = nvl(rs.getString("body"));
                    n.status = nvl(rs.getString("status"));
                    n.createdAt = nvl(rs.getString("created_at"));
                    n.rewardCoins = rs.getInt("reward_coins");
                    s.newsItems.put(n.id, n);
                    maxId = Math.max(maxId, n.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM vacancies ORDER BY id DESC")) {
                while (rs.next()) {
                    Vacancy v = new Vacancy();
                    v.id = rs.getInt("id");
                    v.company = nvl(rs.getString("company"));
                    v.title = nvl(rs.getString("title"));
                    v.location = nvl(rs.getString("location"));
                    v.salary = nvl(rs.getString("salary"));
                    v.requirements = nvl(rs.getString("requirements"));
                    v.status = nvl(rs.getString("status"));
                    v.minScore = rs.getInt("min_score");
                    s.vacancies.put(v.id, v);
                    maxId = Math.max(maxId, v.id);
                }
            }

            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM vacancy_applications ORDER BY id DESC")) {
                while (rs.next()) {
                    VacancyApplication va = new VacancyApplication();
                    va.id = rs.getInt("id");
                    va.vacancyId = rs.getInt("vacancy_id");
                    va.studentId = rs.getInt("student_id");
                    va.note = nvl(rs.getString("note"));
                    va.status = nvl(rs.getString("status"));
                    va.appliedAt = nvl(rs.getString("applied_at"));
                    s.vacancyApps.add(va);
                    maxId = Math.max(maxId, va.id);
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
                        case "coinRateUzs" -> {
                            try { s.coinRateUzs = Integer.parseInt(rs.getString("value")); } catch (Exception ignored) {}
                        }
                        case "maxDiscountPct" -> {
                            try { s.maxDiscountPct = Integer.parseInt(rs.getString("value")); } catch (Exception ignored) {}
                        }
                    }
                }
            }

            s.nextId = maxId + 1;
            if (s.findLogin("owner") == null) {
                s.addUser("owner", "Platforma egasi", "OWNER", OWNER_PAROL);
                s.save();
            }
        }
        return s;
    }

    static String nvl(String v) { return v == null ? "" : v; }

    synchronized void save() throws IOException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                try (Statement st = c.createStatement()) {
                    st.execute("TRUNCATE TABLE vacancy_applications, vacancies, student_news, parent_alerts, coin_transactions, user_courses, user_completed_lessons, user_scores, attendance, submissions, assignments, lessons, users, courses, audit_logs, settings RESTART IDENTITY");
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

                try (PreparedStatement ps = c.prepareStatement("""
                    INSERT INTO users (id, login, name, role, salt, hash, phone, region, district, address, parent_name, parent_phone, parent_telegram, streak_days, last_study_date, pending_coins, verified_coins)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
                    for (User u : users.values()) {
                        ps.setInt(1, u.id);
                        ps.setString(2, u.login);
                        ps.setString(3, u.name);
                        ps.setString(4, u.role);
                        ps.setBytes(5, u.salt);
                        ps.setBytes(6, u.hash);
                        ps.setString(7, nvl(u.phone));
                        ps.setString(8, nvl(u.region));
                        ps.setString(9, nvl(u.district));
                        ps.setString(10, nvl(u.address));
                        ps.setString(11, nvl(u.parentName));
                        ps.setString(12, nvl(u.parentPhone));
                        ps.setString(13, nvl(u.parentTelegram));
                        ps.setInt(14, u.streakDays);
                        ps.setString(15, nvl(u.lastStudyDate));
                        ps.setInt(16, u.pendingCoins);
                        ps.setInt(17, u.verifiedCoins);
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

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO lessons (id, course_id, title, text, video, check_question, check_answer) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                    for (Lesson l : lessons.values()) {
                        if (!courses.containsKey(l.courseId)) continue;
                        ps.setInt(1, l.id);
                        ps.setInt(2, l.courseId);
                        ps.setString(3, l.title);
                        ps.setString(4, l.text);
                        ps.setString(5, l.video);
                        ps.setString(6, nvl(l.checkQuestion));
                        ps.setString(7, nvl(l.checkAnswer));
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

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO assignments (id, course_id, title, description, due_date, early_bonus_coins) VALUES (?, ?, ?, ?, ?, ?)")) {
                    for (Assignment a : assignments.values()) {
                        if (!courses.containsKey(a.courseId)) continue;
                        ps.setInt(1, a.id);
                        ps.setInt(2, a.courseId);
                        ps.setString(3, a.title);
                        ps.setString(4, a.description);
                        ps.setString(5, a.dueDate);
                        ps.setInt(6, a.earlyBonusCoins);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO submissions (id, assignment_id, student_id, answer, link, updated_at, feedback, grade, coin_awarded) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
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
                        ps.setBoolean(9, sub.coinAwarded);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO coin_transactions (id, user_id, amount, status, reason, created_at) VALUES (?, ?, ?, ?, ?, ?)")) {
                    for (CoinTx tx : coinTxs) {
                        if (!users.containsKey(tx.userId)) continue;
                        ps.setInt(1, tx.id);
                        ps.setInt(2, tx.userId);
                        ps.setInt(3, tx.amount);
                        ps.setString(4, tx.status);
                        ps.setString(5, tx.reason);
                        ps.setString(6, tx.createdAt);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO parent_alerts (id, student_id, parent_phone, parent_name, channel, message, created_at, sent) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (ParentAlert pa : parentAlerts) {
                        if (!users.containsKey(pa.studentId)) continue;
                        ps.setInt(1, pa.id);
                        ps.setInt(2, pa.studentId);
                        ps.setString(3, nvl(pa.parentPhone));
                        ps.setString(4, nvl(pa.parentName));
                        ps.setString(5, nvl(pa.channel));
                        ps.setString(6, nvl(pa.message));
                        ps.setString(7, nvl(pa.createdAt));
                        ps.setBoolean(8, pa.sent);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO student_news (id, author_id, author_name, title, body, status, created_at, reward_coins) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (StudentNews n : newsItems.values()) {
                        ps.setInt(1, n.id);
                        ps.setInt(2, n.authorId);
                        ps.setString(3, nvl(n.authorName));
                        ps.setString(4, nvl(n.title));
                        ps.setString(5, nvl(n.body));
                        ps.setString(6, nvl(n.status));
                        ps.setString(7, nvl(n.createdAt));
                        ps.setInt(8, n.rewardCoins);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO vacancies (id, company, title, location, salary, requirements, status, min_score) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (Vacancy v : vacancies.values()) {
                        ps.setInt(1, v.id);
                        ps.setString(2, nvl(v.company));
                        ps.setString(3, nvl(v.title));
                        ps.setString(4, nvl(v.location));
                        ps.setString(5, nvl(v.salary));
                        ps.setString(6, nvl(v.requirements));
                        ps.setString(7, nvl(v.status));
                        ps.setInt(8, v.minScore);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                try (PreparedStatement ps = c.prepareStatement("INSERT INTO vacancy_applications (id, vacancy_id, student_id, note, status, applied_at) VALUES (?, ?, ?, ?, ?, ?)")) {
                    for (VacancyApplication va : vacancyApps) {
                        if (!vacancies.containsKey(va.vacancyId) || !users.containsKey(va.studentId)) continue;
                        ps.setInt(1, va.id);
                        ps.setInt(2, va.vacancyId);
                        ps.setInt(3, va.studentId);
                        ps.setString(4, nvl(va.note));
                        ps.setString(5, nvl(va.status));
                        ps.setString(6, nvl(va.appliedAt));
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
                    ps.setString(1, "coinRateUzs"); ps.setString(2, String.valueOf(coinRateUzs)); ps.addBatch();
                    ps.setString(1, "maxDiscountPct"); ps.setString(2, String.valueOf(maxDiscountPct)); ps.addBatch();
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

    synchronized void saveIfDirty() throws IOException { if (this.dirty) save(); }

    synchronized Path backupNow() throws IOException {
        Files.createDirectories(BACKUPS);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        Path target = BACKUPS.resolve("pg-snapshot-" + stamp + ".bin");
        try (var out = new ObjectOutputStream(new BufferedOutputStream(Files.newOutputStream(target)))) {
            out.writeObject(this);
        } catch (IOException ignored) { return target; }
        this.lastBackupMillis = System.currentTimeMillis();
        return target;
    }

    synchronized void backupIfNeeded(long minIntervalMillis) throws IOException {
        if (System.currentTimeMillis() - this.lastBackupMillis >= minIntervalMillis) backupNow();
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