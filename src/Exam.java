import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Imtihon savollari, test urinishlari va natijalarni boshqaradi. */
public class Exam implements Serializable {
    private static final long serialVersionUID = 1L;
    static final Path FILE = Store.DIR.resolve("exam.bin");
    static final int DURATION_SEC = 20 * 60;

    public static class Question implements Serializable {
        private static final long serialVersionUID = 1L;
        int id, course, correct;
        String text;
        List<String> options = new ArrayList<>();
    }

    public static class Attempt implements Serializable {
        private static final long serialVersionUID = 1L;
        int id, course, user, leaves;
        long startedAt;
        boolean done;
        Integer score;
        List<Integer> questionIds = new ArrayList<>();
        Map<Integer, Integer> answers = new HashMap<>();
    }

    int nextId = 1;
    final List<Question> questions = new ArrayList<>();
    final List<Attempt> attempts = new ArrayList<>();

    static Exam load() throws Exception {
        Files.createDirectories(Store.DIR);
        if (Files.exists(FILE)) {
            try (var in = new ObjectInputStream(Files.newInputStream(FILE))) {
                Exam e = (Exam) in.readObject();
                if (e.questions != null) {
                    for (Question q : e.questions) {
                        if (q.options == null) q.options = new ArrayList<>();
                    }
                }
                if (e.attempts != null) {
                    for (Attempt a : e.attempts) {
                        if (a.questionIds == null) a.questionIds = new ArrayList<>();
                        if (a.answers == null) a.answers = new HashMap<>();
                    }
                }
                return e;
            }
        }
        return new Exam();
    }

    synchronized void save() throws IOException {
        Path tmp = Store.DIR.resolve("exam.tmp");
        try (var out = new ObjectOutputStream(Files.newOutputStream(tmp))) {
            out.writeObject(this);
        }
        Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
    }

    void generateForCourse(Store db, int courseId) throws IOException {
        boolean exists = questions.stream().anyMatch(q -> q.course == courseId);
        if (exists) return;
        Store.Course c = db.courses.get(courseId);
        if (c == null) return;
        List<Store.Lesson> courseLessons = db.lessons.values().stream()
                .filter(l -> l.courseId == courseId)
                .toList();
        if (courseLessons.isEmpty()) return;

        for (Store.Lesson l : courseLessons) {
            Question q = new Question();
            q.id = nextId++;
            q.course = courseId;
            q.text = "\"" + l.title + "\" darsi bo‘yicha asosiy maqsad nimadan iborat?";
            q.options = List.of(
                    "Mavzuni amaliy qo‘llash va asosiy tamoyillarni o‘zlashtirish",
                    "Faqat nazariy ta’rifni yod olish",
                    "Darsni o‘tkazib yuborish",
                    "Hech biri to‘g‘ri emas"
            );
            q.correct = 0;
            questions.add(q);
        }
        save();
    }

    Attempt active(Store db, int userId) {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Attempt a : attempts) {
            if (a.user == userId && !a.done) {
                long elapsedSec = (now - a.startedAt) / 1000L;
                if (elapsedSec >= DURATION_SEC) {
                    finishAttempt(db, a);
                    changed = true;
                } else {
                    return a;
                }
            }
        }
        if (changed) {
            try { save(); } catch (IOException ignored) { }
        }
        return null;
    }

    private void finishAttempt(Store db, Attempt a) {
        if (a.done) return;
        a.done = true;
        List<Question> qs = questions.stream()
                .filter(q -> a.questionIds.contains(q.id))
                .toList();
        int total = qs.size();
        int right = 0;
        for (Question q : qs) {
            Integer chosen = a.answers.get(q.id);
            if (chosen != null && chosen == q.correct) {
                right++;
            }
        }
        int score = total > 0 ? (int) Math.round((right * 100.0) / total) : 0;
        a.score = score;

        Store.User u = db.users.get(a.user);
        if (u != null) {
            if (u.scores == null) u.scores = new HashMap<>();
            if (u.scoreDates == null) u.scoreDates = new HashMap<>();
            u.scores.put(a.course, score);
            u.scoreDates.put(a.course, java.time.LocalDate.now().toString());
        }
    }

    Map<String, Object> view(Store db, Store.User me) {
        boolean staff = !"STUDENT".equals(me.role);
        Attempt act = active(db, me.id);
        Map<String, Object> activeMap = null;
        if (act != null && !staff) {
            long elapsedSec = Math.max(0L, (System.currentTimeMillis() - act.startedAt) / 1000L);
            long leftSec = Math.max(0L, DURATION_SEC - elapsedSec);
            List<Map<String, Object>> qList = new ArrayList<>();
            for (Integer qid : act.questionIds) {
                Question q = questions.stream().filter(x -> x.id == qid).findFirst().orElse(null);
                if (q != null) {
                    qList.add(Json.obj(
                            "id", q.id,
                            "text", q.text,
                            "options", q.options,
                            "chosen", act.answers.get(q.id)
                    ));
                }
            }
            activeMap = Json.obj(
                    "id", act.id,
                    "course", act.course,
                    "left", leftSec,
                    "leaves", act.leaves,
                    "questions", qList
            );
        }

        Set<Integer> doneLessons = (me.completedLessons != null) ? me.completedLessons : Set.of();
        List<Map<String, Object>> courseViews = new ArrayList<>();
        for (Integer cid : me.courses) {
            Store.Course c = db.courses.get(cid);
            if (c == null) continue;
            int qCount = (int) questions.stream().filter(q -> q.course == cid).count();
            int totalLessons = (int) db.lessons.values().stream().filter(l -> l.courseId == cid).count();
            int completedCount = (int) db.lessons.values().stream()
                    .filter(l -> l.courseId == cid && doneLessons.contains(l.id)).count();
            boolean lessonsCompleted = totalLessons > 0 && completedCount >= totalLessons;
            boolean taken = attempts.stream().anyMatch(a -> a.user == me.id && a.course == cid && a.done);
            courseViews.add(Json.obj(
                    "course", cid,
                    "count", qCount,
                    "totalLessons", totalLessons,
                    "completedLessons", completedCount,
                    "lessonsCompleted", lessonsCompleted,
                    "taken", taken
            ));
        }

        List<Map<String, Object>> allQuestions = staff ? questions.stream().map(q -> Json.obj(
                "id", q.id,
                "course", q.course,
                "text", q.text,
                "options", q.options,
                "correct", q.correct
        )).toList() : List.of();

        List<Map<String, Object>> allAttempts = staff ? attempts.stream().map(a -> Json.obj(
                "id", a.id,
                "course", a.course,
                "user", a.user,
                "done", a.done,
                "score", a.score,
                "leaves", a.leaves
        )).toList() : List.of();

        return Json.obj(
                "active", activeMap,
                "courses", courseViews,
                "questions", allQuestions,
                "attempts", allAttempts
        );
    }

    private void start(Store db, Store.User me, int courseId) throws IOException {
        if (!db.courses.containsKey(courseId)) {
            throw new Main.Fail(404, "Kurs topilmadi");
        }
        boolean alreadyDone = attempts.stream()
                .anyMatch(a -> a.user == me.id && a.course == courseId && a.done);
        if (alreadyDone) {
            throw new Main.Fail(400, "Imtihon faqat bir marta topshiriladi");
        }
        Attempt existing = active(db, me.id);
        if (existing != null) {
            return;
        }
        List<Question> pool = questions.stream().filter(q -> q.course == courseId).toList();
        if (pool.isEmpty()) {
            throw new Main.Fail(400, "Bu kurs uchun imtihon yo‘q");
        }
        Attempt a = new Attempt();
        a.id = nextId++;
        a.course = courseId;
        a.user = me.id;
        a.startedAt = System.currentTimeMillis();
        for (Question q : pool) {
            a.questionIds.add(q.id);
        }
        attempts.add(a);
        save();
    }

    void action(String path, Store db, Store.User me, Map<String, String> f) throws Exception {
        boolean staff = !"STUDENT".equals(me.role);
        if (staff) {
            switch (path) {
                case "/api/exam/question" -> {
                    int course = Main.num(f, "course");
                    String text = Main.need(f, "text");
                    String o0 = Main.need(f, "o0");
                    String o1 = Main.need(f, "o1");
                    String o2 = Main.need(f, "o2");
                    String o3 = Main.need(f, "o3");
                    int correct = Main.num(f, "correct");
                    if (correct < 0 || correct > 3 || !db.courses.containsKey(course)) {
                        throw new Main.Fail(400, "Noto‘g‘ri ma’lumot");
                    }
                    Question q = new Question();
                    q.id = nextId++;
                    q.course = course;
                    q.text = text;
                    q.options = List.of(o0, o1, o2, o3);
                    q.correct = correct;
                    questions.add(q);
                    save();
                }
                case "/api/exam/delete" -> {
                    int id = Main.num(f, "id");
                    questions.removeIf(q -> q.id == id);
                    save();
                }
                case "/api/exam/reset" -> {
                    int userId = Main.num(f, "user");
                    int courseId = Main.num(f, "course");
                    attempts.removeIf(a -> a.user == userId && a.course == courseId);
                    Store.User u = db.users.get(userId);
                    if (u != null && u.scores != null) {
                        u.scores.remove(courseId);
                    }
                    save();
                    db.save();
                }
                default -> throw new Main.Fail(404, "Topilmadi");
            }
        } else {
            switch (path) {
                case "/api/exam/start" -> start(db, me, Main.num(f, "course"));
                case "/api/exam/answer" -> {
                    Attempt a = active(db, me.id);
                    if (a == null) throw new Main.Fail(400, "Imtihon yakunlangan");
                    int qId = Main.num(f, "question");
                    int choice = Main.num(f, "choice");
                    if (a.questionIds.stream().noneMatch(x -> x == qId)) {
                        throw new Main.Fail(400, "Savol topilmadi");
                    }
                    a.answers.put(qId, choice);
                    save();
                }
                case "/api/exam/leave" -> {
                    Attempt a = active(db, me.id);
                    if (a != null) {
                        a.leaves++;
                        if (a.leaves >= 2) {
                            finishAttempt(db, a);
                            db.save();
                        }
                        save();
                    }
                }
                case "/api/exam/finish" -> {
                    Attempt a = active(db, me.id);
                    if (a != null) {
                        finishAttempt(db, a);
                        save();
                        db.save();
                    }
                }
                default -> throw new Main.Fail(404, "Topilmadi");
            }
        }
    }
}
