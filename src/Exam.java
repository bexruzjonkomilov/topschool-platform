import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

/** Imtihon savollari, test urinishlari va natijalarni boshqaradi. */
public class Exam implements Serializable {
    private static final long serialVersionUID = 2L;
    static final Path FILE = Store.DIR.resolve("exam.bin");
    static final int DURATION_SEC = 20 * 60;

    public static class Question implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, course, correct;
        String text;
        String[] options = new String[0];
    }

    public static class Attempt implements Serializable {
        private static final long serialVersionUID = 2L;
        int id, course, user, leaves;
        String type = "FINAL";   // LESSON, MOCK, MID, FINAL
        long startedAt;
        boolean done;
        Integer score;
        int[] questionIds = new int[0];
        Map<Integer, Integer> answers = new HashMap<>();
    }

    int nextId = 1;
    Question[] questions = new Question[0];
    Attempt[] attempts = new Attempt[0];

    static Exam load() throws Exception {
        Files.createDirectories(Store.DIR);
        if (Files.exists(FILE)) {
            try (var in = new ObjectInputStream(Files.newInputStream(FILE))) {
                Exam e = (Exam) in.readObject();
                if (e.questions == null) e.questions = new Question[0];
                for (Question q : e.questions) {
                    if (q.options == null) q.options = new String[0];
                }
                if (e.attempts == null) e.attempts = new Attempt[0];
                for (Attempt a : e.attempts) {
                    if (a.questionIds == null) a.questionIds = new int[0];
                    if (a.answers == null) a.answers = new HashMap<>();
                    if (a.type == null || a.type.isBlank()) a.type = "FINAL";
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

    private void addQuestion(Question q) {
        Question[] next = Arrays.copyOf(questions, questions.length + 1);
        next[questions.length] = q;
        questions = next;
    }

    private void removeQuestionById(int id) {
        int count = 0;
        for (Question q : questions) {
            if (q.id != id) count++;
        }
        Question[] next = new Question[count];
        int idx = 0;
        for (Question q : questions) {
            if (q.id != id) next[idx++] = q;
        }
        questions = next;
    }

    private void addAttempt(Attempt a) {
        Attempt[] next = Arrays.copyOf(attempts, attempts.length + 1);
        next[attempts.length] = a;
        attempts = next;
    }

    private void removeAttempts(int userId, int courseId) {
        int count = 0;
        for (Attempt a : attempts) {
            if (!(a.user == userId && a.course == courseId)) count++;
        }
        Attempt[] next = new Attempt[count];
        int idx = 0;
        for (Attempt a : attempts) {
            if (!(a.user == userId && a.course == courseId)) next[idx++] = a;
        }
        attempts = next;
    }

    private Question findQuestion(int id) {
        for (Question q : questions) {
            if (q.id == id) return q;
        }
        return null;
    }

    private static boolean hasId(int[] arr, int id) {
        if (arr == null) return false;
        for (int v : arr) {
            if (v == id) return true;
        }
        return false;
    }

    void generateForCourse(Store db, int courseId) throws IOException {
        for (Question q : questions) {
            if (q.course == courseId) return;
        }
        Store.Course c = db.courses.get(courseId);
        if (c == null) return;

        int lessonCount = 0;
        for (Store.Lesson l : db.lessons.values()) {
            if (l.courseId == courseId) lessonCount++;
        }
        if (lessonCount == 0) return;

        for (Store.Lesson l : db.lessons.values()) {
            if (l.courseId != courseId) continue;

            Question q1 = new Question();
            q1.id = nextId++;
            q1.course = courseId;
            q1.text = "\"" + l.title + "\" darsi bo‘yicha asosiy maqsad nimadan iborat?";
            q1.options = new String[]{
                    "Mavzuni amaliy qo‘llash va asosiy tamoyillarni o‘zlashtirish",
                    "Faqat nazariy ta’rifni yod olish",
                    "Darsni o‘tkazib yuborish",
                    "Hech biri to‘g‘ri emas"
            };
            q1.correct = 0;
            addQuestion(q1);

            Question q2 = new Question();
            q2.id = nextId++;
            q2.course = courseId;
            q2.text = "\"" + l.title + "\" darsidagi bilimlarni mustahkamlashning eng samarali usuli qaysi?";
            q2.options = new String[]{
                    "Amaliy vazifa bajarish va xatolarni tahlil qilish",
                    "Faqat videoni oxirigacha o‘tkazib yuborish",
                    "Testni taxmin bilan belgilash",
                    "Keyingi darsga o‘tmaslik"
            };
            q2.correct = 0;
            addQuestion(q2);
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
        int total = 0;
        int right = 0;
        for (int qid : a.questionIds) {
            Question q = findQuestion(qid);
            if (q == null) continue;
            total++;
            Integer chosen = a.answers.get(q.id);
            if (chosen != null && chosen == q.correct) {
                right++;
            }
        }
        int score = total > 0 ? (int) Math.round((right * 100.0) / total) : 0;
        a.score = score;

        Store.User u = db.users.get(a.user);
        if (u != null) {
            // Faqat FINAL imtihon balli sertifikat uchun saqlanadi
            if ("FINAL".equals(a.type)) {
                if (u.scores == null) u.scores = new HashMap<>();
                if (u.scoreDates == null) u.scoreDates = new HashMap<>();
                u.scores.put(a.course, score);
                u.scoreDates.put(a.course, LocalDate.now().toString());
                if (score >= 85 && a.leaves == 0) {
                    Store.Course c = db.courses.get(a.course);
                    db.addCoinTx(u, 15, "PENDING", "Yakuniy imtihon yuqori natija (" + score + "%): " + (c != null ? c.title : "Kurs"));
                }
            }
        }
    }

    Map<String, Object> view(Store db, Store.User me) {
        boolean staff = !"STUDENT".equals(me.role);
        Attempt act = active(db, me.id);
        Map<String, Object> activeMap = null;
        if (act != null && !staff) {
            long elapsedSec = Math.max(0L, (System.currentTimeMillis() - act.startedAt) / 1000L);
            long leftSec = Math.max(0L, DURATION_SEC - elapsedSec);
            int validCount = 0;
            for (int qid : act.questionIds) {
                if (findQuestion(qid) != null) validCount++;
            }
            var qArr = new Map<?, ?>[validCount];
            int idx = 0;
            for (int qid : act.questionIds) {
                Question q = findQuestion(qid);
                if (q != null) {
                    qArr[idx++] = Json.obj(
                            "id", q.id,
                            "text", q.text,
                            "options", q.options,
                            "chosen", act.answers.get(q.id)
                    );
                }
            }
            activeMap = Json.obj(
                    "id", act.id,
                    "course", act.course,
                    "left", leftSec,
                    "leaves", act.leaves,
                    "questions", qArr
            );
        }

        Set<Integer> doneLessons = (me.completedLessons != null) ? me.completedLessons : Set.of();
        int cCount = 0;
        for (Integer cid : me.courses) {
            if (db.courses.get(cid) != null) cCount++;
        }
        var courseArr = new Map<?, ?>[cCount];
        int cIdx = 0;
        for (Integer cid : me.courses) {
            Store.Course c = db.courses.get(cid);
            if (c == null) continue;
            int qCount = 0;
            for (Question q : questions) {
                if (q.course == cid) qCount++;
            }
            int totalLessons = 0;
            int completedCount = 0;
            for (Store.Lesson l : db.lessons.values()) {
                if (l.courseId == cid) {
                    totalLessons++;
                    if (doneLessons.contains(l.id)) completedCount++;
                }
            }
            boolean lessonsCompleted = totalLessons > 0 && completedCount >= totalLessons;
            boolean taken = false;
            for (Attempt a : attempts) {
                if (a.user == me.id && a.course == cid && a.done) {
                    taken = true;
                    break;
                }
            }
            courseArr[cIdx++] = Json.obj(
                    "course", cid,
                    "count", qCount,
                    "totalLessons", totalLessons,
                    "completedLessons", completedCount,
                    "lessonsCompleted", lessonsCompleted,
                    "taken", taken
            );
        }

        var allQuestions = staff ? new Map<?, ?>[questions.length] : new Map<?, ?>[0];
        if (staff) {
            for (int i = 0; i < questions.length; i++) {
                Question q = questions[i];
                allQuestions[i] = Json.obj(
                        "id", q.id,
                        "course", q.course,
                        "text", q.text,
                        "options", q.options,
                        "correct", q.correct
                );
            }
        }

        var allAttempts = staff ? new Map<?, ?>[attempts.length] : new Map<?, ?>[0];
        if (staff) {
            for (int i = 0; i < attempts.length; i++) {
                Attempt a = attempts[i];
                allAttempts[i] = Json.obj(
                        "id", a.id,
                        "course", a.course,
                        "user", a.user,
                        "done", a.done,
                        "score", a.score,
                        "leaves", a.leaves
                );
            }
        }

        return Json.obj(
                "active", activeMap,
                "courses", courseArr,
                "questions", allQuestions,
                "attempts", allAttempts
        );
    }

    private void start(Store db, Store.User me, int courseId, String type) throws IOException {
        if (!db.courses.containsKey(courseId)) {
            throw new Main.Fail(404, "Kurs topilmadi");
        }
        if (type == null || type.isBlank()) type = "FINAL";
        type = type.toUpperCase();

        // FINAL faqat bir marta topshiriladi
        if ("FINAL".equals(type)) {
            for (Attempt a : attempts) {
                if (a.user == me.id && a.course == courseId && a.done && "FINAL".equals(a.type)) {
                    throw new Main.Fail(400, "Yakuniy imtihon faqat bir marta topshiriladi");
                }
            }
        }

        Attempt existing = active(db, me.id);
        if (existing != null) {
            return;
        }

        int poolLen = 0;
        for (Question q : questions) {
            if (q.course == courseId) poolLen++;
        }
        if (poolLen == 0) {
            throw new Main.Fail(400, "Bu kurs uchun imtihon yo‘q");
        }

        Question[] pool = new Question[poolLen];
        int pIdx = 0;
        for (Question q : questions) {
            if (q.course == courseId) pool[pIdx++] = q;
        }
        Random rnd = new Random();
        for (int i = pool.length - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            Question tmp = pool[i];
            pool[i] = pool[j];
            pool[j] = tmp;
        }

        // Savollar soni type bo‘yicha
        int wanted;
        switch (type) {
            case "LESSON":
            case "MOCK":
                wanted = 10;
                break;
            case "MID":
                wanted = 25;
                break;
            case "FINAL":
            default:
                wanted = 30;
                break;
        }
        int limit = Math.min(pool.length, wanted);

        Attempt a = new Attempt();
        a.id = nextId++;
        a.course = courseId;
        a.user = me.id;
        a.type = type;
        a.startedAt = System.currentTimeMillis();
        a.questionIds = new int[limit];
        for (int i = 0; i < limit; i++) {
            a.questionIds[i] = pool[i].id;
        }
        addAttempt(a);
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
                    q.options = new String[]{o0, o1, o2, o3};
                    q.correct = correct;
                    addQuestion(q);
                    save();
                }
                case "/api/exam/delete" -> {
                    int id = Main.num(f, "id");
                    removeQuestionById(id);
                    save();
                }
                case "/api/exam/reset" -> {
                    int userId = Main.num(f, "user");
                    int courseId = Main.num(f, "course");
                    removeAttempts(userId, courseId);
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
                case "/api/exam/start" -> {
                    String type = f.getOrDefault("type", "FINAL");
                    start(db, me, Main.num(f, "course"), type);
                }
                case "/api/exam/answer" -> {
                    Attempt a = active(db, me.id);
                    if (a == null) throw new Main.Fail(400, "Imtihon yakunlangan");
                    int qId = Main.num(f, "question");
                    int choice = Main.num(f, "choice");
                    if (!hasId(a.questionIds, qId)) {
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