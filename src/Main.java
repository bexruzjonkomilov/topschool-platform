import com.sun.net.httpserver.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Top School Academy serveri. Ishga tushirish: Main klassini Run qiling. */
public class Main {
    static Store db;
    static Exam exam;
    static final Map<String, Integer> sessions = new ConcurrentHashMap<>();
    static final Map<String, long[]> fails = new ConcurrentHashMap<>();

    static class MeetMsg {
        final long id;
        final String room;
        final int fromId;
        final String fromName;
        final String type;
        final String payload;
        MeetMsg(long id, String room, int fromId, String fromName, String type, String payload) {
            this.id = id;
            this.room = room;
            this.fromId = fromId;
            this.fromName = fromName;
            this.type = type;
            this.payload = payload;
        }
    }

    static final Map<String, CopyOnWriteArrayList<MeetMsg>> meetRooms = new ConcurrentHashMap<>();
    static final java.util.concurrent.atomic.AtomicLong meetSeq = new java.util.concurrent.atomic.AtomicLong(1);

    static class Fail extends RuntimeException {
        final int code;
        Fail(int code, String msg) { super(msg); this.code = code; }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        db = Store.load();
        exam = Exam.load();
        synchronized (db) {
            for (Integer cid : db.courses.keySet()) {
                exam.generateForCourse(db, cid);
            }
            db.saveIfDirty();
        }
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8090;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 256);
        server.createContext("/", Main::handle);

        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                16,
                128,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(2000),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        server.setExecutor(pool);
        server.start();

        System.out.println("Kompyuterda:  http://localhost:" + port);
        for (var ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (var a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                    System.out.println("Telefonda:    http://" + a.getHostAddress() + ":" + port);
                }
            }
        }
    }

    static void handle(HttpExchange x) {
        try (x) {
            Headers h = x.getResponseHeaders();
            h.set("X-Content-Type-Options", "nosniff");
            h.set("X-Frame-Options", "SAMEORIGIN");
            h.set("Referrer-Policy", "no-referrer");
            try {
                route(x);
            } catch (Fail f) {
                json(x, f.code, Json.obj("error", f.getMessage()));
            } catch (NumberFormatException e) {
                json(x, 400, Json.obj("error", "Raqam noto‘g‘ri"));
            } catch (IOException e) {
                // mijoz ulanishni uzsa yoki video to'xtasa - xavfli emas
            } catch (Exception e) {
                e.printStackTrace();
                json(x, 500, Json.obj("error", "Server xatosi"));
            }
        } catch (IOException ignored) { }
    }

    static String requestBaseUrl(HttpExchange x) {
        String host = x.getRequestHeaders().getFirst("Host");
        if (host != null && !host.isBlank() && !host.contains("\r") && !host.contains("\n")) {
            return "http://" + host.trim();
        }
        try {
            for (var ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (var a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return "http://" + a.getHostAddress() + ":" + x.getLocalAddress().getPort();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "http://localhost:" + x.getLocalAddress().getPort();
    }

    static void route(HttpExchange x) throws Exception {
        String path = x.getRequestURI().getPath();
        boolean post = x.getRequestMethod().equals("POST");
        Map<String, String> q = params(x.getRequestURI().getRawQuery());

        switch (path) {
            case "/", "/index.html" -> { staticFile(x, "index.html", "text/html; charset=utf-8"); return; }
            case "/app.js" -> { staticFile(x, "app.js", "text/javascript; charset=utf-8"); return; }
            case "/app.css" -> { staticFile(x, "app.css", "text/css; charset=utf-8"); return; }
            case "/manifest.json" -> { staticFile(x, "manifest.json", "application/manifest+json; charset=utf-8"); return; }
            case "/sw.js" -> { staticFile(x, "sw.js", "text/javascript; charset=utf-8"); return; }
            case "/icon.png" -> { icon(x); return; }
            case "/logo.jpg" -> { staticFile(x, "logo.jpg", "image/jpeg"); return; }
            case "/logo" -> {
                String logoFile;
                synchronized (db) { logoFile = db.logo; }
                if (logoFile == null) icon(x); else media(x, logoFile);
                return;
            }
            case "/cert" -> {
                if (post) throw new Fail(405, "Faqat GET");
                String targetId = q.getOrDefault("id", "").trim().toUpperCase();
                if (targetId.isEmpty()) throw new Fail(400, "Sertifikat ID ko‘rsatilmagan");
                byte[] pdf;
                String filename;
                synchronized (db) {
                    Store.User foundUser = null;
                    Store.Course foundCourse = null;
                    for (Store.User u : db.users.values()) {
                        if (!"STUDENT".equals(u.role)) continue;
                        for (Integer cid : u.courses) {
                            Store.Course c = db.courses.get(cid);
                            Integer sc = u.scores.get(cid);
                            if (c == null || sc == null || sc < Certificate.PASS || !allLessonsCompleted(u, cid)) continue;
                            if (Store.buildCertId(db, u, c).equalsIgnoreCase(targetId)) {
                                foundUser = u;
                                foundCourse = c;
                                break;
                            }
                        }
                        if (foundUser != null) break;
                    }
                    if (foundUser == null) throw new Fail(404, "Sertifikat topilmadi yoki tasdiqlanmagan");
                    pdf = Certificate.pdf(db, foundUser, foundCourse, requestBaseUrl(x));
                    filename = "sertifikat-" + targetId.toLowerCase() + ".pdf";
                }
                x.getResponseHeaders().set("Content-Disposition", "inline; filename=\"" + filename + "\"");
                send(x, 200, "application/pdf", pdf);
                return;
            }
        }

        if (post && x.getRequestHeaders().getFirst("X-App") == null) {
            throw new Fail(403, "Ruxsat yo‘q");
        }

        if (path.equals("/api/login") && post) {
            login(x);
            return;
        }

        Store.User me = current(x);
        if (me == null) throw new Fail(401, "Avval tizimga kiring");
        boolean owner = "OWNER".equals(me.role);
        boolean teacher = "TEACHER".equals(me.role);
        boolean staff = owner || "ADMIN".equals(me.role) || teacher;

        boolean inExam;
        synchronized (db) { inExam = !staff && exam.active(db, me.id) != null; }
        if (inExam && (path.startsWith("/media/") || path.equals("/api/ai") || path.startsWith("/api/meet/"))) {
            throw new Fail(403, "Imtihon vaqtida yopiq");
        }
        if (path.equals("/api/exam") && !post) {
            Map<String, Object> view;
            synchronized (db) { view = exam.view(db, me); }
            json(x, 200, view);
            return;
        }

        if (path.equals("/api/meet/poll") && !post) {
            String room = sanitizeRoom(q.getOrDefault("room", ""));
            long after = q.containsKey("after") ? Long.parseLong(q.get("after").trim()) : 0L;
            if (room.isEmpty()) throw new Fail(400, "Xona kodi kerak");
            var list = meetRooms.get(room);
            var msgs = new ArrayList<>();
            long maxId = after;
            if (list != null) {
                for (MeetMsg m : list) {
                    if (m.id > after && m.fromId != me.id) {
                        msgs.add(Json.obj(
                                "id", m.id,
                                "fromId", m.fromId,
                                "fromName", m.fromName,
                                "type", m.type,
                                "payload", m.payload
                        ));
                    }
                    if (m.id > maxId) maxId = m.id;
                }
            }
            json(x, 200, Json.obj("ok", true, "lastId", maxId, "messages", msgs));
            return;
        }

        if (path.startsWith("/media/")) {
            String file = Paths.get(path.substring(7)).getFileName().toString();
            synchronized (db) {
                boolean ok = file.equals(db.homeVideo) || db.lessons.values().stream()
                        .anyMatch(l -> file.equals(l.video));
                if (!ok) throw new Fail(404, "Topilmadi");
            }
            media(x, file);
            return;
        }

        if (path.equals("/api/verify") && !post) {
            String queryId = q.getOrDefault("id", "").trim().toUpperCase();
            if (queryId.isEmpty()) throw new Fail(400, "Sertifikat ID kiriting");
            Map<String, Object> res = null;
            synchronized (db) {
                for (Store.User u : db.users.values()) {
                    if (!"STUDENT".equals(u.role)) continue;
                    for (Integer cid : u.courses) {
                        Store.Course c = db.courses.get(cid);
                        Integer score = u.scores.get(cid);
                        if (c == null || score == null || score < Certificate.PASS || !allLessonsCompleted(u, cid)) continue;
                        String certId = Store.buildCertId(db, u, c);
                        if (certId.equalsIgnoreCase(queryId)) {
                            String dateStr = (u.scoreDates != null && u.scoreDates.get(cid) != null)
                                    ? u.scoreDates.get(cid) : LocalDate.now().toString();
                            res = Json.obj(
                                    "valid", true,
                                    "certId", certId,
                                    "pdfUrl", requestBaseUrl(x) + "/cert?id=" + certId,
                                    "student", u.name,
                                    "course", c.title,
                                    "score", score,
                                    "grade", Certificate.grade(score),
                                    "date", dateStr
                            );
                            break;
                        }
                    }
                    if (res != null) break;
                }
            }
            if (res == null) throw new Fail(404, "Bunday sertifikat topilmadi yoki hali tasdiqlanmagan");
            json(x, 200, res);
            return;
        }

        if (path.equals("/api/export/csv") && !post) {
            if (!staff) throw new Fail(403, "Ruxsat yo‘q");
            int cid = q.containsKey("course") ? num(q, "course") : 0;
            String csv = buildCsvExport(cid);
            synchronized (db) {
                db.addAudit(me, "CSV_EXPORT", "Kurs ID: " + cid);
                db.save();
            }
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"topschool-hisobot.csv\"");
            send(x, 200, "text/csv; charset=utf-8", csv.getBytes(UTF_8));
            return;
        }

        if (path.equals("/api/certificate")) {
            byte[] pdf;
            int uid, cid;
            String certCode;
            synchronized (db) {
                uid = staff && q.containsKey("user") ? num(q, "user") : me.id;
                cid = num(q, "course");
                Store.User u = db.users.get(uid);
                Store.Course c = db.courses.get(cid);
                if (u == null || c == null) throw new Fail(404, "Ma’lumot topilmadi");
                if (!allLessonsCompleted(u, cid)) {
                    throw new Fail(403, "Avval yo‘nalishdagi barcha darslarni tugating");
                }
                Integer score = u.scores.get(cid);
                if (score == null || score < Certificate.PASS) {
                    throw new Fail(403, "Yakuniy testdan o‘tmagansiz (o‘tish bali: " + Certificate.PASS + "%)");
                }
                certCode = (c.certCode != null && !c.certCode.isBlank()) ? c.certCode.toLowerCase() : ("c" + cid);
                pdf = Certificate.pdf(db, u, c, requestBaseUrl(x));
                db.addAudit(me, "CERT_DOWNLOAD", u.name + " — " + c.title + " (" + score + "%)");
                db.save();
            }
            String filename = "sertifikat-" + certCode + "-" + uid + "-" + cid + ".pdf";
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
            send(x, 200, "application/pdf", pdf);
            return;
        }

        if (path.equals("/api/state") && !post) {
            state(x, me);
            return;
        }
        if (!post) throw new Fail(404, "Topilmadi");

        if (path.equals("/api/logout")) {
            String tok = token(x);
            if (tok != null) sessions.remove(tok);
            ok(x);
            return;
        }

        if (path.equals("/api/backup")) {
            if (!staff || teacher) throw new Fail(403, "Ruxsat yo‘q");
            Path p;
            synchronized (db) {
                p = db.backupNow();
                db.addAudit(me, "BACKUP", p.getFileName().toString());
                db.save();
            }
            json(x, 200, Json.obj("ok", true, "file", p.getFileName().toString()));
            return;
        }

        if (path.equals("/api/upload")) {
            if (!staff) throw new Fail(403, "Ruxsat yo‘q");
            upload(x, q, owner, me);
            return;
        }

        Map<String, String> f = params(new String(x.getRequestBody().readNBytes(500_000), UTF_8));

        if (path.equals("/api/meet/signal")) {
            String room = sanitizeRoom(need(f, "room"));
            String type = need(f, "type");
            String payload = f.getOrDefault("payload", "");
            var list = meetRooms.computeIfAbsent(room, k -> new CopyOnWriteArrayList<>());
            long id = meetSeq.getAndIncrement();
            list.add(new MeetMsg(id, room, me.id, me.name, type, payload));
            while (list.size() > 200) list.remove(0);
            json(x, 200, Json.obj("ok", true, "id", id));
            return;
        }

        if (path.equals("/api/lesson/complete")) {
            int lessonId = num(f, "lesson");
            synchronized (db) {
                Store.Lesson l = db.lessons.get(lessonId);
                if (l == null) throw new Fail(404, "Dars topilmadi");
                if (me.courses == null) me.courses = new LinkedHashSet<>();
                me.courses.add(l.courseId);
                if (me.completedLessons == null) me.completedLessons = new HashSet<>();
                me.completedLessons.add(lessonId);
                db.addAudit(me, "LESSON_DONE", l.title);
                db.save();
            }
            ok(x);
            return;
        }

        if (path.equals("/api/assignment/submit")) {
            int aid = num(f, "assignment");
            String answer = need(f, "answer");
            String link = f.getOrDefault("link", "").trim();
            synchronized (db) {
                Store.Assignment a = db.assignments.get(aid);
                if (a == null) throw new Fail(404, "Vazifa topilmadi");
                if (!staff && !me.courses.contains(a.courseId)) {
                    throw new Fail(403, "Bu yo‘nalishga biriktirilmagansiz");
                }
                String key = aid + "|" + me.id;
                Store.Submission sub = db.submissions.getOrDefault(key, new Store.Submission());
                if (sub.id == 0) sub.id = db.nextId++;
                sub.assignmentId = aid;
                sub.studentId = me.id;
                sub.answer = answer;
                sub.link = link;
                sub.updatedAt = LocalDate.now().toString();
                db.submissions.put(key, sub);
                db.addAudit(me, "TASK_SUBMIT", a.title);
                db.save();
            }
            ok(x);
            return;
        }

        if (path.equals("/api/ai")) {
            var lessons = new StringBuilder();
            synchronized (db) {
                db.lessons.values().stream()
                        .filter(l -> staff || me.courses.contains(l.courseId))
                        .forEach(l -> lessons.append("- ").append(l.title).append(": ").append(l.text).append('\n'));
            }
            String answer = Ai.ask(me, Ai.cut(lessons.toString(), 6000), f);
            synchronized (db) {
                if (!staff && exam.active(db, me.id) != null) {
                    throw new Fail(403, "Imtihon vaqtida yordam yopiq");
                }
            }
            json(x, 200, Json.obj("answer", answer));
            return;
        }

        if (path.startsWith("/api/exam/")) {
            synchronized (db) {
                if (!staff && path.equals("/api/exam/start")) {
                    int courseId = num(f, "course");
                    if (!me.courses.contains(courseId)) {
                        throw new Fail(403, "Bu yo‘nalishga biriktirilmagansiz");
                    }
                    if (!allLessonsCompleted(me, courseId)) {
                        throw new Fail(403, "Yakuniy testni topshirish uchun avval barcha darslarni tugating");
                    }
                }
                exam.action(path, db, me, f);
                if (path.equals("/api/exam/start")) {
                    db.addAudit(me, "EXAM_START", "Kurs ID: " + f.get("course"));
                    String currentToken = token(x);
                    sessions.entrySet().removeIf(e -> e.getValue() == me.id && !e.getKey().equals(currentToken));
                } else if (path.equals("/api/exam/finish")) {
                    db.addAudit(me, "EXAM_FINISH", "Yakunlandi");
                }
                db.save();
            }
            ok(x);
            return;
        }

        synchronized (db) {
            if (path.equals("/api/password")) {
                if (!staff) throw new Fail(403, "Parolni administrator almashtiradi");
                Store.setPassword(me, password(f));
                db.addAudit(me, "PASSWORD_CHANGE", "Parol yangilandi");
            } else {
                if (!staff) throw new Fail(403, "Student faqat darslarni ko‘ra oladi");
                switch (path) {
                    case "/api/user/add" -> {
                        if (teacher) throw new Fail(403, "O‘qituvchi akkaunt yarata olmaydi");
                        String role = need(f, "role");
                        if (!role.equals("STUDENT") && !(owner && (role.equals("ADMIN") || role.equals("TEACHER")))) {
                            throw new Fail(403, "Bu turdagi akkaunt ocha olmaysiz");
                        }
                        String login = need(f, "login");
                        if (db.findLogin(login) != null) throw new Fail(400, "Bu login band");
                        Store.User u = db.addUser(login, need(f, "name"), role, password(f));
                        u.courses.addAll(ids(f.get("courses")));
                        db.addAudit(me, "USER_ADD", u.name + " (" + role + ")");
                    }
                    case "/api/user/edit" -> {
                        if (teacher) throw new Fail(403, "O‘qituvchi akkauntlarni tahrirlay olmaydi");
                        Store.User u = target(f, owner);
                        u.courses.clear();
                        u.courses.addAll(ids(f.get("courses")));
                        if (!f.getOrDefault("password", "").isEmpty()) {
                            Store.setPassword(u, password(f));
                            sessions.values().removeIf(id -> id == u.id);
                        }
                        db.addAudit(me, "USER_EDIT", u.name);
                    }
                    case "/api/user/delete" -> {
                        if (teacher) throw new Fail(403, "O‘qituvchi akkaunt o‘chira olmaydi");
                        Store.User u = target(f, owner);
                        if ("OWNER".equals(u.role)) {
                            throw new Fail(403, "Owner akkauntini o‘chirish mumkin emas");
                        }
                        db.users.remove(u.id);
                        sessions.values().removeIf(id -> id == u.id);
                        db.attendance.keySet().removeIf(k -> k.endsWith("|" + u.id));
                        db.submissions.keySet().removeIf(k -> k.endsWith("|" + u.id));
                        db.addAudit(me, "USER_DELETE", u.name);
                    }
                    case "/api/course/add" -> {
                        if (!owner) throw new Fail(403, "Faqat owner");
                        Store.Course c = db.addCourse(need(f, "title"), "📚");
                        String code = f.getOrDefault("code", "").trim().toUpperCase();
                        if (!code.isEmpty()) c.certCode = code;
                        db.addAudit(me, "COURSE_ADD", c.title);
                    }
                    case "/api/lesson/delete" -> {
                        int lid = num(f, "id");
                        Store.Lesson l = db.lessons.remove(lid);
                        if (l != null) {
                            delete(l.video);
                            db.users.values().forEach(u -> {
                                if (u.completedLessons != null) u.completedLessons.remove(lid);
                            });
                            exam.generateForCourse(db, l.courseId);
                            db.addAudit(me, "LESSON_DELETE", l.title);
                        }
                    }
                    case "/api/assignment/add" -> {
                        int cid = num(f, "course");
                        if (!db.courses.containsKey(cid)) throw new Fail(404, "Kurs topilmadi");
                        var a = new Store.Assignment();
                        a.id = db.nextId++;
                        a.courseId = cid;
                        a.title = need(f, "title");
                        a.description = need(f, "description");
                        a.dueDate = f.getOrDefault("dueDate", "").trim();
                        db.assignments.put(a.id, a);
                        db.addAudit(me, "TASK_ADD", a.title);
                    }
                    case "/api/assignment/delete" -> {
                        int aid = num(f, "id");
                        Store.Assignment a = db.assignments.remove(aid);
                        db.submissions.keySet().removeIf(k -> k.startsWith(aid + "|"));
                        db.addAudit(me, "TASK_DELETE", a != null ? a.title : "ID:" + aid);
                    }
                    case "/api/assignment/review" -> {
                        int aid = num(f, "assignment");
                        int sid = num(f, "student");
                        int grade = num(f, "grade");
                        if (grade < 0 || grade > 100) throw new Fail(400, "Baho 0 dan 100 gacha bo‘ladi");
                        Store.Submission sub = db.submissions.get(aid + "|" + sid);
                        if (sub == null) throw new Fail(404, "Topshiriq topilmadi");
                        sub.grade = grade;
                        sub.feedback = f.getOrDefault("feedback", "").trim();
                        Store.User stUser = db.users.get(sid);
                        db.addAudit(me, "TASK_GRADE", (stUser != null ? stUser.name : "ID:" + sid) + " -> " + grade + "/100");
                    }
                    case "/api/attendance" -> {
                        Store.User u = student(f);
                        String date = LocalDate.parse(need(f, "date")).toString();
                        String status = Store.normalizeAttendance(f.getOrDefault("status", f.get("present")));
                        if (status == null) throw new Fail(400, "Davomat holati noto‘g‘ri");
                        db.attendance.put(num(f, "course") + "|" + date + "|" + u.id, status);
                        db.addAudit(me, "ATTENDANCE", u.name + " (" + date + "): " + status);
                    }
                    case "/api/score" -> {
                        Store.User u = student(f);
                        int score = num(f, "score");
                        if (score < 0 || score > 100) throw new Fail(400, "Ball 0 dan 100 gacha bo‘ladi");
                        int cid = num(f, "course");
                        if (u.scores == null) u.scores = new HashMap<>();
                        if (u.scoreDates == null) u.scoreDates = new HashMap<>();
                        u.scores.put(cid, score);
                        u.scoreDates.put(cid, LocalDate.now().toString());
                        Store.Course c = db.courses.get(cid);
                        db.addAudit(me, "SCORE_SET", u.name + " — " + (c != null ? c.title : "Kurs #" + cid) + ": " + score);
                    }
                    default -> throw new Fail(404, "Topilmadi");
                }
            }
            db.save();
            db.backupIfNeeded(10 * 60 * 1000L);
        }
        ok(x);
    }

    static String sanitizeRoom(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    static boolean allLessonsCompleted(Store.User u, int courseId) {
        List<Integer> ids = db.lessons.values().stream()
                .filter(l -> l.courseId == courseId)
                .map(l -> l.id)
                .toList();
        if (ids.isEmpty()) return false;
        Set<Integer> done = u.completedLessons != null ? u.completedLessons : Set.of();
        return done.containsAll(ids);
    }

    static String buildCsvExport(int filterCourseId) {
        var sb = new StringBuilder();
        sb.append("Kurs,Sana,Talaba,Login,Holat,Ball\n");
        synchronized (db) {
            for (var e : db.attendance.entrySet()) {
                String[] p = e.getKey().split("\\|");
                if (p.length != 3) continue;
                int cid = Integer.parseInt(p[0]);
                if (filterCourseId > 0 && cid != filterCourseId) continue;
                String date = p[1];
                int uid = Integer.parseInt(p[2]);
                Store.Course c = db.courses.get(cid);
                Store.User u = db.users.get(uid);
                if (c == null || u == null) continue;
                Integer sc = u.scores != null ? u.scores.get(cid) : null;
                sb.append('"').append(c.title.replace("\"", "\"\"")).append("\",")
                        .append('"').append(date).append("\",")
                        .append('"').append(u.name.replace("\"", "\"\"")).append("\",")
                        .append('"').append(u.login.replace("\"", "\"\"")).append("\",")
                        .append('"').append(e.getValue()).append("\",")
                        .append(sc != null ? sc : "").append('\n');
            }
        }
        return sb.toString();
    }

    static void state(HttpExchange x, Store.User me) throws Exception {
        boolean owner = "OWNER".equals(me.role);
        boolean teacher = "TEACHER".equals(me.role);
        boolean staff = owner || "ADMIN".equals(me.role) || teacher;

        Map<String, Object> payload;
        synchronized (db) {
            var courseList = new ArrayList<>();
            for (Store.Course c : db.courses.values()) {
                boolean mine = staff || (me.courses != null && me.courses.contains(c.id));
                int totalLessons = (int) db.lessons.values().stream().filter(l -> l.courseId == c.id).count();
                int completedLessons = (int) db.lessons.values().stream()
                        .filter(l -> l.courseId == c.id && me.completedLessons != null && me.completedLessons.contains(l.id))
                        .count();
                courseList.add(Json.obj(
                        "id", c.id,
                        "title", c.title,
                        "icon", c.icon,
                        "certCode", c.certCode,
                        "hasCertTemplate", c.certTemplate != null && !c.certTemplate.isBlank(),
                        "mine", mine,
                        "totalLessons", totalLessons,
                        "completedLessons", completedLessons
                ));
            }

            var lessonList = new ArrayList<>();
            for (Store.Lesson l : db.lessons.values()) {
                boolean canSee = staff || (me.courses != null && me.courses.contains(l.courseId));
                if (!canSee) continue;
                boolean completed = me.completedLessons != null && me.completedLessons.contains(l.id);
                lessonList.add(Json.obj(
                        "id", l.id,
                        "course", l.courseId,
                        "title", l.title,
                        "text", l.text,
                        "video", l.video,
                        "completed", completed
                ));
            }

            var assignmentList = new ArrayList<>();
            for (Store.Assignment a : db.assignments.values()) {
                boolean canSee = staff || (me.courses != null && me.courses.contains(a.courseId));
                if (!canSee) continue;
                assignmentList.add(Json.obj(
                        "id", a.id,
                        "course", a.courseId,
                        "title", a.title,
                        "description", a.description,
                        "dueDate", a.dueDate
                ));
            }

            var submissionList = new ArrayList<>();
            for (Store.Submission sub : db.submissions.values()) {
                Store.Assignment a = db.assignments.get(sub.assignmentId);
                if (a == null) continue;
                boolean canSee = staff || sub.studentId == me.id;
                if (!canSee) continue;
                submissionList.add(Json.obj(
                        "id", sub.id,
                        "assignment", sub.assignmentId,
                        "student", sub.studentId,
                        "answer", sub.answer,
                        "link", sub.link,
                        "updatedAt", sub.updatedAt,
                        "grade", sub.grade,
                        "feedback", sub.feedback
                ));
            }

            var userList = new ArrayList<>();
            for (Store.User u : db.users.values()) {
                if (!staff && u.id != me.id) continue;
                userList.add(Json.obj(
                        "id", u.id,
                        "login", u.login,
                        "name", u.name,
                        "role", u.role,
                        "courses", new ArrayList<>(u.courses != null ? u.courses : Set.of()),
                        "completedLessons", new ArrayList<>(u.completedLessons != null ? u.completedLessons : Set.of()),
                        "scores", u.scores != null ? u.scores : Map.of(),
                        "scoreDates", u.scoreDates != null ? u.scoreDates : Map.of()
                ));
            }

            // 3000-4000 talaba bo'lganda ham davomatni tez hisoblash uchun [courseId|studentId] -> int[3] {total, present, absent}
            Map<String, int[]> attStatsMap = new HashMap<>();
            for (var entry : db.attendance.entrySet()) {
                String[] p = entry.getKey().split("\\|");
                if (p.length == 3) {
                    String st = Store.normalizeAttendance(entry.getValue());
                    if (st != null) {
                        int[] arr = attStatsMap.computeIfAbsent(p[0] + "|" + p[2], k -> new int[3]);
                        arr[0]++;
                        if ("PRESENT".equals(st)) arr[1]++;
                        else if ("ABSENT".equals(st)) arr[2]++;
                    }
                }
            }

            int totalStudents = 0;
            int nbRiskCount = 0;
            int attTotal = 0;
            int attPresent = 0;
            int scoreSum = 0;
            int scoreCount = 0;
            int certEligibleCount = 0;

            for (Store.User u : db.users.values()) {
                if (!"STUDENT".equals(u.role)) continue;
                totalStudents++;
                boolean userHasNbRisk = false;
                for (Integer cid : (u.courses != null ? u.courses : Set.<Integer>of())) {
                    int[] arr = attStatsMap.get(cid + "|" + u.id);
                    if (arr != null) {
                        int cTot = arr[0];
                        int cPres = arr[1];
                        int cAbs = arr[2];
                        attTotal += cTot;
                        attPresent += cPres;
                        if (cTot > 0 && (cAbs * 100.0 / cTot) >= 25.0) {
                            userHasNbRisk = true;
                        }
                    }
                    Integer sc = u.scores != null ? u.scores.get(cid) : null;
                    if (sc != null) {
                        scoreSum += sc;
                        scoreCount++;
                        if (sc >= Certificate.PASS && allLessonsCompleted(u, cid)) {
                            certEligibleCount++;
                        }
                    }
                }
                if (userHasNbRisk) nbRiskCount++;
            }

            Integer avgAttendancePct = attTotal > 0 ? (int) Math.round((attPresent * 100.0) / attTotal) : null;
            Integer avgScore = scoreCount > 0 ? (int) Math.round((scoreSum * 1.0) / scoreCount) : null;

            var logs = new ArrayList<>();
            if (staff && db.auditLogs != null) {
                for (Store.AuditEntry e : db.auditLogs.stream().limit(30).toList()) {
                    logs.add(Json.obj(
                            "time", e.time,
                            "actor", e.actor,
                            "role", e.role,
                            "action", e.action,
                            "detail", e.detail
                    ));
                }
            }

            Map<String, Object> meMap = Json.obj(
                    "id", me.id,
                    "login", me.login,
                    "name", me.name,
                    "role", me.role,
                    "courses", new ArrayList<>(me.courses != null ? me.courses : Set.of()),
                    "completedLessons", new ArrayList<>(me.completedLessons != null ? me.completedLessons : Set.of()),
                    "scores", me.scores != null ? me.scores : Map.of(),
                    "scoreDates", me.scoreDates != null ? me.scoreDates : Map.of()
            );

            Map<String, Object> statsMap = Json.obj(
                    "totalStudents", totalStudents,
                    "totalCourses", db.courses.size(),
                    "avgAttendancePct", avgAttendancePct,
                    "nbRiskCount", nbRiskCount,
                    "avgScore", avgScore,
                    "certEligibleCount", certEligibleCount
            );

            payload = Json.obj(
                    "me", meMap,
                    "today", LocalDate.now().toString(),
                    "pass", Certificate.PASS,
                    "homeVideo", db.homeVideo,
                    "courses", courseList,
                    "lessons", lessonList,
                    "assignments", assignmentList,
                    "submissions", submissionList,
                    "users", userList,
                    "attendance", db.attendance,
                    "stats", statsMap,
                    "auditLogs", logs
            );
        }
        json(x, 200, payload);
    }

    static Store.User current(HttpExchange x) throws Exception {
        String tok = token(x);
        if (tok == null) return null;
        Integer uid = sessions.get(tok);
        if (uid == null) return null;
        synchronized (db) {
            return db.users.get(uid);
        }
    }

    static String token(HttpExchange x) {
        String cookie = x.getRequestHeaders().getFirst("Cookie");
        if (cookie == null) return null;
        for (String part : cookie.split(";")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals("sid")) return kv[1];
        }
        return null;
    }

    static void login(HttpExchange x) throws Exception {
        String ip = x.getRemoteAddress().getAddress().getHostAddress();
        long now = System.currentTimeMillis();
        long[] fArr = fails.get(ip);
        if (fArr != null && fArr[0] >= 5 && now - fArr[1] < 60_000) {
            throw new Fail(429, "Ko‘p urinish. 1 daqiqa kuting");
        }
        Map<String, String> f = params(new String(x.getRequestBody().readNBytes(10_000), UTF_8));
        String login = need(f, "login");
        String pass = need(f, "password");
        Store.User u;
        synchronized (db) {
            u = db.findLogin(login);
            if (u == null || u.hash == null || u.salt == null || !MessageDigest.isEqual(u.hash, Store.hash(pass, u.salt))) {
                long[] next = fArr == null || now - fArr[1] >= 60_000 ? new long[]{1, now} : new long[]{fArr[0] + 1, now};
                fails.put(ip, next);
                throw new Fail(401, "Login yoki parol noto‘g‘ri");
            }
            fails.remove(ip);
            db.addAudit(u, "LOGIN", ip);
            db.save();
        }
        String sid = Store.randomText(24);
        sessions.put(sid, u.id);
        x.getResponseHeaders().add("Set-Cookie", "sid=" + sid + "; HttpOnly; Path=/; SameSite=Lax");
        ok(x);
    }

    static void upload(HttpExchange x, Map<String, String> q, boolean owner, Store.User me) throws Exception {
        String kind = q.getOrDefault("kind", "");
        String rawName = q.getOrDefault("filename", "file.bin");
        String cleanName = Paths.get(rawName).getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
        if (cleanName.isBlank()) cleanName = "file.bin";
        String stored = System.currentTimeMillis() + "_" + Store.randomText(6) + "_" + cleanName;
        Path target = Store.UPLOADS.resolve(stored).normalize();
        if (!target.startsWith(Store.UPLOADS.normalize())) {
            throw new Fail(400, "Fayl nomi noto‘g‘ri");
        }
        try (InputStream in = x.getRequestBody()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        synchronized (db) {
            switch (kind) {
                case "home" -> {
                    if (!owner) throw new Fail(403, "Faqat owner");
                    delete(db.homeVideo);
                    db.homeVideo = stored;
                    db.addAudit(me, "UPLOAD_HOME", stored);
                }
                case "logo" -> {
                    if (!owner) throw new Fail(403, "Faqat owner");
                    delete(db.logo);
                    db.logo = stored;
                    db.addAudit(me, "UPLOAD_LOGO", stored);
                }
                case "certificate" -> {
                    if (!owner) throw new Fail(403, "Faqat owner");
                    delete(db.certBackground);
                    db.certBackground = stored;
                    db.addAudit(me, "UPLOAD_CERT_BG", stored);
                }
                case "course_cert" -> {
                    if (!owner) throw new Fail(403, "Faqat owner");
                    int cid = num(q, "course");
                    Store.Course c = db.courses.get(cid);
                    if (c == null) throw new Fail(404, "Kurs topilmadi");
                    delete(c.certTemplate);
                    c.certTemplate = stored;
                    db.addAudit(me, "UPLOAD_COURSE_CERT", c.title);
                }
                case "lesson" -> {
                    int cid = num(q, "course");
                    if (!db.courses.containsKey(cid)) throw new Fail(404, "Kurs topilmadi");
                    var l = new Store.Lesson();
                    l.id = db.nextId++;
                    l.courseId = cid;
                    l.title = need(q, "title");
                    l.text = q.getOrDefault("text", "");
                    l.video = stored;
                    db.lessons.put(l.id, l);
                    for (Store.User u : db.users.values()) {
                        if (u.courses == null) u.courses = new LinkedHashSet<>();
                        u.courses.add(cid);
                    }
                    exam.generateForCourse(db, cid);
                    db.addAudit(me, "LESSON_ADD", l.title);
                }
                default -> throw new Fail(400, "Noma’lum yuklash turi");
            }
            db.save();
        }
        ok(x);
    }

    static void media(HttpExchange x, String file) throws Exception {
        Path p = Store.UPLOADS.resolve(Paths.get(file).getFileName().toString()).normalize();
        if (!p.startsWith(Store.UPLOADS.normalize()) || !Files.exists(p) || !Files.isRegularFile(p)) {
            throw new Fail(404, "Fayl topilmadi");
        }
        String lower = p.getFileName().toString().toLowerCase();
        String mime = lower.endsWith(".png") ? "image/png"
                : (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) ? "image/jpeg"
                : lower.endsWith(".webp") ? "image/webp"
                : lower.endsWith(".webm") ? "video/webm"
                : lower.endsWith(".mov") ? "video/quicktime"
                : "video/mp4";

        long total = Files.size(p);
        Headers respHeaders = x.getResponseHeaders();
        respHeaders.set("Content-Type", mime);
        respHeaders.set("Accept-Ranges", "bytes");

        String rangeHeader = x.getRequestHeaders().getFirst("Range");
        long start = 0;
        long end = total - 1;
        boolean partial = false;

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            partial = true;
            String spec = rangeHeader.substring("bytes=".length()).split(",")[0].trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String sPart = spec.substring(0, dash).trim();
                String ePart = spec.substring(dash + 1).trim();
                if (!sPart.isEmpty()) {
                    start = Long.parseLong(sPart);
                    end = ePart.isEmpty() ? (total - 1) : Math.min(Long.parseLong(ePart), total - 1);
                } else if (!ePart.isEmpty()) {
                    long suffix = Long.parseLong(ePart);
                    start = Math.max(0, total - suffix);
                    end = total - 1;
                }
            }
            if (start < 0 || start >= total || start > end) {
                respHeaders.set("Content-Range", "bytes */" + total);
                x.sendResponseHeaders(416, -1);
                x.close();
                return;
            }
        }

        long contentLength = end - start + 1;
        if (partial) {
            respHeaders.set("Content-Range", "bytes " + start + "-" + end + "/" + total);
            x.sendResponseHeaders(206, contentLength);
        } else {
            x.sendResponseHeaders(200, contentLength);
        }

        if ("HEAD".equalsIgnoreCase(x.getRequestMethod())) {
            x.close();
            return;
        }

        try (InputStream in = Files.newInputStream(p); OutputStream out = x.getResponseBody()) {
            long skipped = 0;
            while (skipped < start) {
                long n = in.skip(start - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            byte[] buf = new byte[65536];
            long remaining = contentLength;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int read = in.read(buf, 0, toRead);
                if (read < 0) break;
                out.write(buf, 0, read);
                remaining -= read;
            }
            out.flush();
        } finally {
            x.close();
        }
    }

    static void staticFile(HttpExchange x, String name, String mime) throws Exception {
        Path webRoot = Path.of("web").normalize();
        Path p = webRoot.resolve(Paths.get(name).getFileName().toString()).normalize();
        if (!p.startsWith(webRoot) || !Files.exists(p) || !Files.isRegularFile(p)) {
            throw new Fail(404, "Sahifa topilmadi");
        }
        send(x, 200, mime, Files.readAllBytes(p));
    }

    static void icon(HttpExchange x) throws Exception {
        BufferedImage img = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(127, 29, 29));
        g.fillRoundRect(0, 0, 128, 128, 28, 28);
        g.setColor(Color.WHITE);
        g.setFont(new Font("SansSerif", Font.BOLD, 48));
        g.drawString("TS", 30, 80);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        send(x, 200, "image/png", out.toByteArray());
    }

    static void delete(String file) {
        if (file == null || file.isBlank()) return;
        try {
            Path p = Store.UPLOADS.resolve(Paths.get(file).getFileName().toString()).normalize();
            if (p.startsWith(Store.UPLOADS.normalize())) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) { }
    }

    static Store.User target(Map<String, String> f, boolean owner) {
        int id = num(f, "id");
        Store.User u = db.users.get(id);
        if (u == null) throw new Fail(404, "Foydalanuvchi topilmadi");
        if ("OWNER".equals(u.role) || (!owner && "ADMIN".equals(u.role))) {
            throw new Fail(403, "Ruxsat yo‘q");
        }
        return u;
    }

    static Store.User student(Map<String, String> f) {
        int id = num(f, "user");
        Store.User u = db.users.get(id);
        if (u == null) throw new Fail(404, "Talaba topilmadi");
        return u;
    }

    static Set<Integer> ids(String raw) {
        Set<Integer> out = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(Integer.parseInt(t));
        }
        return out;
    }

    static String need(Map<String, String> m, String key) {
        String v = m.getOrDefault(key, "").trim();
        if (v.isEmpty()) throw new Fail(400, key + " maydoni bo‘sh");
        return v;
    }

    static String password(Map<String, String> f) {
        String p = need(f, "password");
        if (p.length() < 6) throw new Fail(400, "Parol kamida 6 belgi bo‘lsin");
        return p;
    }

    static int num(Map<String, String> m, String key) {
        String v = m.get(key);
        if (v == null || v.isBlank()) throw new Fail(400, key + " ko‘rsatilmagan");
        return Integer.parseInt(v.trim());
    }

    static Map<String, String> params(String raw) throws UnsupportedEncodingException {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            String k = URLDecoder.decode(kv[0], UTF_8);
            String v = kv.length == 2 ? URLDecoder.decode(kv[1], UTF_8) : "";
            map.put(k, v);
        }
        return map;
    }

    static void ok(HttpExchange x) throws IOException {
        json(x, 200, Json.obj("ok", true));
    }

    static void json(HttpExchange x, int code, Object obj) throws IOException {
        send(x, code, "application/json; charset=utf-8", Json.write(obj).getBytes(UTF_8));
    }

    static void send(HttpExchange x, int code, String mime, byte[] body) throws IOException {
        x.getResponseHeaders().set("Content-Type", mime);
        x.sendResponseHeaders(code, body.length);
        try (OutputStream os = x.getResponseBody()) {
            os.write(body);
        }
    }
}