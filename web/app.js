'use strict';
const app = document.querySelector('#app'), nav = document.querySelector('#nav');
let S = null, view = 'home', courseId = null, att = {course: null, date: null};
let E = null, exCourse = null, certCourse = null, chat = [], waiting = false, clock = null, verifyResult = null;

const QUEUE_KEY = 'topschool_offline_queue_v1';
let isOnline = navigator.onLine;
let syncing = false;
let offlineQueue = loadQueue();

let meet = {
  room: 'topschool-room-1',
  joined: false,
  camOn: false,
  micOn: false,
  sharing: false,
  recording: false,
  lastId: 0,
  pollTimer: null,
  pc: null,
  localStream: null,
  screenStream: null,
  remoteStream: null,
  recorder: null,
  chunks: [],
  statusText: 'Xonaga ulanmagan'
};

const esc = v => String(v ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const $ = s => document.querySelector(s);
const teacher = () => S.me.role === 'TEACHER';
const staff = () => S.me.role !== 'STUDENT';
const owner = () => S.me.role === 'OWNER';
const course = id => S.courses.find(c => c.id === id);
const students = () => S.users.filter(u => u.role === 'STUDENT');

function loadQueue() {
  try {
    const raw = localStorage.getItem(QUEUE_KEY);
    const arr = raw ? JSON.parse(raw) : [];
    return Array.isArray(arr) ? arr : [];
  } catch (_) {
    return [];
  }
}

function saveQueue() {
  try {
    localStorage.setItem(QUEUE_KEY, JSON.stringify(offlineQueue));
  } catch (_) {}
}

function enqueueAction(url, data, label) {
  offlineQueue.push({
    id: Date.now() + '_' + Math.random().toString(36).slice(2, 7),
    url,
    data,
    label: label || url,
    createdAt: new Date().toLocaleTimeString()
  });
  saveQueue();
  render();
  toast('🟠 Offline navbatga saqlandi');
}

async function flushQueue() {
  if (syncing || !navigator.onLine || !offlineQueue.length || !S) return;
  syncing = true;
  let sent = 0;
  const remaining = [];
  for (const item of offlineQueue) {
    try {
      const r = await fetch(item.url, {
        method: 'POST',
        headers: {'X-App': '1'},
        body: new URLSearchParams(item.data || {})
      });
      if (r.ok) sent++;
      else remaining.push(item);
    } catch (_) {
      remaining.push(item);
      break;
    }
  }
  offlineQueue = remaining;
  saveQueue();
  syncing = false;
  if (sent > 0) {
    await refresh();
    toast(`🔄 ${sent} ta offline amal sinxronlandi ✓`);
  } else {
    render();
  }
}

function getAttStatus(cId, dateStr, uId) {
  const raw = S.attendance?.[cId + '|' + dateStr + '|' + uId];
  if (!raw) return null;
  const v = String(raw).toUpperCase();
  if (v === 'PRESENT' || v === 'TRUE' || v === '1' || v === 'BOR' || v === 'K') return 'PRESENT';
  if (v === 'EXCUSED' || v === 'SABABLI' || v === 'S' || v === '2') return 'EXCUSED';
  if (v === 'ABSENT' || v === 'FALSE' || v === '0' || v === 'NB' || v === 'YOQ' || v === 'YO‘Q') return 'ABSENT';
  return null;
}

function getAllAttendanceRows() {
  const rows = [];
  for (const [key, val] of Object.entries(S.attendance || {})) {
    const parts = key.split('|');
    if (parts.length !== 3) continue;
    const cId = +parts[0], dStr = parts[1], uId = +parts[2];
    const st = getAttStatus(cId, dStr, uId);
    if (!st) continue;
    rows.push({course: cId, date: dStr, user: uId, status: st});
  }
  return rows;
}

function studentCourseStats(cId, uId) {
  const list = getAllAttendanceRows().filter(r => r.course === cId && r.user === uId);
  const present = list.filter(r => r.status === 'PRESENT').length;
  const excused = list.filter(r => r.status === 'EXCUSED').length;
  const absent = list.filter(r => r.status === 'ABSENT').length;
  const total = list.length;
  const pct = total > 0 ? Math.round((present / total) * 100) : null;
  const nbPct = total > 0 ? Math.round((absent / total) * 100) : 0;
  return {total, present, excused, absent, pct, nbPct, warning: nbPct >= 25};
}

function isLessonUnlocked(cId, index, list) {
  if (staff()) return true;
  if (index === 0) return true;
  const prev = list[index - 1];
  return !prev || !!prev.completed;
}

function toast(msg) {
  const t = $('#toast'); t.textContent = msg; t.style.display = 'block';
  clearTimeout(t.timer); t.timer = setTimeout(() => t.style.display = 'none', 2800);
}

async function api(url, data) {
  const opt = data ? {method: 'POST', headers: {'X-App': '1'}, body: new URLSearchParams(data)} : {};
  const r = await fetch(url, opt), j = await r.json();
  if (!r.ok) { if (r.status === 401 && url === '/api/state') S = null; else toast(j.error); throw new Error(j.error); }
  return j;
}

async function refresh() {
  try {
    S = await api('/api/state');
    E = await api('/api/exam');
    isOnline = true;
    if (offlineQueue.length && !syncing) flushQueue();
  } catch (e) {
    if (!navigator.onLine) isOnline = false;
    if (!S) S = null;
  }
  render();
}

async function act(url, data, msg = 'Saqlandi ✓', queueLabel = '') {
  const queueable = ['/api/lesson/complete', '/api/assignment/submit', '/api/attendance'].includes(url);
  if (!navigator.onLine && queueable) {
    enqueueAction(url, data, queueLabel || msg);
    return;
  }
  try {
    await api(url, data);
    await refresh();
    toast(msg);
  } catch (err) {
    if (!navigator.onLine && queueable) enqueueAction(url, data, queueLabel || msg);
  }
}

function go(v, id = null) { view = v; courseId = id; render(); scrollTo(0, 0); }

function syncMeetVideos() {
  const loc = $('#meetLocal');
  const rem = $('#meetRemote');
  if (loc) {
    const activeStream = meet.screenStream || meet.localStream || null;
    if (loc.srcObject !== activeStream) loc.srcObject = activeStream;
  }
  if (rem && meet.remoteStream && rem.srcObject !== meet.remoteStream) {
    rem.srcObject = meet.remoteStream;
  }
}

async function sendSignal(type, payload = '') {
  if (!meet.room) return;
  await api('/api/meet/signal', {room: meet.room, type, payload});
}

function ensurePeerConnection() {
  if (meet.pc) return meet.pc;
  const pc = new RTCPeerConnection({iceServers: [{urls: 'stun:stun.l.google.com:19302'}]});
  meet.remoteStream = new MediaStream();
  pc.ontrack = e => {
    e.streams[0]?.getTracks().forEach(t => {
      if (!meet.remoteStream.getTracks().some(rt => rt.id === t.id)) meet.remoteStream.addTrack(t);
    });
    syncMeetVideos();
  };
  pc.onicecandidate = e => {
    if (e.candidate && meet.joined) sendSignal('ice', JSON.stringify(e.candidate)).catch(() => {});
  };
  if (meet.localStream) meet.localStream.getTracks().forEach(t => pc.addTrack(t, meet.localStream));
  if (meet.screenStream) meet.screenStream.getTracks().forEach(t => pc.addTrack(t, meet.screenStream));
  meet.pc = pc;
  return pc;
}

async function createAndSendOffer() {
  const pc = ensurePeerConnection();
  const offer = await pc.createOffer();
  await pc.setLocalDescription(offer);
  await sendSignal('offer', JSON.stringify(pc.localDescription));
}

async function handleMeetSignal(msg) {
  if (msg.type === 'join') {
    meet.statusText = `${msg.fromName} xonaga kirdi`;
    if (view === 'meet' && $('#meetStatus')) $('#meetStatus').textContent = meet.statusText;
    await createAndSendOffer();
    return;
  }
  if (msg.type === 'leave') {
    meet.statusText = `${msg.fromName} xonadan chiqdi`;
    if (view === 'meet' && $('#meetStatus')) $('#meetStatus').textContent = meet.statusText;
    return;
  }
  if (!msg.payload) return;
  const pc = ensurePeerConnection();
  const data = JSON.parse(msg.payload);
  if (msg.type === 'offer') {
    await pc.setRemoteDescription(new RTCSessionDescription(data));
    const answer = await pc.createAnswer();
    await pc.setLocalDescription(answer);
    await sendSignal('answer', JSON.stringify(pc.localDescription));
  } else if (msg.type === 'answer') {
    if (pc.signalingState !== 'stable') await pc.setRemoteDescription(new RTCSessionDescription(data));
  } else if (msg.type === 'ice') {
    try { await pc.addIceCandidate(new RTCIceCandidate(data)); } catch (_) {}
  }
}

function startMeetPolling() {
  stopMeetPolling();
  meet.pollTimer = setInterval(async () => {
    if (!meet.joined || !S) return;
    try {
      const res = await api(`/api/meet/poll?room=${encodeURIComponent(meet.room)}&after=${meet.lastId}`);
      meet.lastId = res.lastId ?? meet.lastId;
      for (const m of (res.messages || [])) await handleMeetSignal(m);
    } catch (_) {}
  }, 1200);
}

function stopMeetPolling() {
  if (meet.pollTimer) { clearInterval(meet.pollTimer); meet.pollTimer = null; }
}

async function joinMeetRoom(roomInput) {
  const clean = String(roomInput || '').trim().toLowerCase().replace(/[^a-z0-9_-]/g, '') || 'topschool-room-1';
  meet.room = clean; meet.joined = true; meet.lastId = 0; meet.statusText = `Ulangan: ${clean}`;
  ensurePeerConnection(); startMeetPolling(); await sendSignal('join', clean);
  render(); syncMeetVideos(); toast('Xonaga ulandingiz: ' + clean);
}

async function leaveMeetRoom() {
  stopMeetPolling();
  if (meet.recording) stopMeetRecording();
  if (meet.joined) { try { await sendSignal('leave', meet.room); } catch (_) {} }
  if (meet.screenStream) { meet.screenStream.getTracks().forEach(t => t.stop()); meet.screenStream = null; }
  if (meet.localStream) { meet.localStream.getTracks().forEach(t => t.stop()); meet.localStream = null; }
  if (meet.pc) { meet.pc.close(); meet.pc = null; }
  meet.remoteStream = null; meet.joined = false; meet.camOn = false; meet.micOn = false; meet.sharing = false;
  meet.statusText = 'Xonadan chiqildi'; render();
}

async function toggleCamMic() {
  if (!meet.joined) await joinMeetRoom(meet.room);
  if (meet.camOn || meet.micOn) {
    if (meet.localStream) { meet.localStream.getTracks().forEach(t => t.stop()); meet.localStream = null; }
    meet.camOn = false; meet.micOn = false; syncMeetVideos(); render(); syncMeetVideos(); return;
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({video: true, audio: true});
    meet.localStream = stream; meet.camOn = true; meet.micOn = true;
    const pc = ensurePeerConnection();
    stream.getTracks().forEach(t => pc.addTrack(t, stream));
    await createAndSendOffer(); render(); syncMeetVideos();
  } catch (err) { toast('Kamera/mikrofon ruxsati berilmadi: ' + err.message); }
}

async function toggleScreenShare() {
  if (!meet.joined) await joinMeetRoom(meet.room);
  if (meet.sharing && meet.screenStream) {
    meet.screenStream.getTracks().forEach(t => t.stop()); meet.screenStream = null; meet.sharing = false;
    syncMeetVideos(); render(); syncMeetVideos(); return;
  }
  try {
    const displayStream = await navigator.mediaDevices.getDisplayMedia({video: true, audio: true});
    meet.screenStream = displayStream; meet.sharing = true;
    const pc = ensurePeerConnection();
    displayStream.getTracks().forEach(t => {
      pc.addTrack(t, displayStream);
      t.onended = () => { if (meet.sharing) toggleScreenShare(); };
    });
    await createAndSendOffer(); render(); syncMeetVideos(); toast('Ekran ulashildi ✓');
  } catch (err) { toast('Ekran ulashish bekor qilindi yoki ruxsat berilmadi'); }
}

function startMeetRecording() {
  const targetStream = meet.remoteStream?.getTracks().length ? meet.remoteStream : (meet.screenStream || meet.localStream);
  if (!targetStream || !targetStream.getTracks().length) return toast('Avval kamera, ekran yoki oqimni yoqing');
  try {
    meet.chunks = [];
    const rec = new MediaRecorder(targetStream, {mimeType: 'video/webm'});
    rec.ondataavailable = e => { if (e.data && e.data.size > 0) meet.chunks.push(e.data); };
    rec.onstop = () => {
      const blob = new Blob(meet.chunks, {type: 'video/webm'});
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url; a.download = `topschool-${meet.room}-${Date.now()}.webm`; a.click();
      setTimeout(() => URL.revokeObjectURL(url), 5000);
      toast('Zapis saqlandi (.webm) ✓');
    };
    rec.start(1000); meet.recorder = rec; meet.recording = true; render(); syncMeetVideos(); toast('⏺ Zapis boshlandi');
  } catch (err) { toast('Zapisni boshlab bo‘lmadi: ' + err.message); }
}

function stopMeetRecording() {
  if (meet.recorder && meet.recording) meet.recorder.stop();
  meet.recorder = null; meet.recording = false; render(); syncMeetVideos();
}

function syncStatusBar() {
  if (!S) return '';
  const netBadge = isOnline ? `<small style="color:#16a34a">🟢 Online</small>` : `<small style="color:#d97706">🟠 Offline</small>`;
  const qBadge = offlineQueue.length ? `<button type="button" class="ghost" data-a="sync">🔄 Sinxronlash (${offlineQueue.length})</button>` : '';
  const coinBadge = !staff()
      ? `<small>🪙 Tasdiqlangan: <b>${S.me.verifiedCoins ?? 0}</b> · Kutilmoqda: <b>${S.me.pendingCoins ?? 0}</b> · 🔥 Streak: <b>${S.me.streakDays ?? 0}k</b></small>`
      : '';
  return `<div class="card row" style="padding:10px 14px;margin-bottom:12px;gap:8px;flex-wrap:wrap">
    <div>${netBadge} · ${coinBadge || '<small class="muted">2-yo‘l: ixtiyoriy yutuq yoki qattiq nazorat</small>'}</div>
    <div class="tools" style="margin:0">${qBadge}</div>
  </div>`;
}

function individualCard() {
  if (staff()) return '';
  const myCourses = S.courses.filter(c => c.mine);
  if (!myCourses.length) {
    return `<div class="card"><b>🎯 Individual o‘quv rejasi</b><p class="muted" style="margin-top:6px">Sizga hali kurs biriktirilmagan. Administratorga murojaat qiling.</p></div>`;
  }
  const items = myCourses.map(c => {
    const total = c.totalLessons ?? 0;
    const done = c.completedLessons ?? 0;
    const st = studentCourseStats(c.id, S.me.id);
    const sc = S.me.scores?.[c.id];
    let actionHint = '';
    if (total > 0 && done < total) actionHint = `Darslarni ketma-ket tugatib boring (${done}/${total})`;
    else if (sc === undefined || sc === null) actionHint = `Barcha darslar tugagan — «Imtihon» bo‘limida test topshiring`;
    else if (sc >= S.pass) actionHint = `✅ Sertifikatga tayyor (${sc}/100)`;
    else actionHint = `Ball ${sc}/100 (o‘tish: ${S.pass}) — qayta tayyorlaning`;
    return `<div style="border-top:1px solid var(--line);padding-top:8px;margin-top:8px">
      <div class="row"><b>${esc(c.icon || '📚')} ${esc(c.title)}</b><small>${done}/${total} dars</small></div>
      <small class="muted">${esc(actionHint)}</small>
      ${st.warning ? `<br><small style="color:#e11d48">⚠️ Diqqat: bu yo‘nalishda NB ulushi ${st.nbPct}% — ota-onaga ogohlantirish yuboriladi</small>` : ''}
    </div>`;
  }).join('');

  const personalRoom = `ind-u${S.me.id}`;
  return `<div class="card">
    <div class="row"><b>🎯 2-yo‘l nazorat va tavsiya</b>
      <button type="button" class="ghost" data-open-room="${personalRoom}">🎥 Yakka Meet</button>
    </div>
    ${items}
  </div>`;
}

function player(file) {
  const ios = /iPad|iPhone|iPod/.test(navigator.userAgent);
  return `<div class="player"><video src="/media/${esc(file)}#t=0.1" controls playsinline preload="metadata"></video>
  <div class="tools"><button class="ghost" data-a="size">⤢ Katta / kichik</button><button class="ghost" data-a="full">⛶ To‘liq ekran</button>
  ${ios ? '<small>Ovoz: telefon tugmalari bilan</small>' : '🔊<input type="range" min="0" max="1" step="0.05" value="1" aria-label="Ovoz">'}</div></div>`;
}
function head() {
  const role = {OWNER: 'Owner', ADMIN: 'Administrator', TEACHER: 'O‘qituvchi', STUDENT: 'Student'}[S.me.role] || S.me.role;
  return `<header><img src="/logo.jpg" alt="logo"><div><b>TOP SCHOOL ACADEMY</b><small>${esc(S.me.name)} · ${role}</small></div></header>`;
}
function uploadForm(kind, label, accept, extraHtml = '') {
  return `<form class="card upload" data-kind="${kind}"><b>${label}</b><br><br>${extraHtml}<input type="file" name="file" accept="${accept}" required>
  <button class="wide">Yuklash</button><progress max="1" value="0" hidden></progress></form>`;
}
function courseChecks(selected = []) {
  return `<div class="checks">${S.courses.map(c => `<label><input type="checkbox" name="c" value="${c.id}" ${selected.includes(c.id) ? 'checked' : ''}>${esc(c.title)}</label>`).join('')}</div>`;
}
function dashboardCard() {
  if (!staff() || !S.stats) return '';
  const st = S.stats;
  return `<div class="card">
    <b>📊 Dashboard analitikasi</b><br><br>
    <div class="grid">
      <div class="card"><small class="muted">Jami talabalar</small><br><b>${st.totalStudents ?? 0}</b></div>
      <div class="card"><small class="muted">Yo‘nalishlar</small><br><b>${st.totalCourses ?? S.courses.length}</b></div>
      <div class="card"><small class="muted">O‘rtacha davomat</small><br><b>${st.avgAttendancePct !== null && st.avgAttendancePct !== undefined ? st.avgAttendancePct + '%' : '—'}</b></div>
      <div class="card"><small class="muted">NB xavfi (25%+)</small><br><b style="color:${(st.nbRiskCount ?? 0) > 0 ? '#e11d48' : 'inherit'}">${st.nbRiskCount ?? 0}</b></div>
      <div class="card"><small class="muted">O‘rtacha ball</small><br><b>${st.avgScore !== null && st.avgScore !== undefined ? st.avgScore : '—'}</b></div>
      <div class="card"><small class="muted">Sertifikat tayyor</small><br><b>${st.certEligibleCount ?? 0}</b></div>
    </div>
  </div>`;
}

function examPage() {
  const a = E.active;
  return `<div class="exam"><div class="watermark">${(esc(S.me.name) + ' · ').repeat(60)}</div>
  <div class="card row timer"><b>${esc(course(a.course).title)}: imtihon</b><b id="timer"></b></div>
  <p class="muted">Oynadan chiqmang: birinchi marta ogohlantirish, ikkinchisida imtihon yakunlanadi.</p><br>
  ${a.questions.map((q, i) => `<div class="card"><b>${i + 1}. ${esc(q.text)}</b><div class="checks">${q.options.map((o, k) =>
      `<label><input type="radio" name="q${q.id}" data-q="${q.id}" value="${k}" ${q.chosen === k ? 'checked' : ''}> ${esc(o)}</label>`).join('')}</div></div>`).join('')}
  <button class="wide" data-a="finish">Imtihonni yakunlash</button></div>`;
}
function startClock() {
  clearInterval(clock);
  if (!E?.active) return;
  const end = Date.now() + E.active.left * 1000;
  const tick = () => {
    const s = Math.max(0, Math.round((end - Date.now()) / 1000));
    if ($('#timer')) $('#timer').textContent = Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
    if (s === 0) { clearInterval(clock); setTimeout(refresh, 1500); }
  };
  tick(); clock = setInterval(tick, 1000);
}
function drawChat() {
  if (view === 'ai') { app.innerHTML = head() + syncStatusBar() + screens.ai(); scrollTo(0, document.body.scrollHeight); }
}

const screens = {
  meet() {
    return `<h1>🎥 Individual Meet Xona</h1>
    <p class="muted" id="meetStatus">${esc(meet.statusText)} · Ikki tomonlama ekran ulashish va zapis (.webm)</p><br>
    <div class="card">
      <div class="tools" style="flex-wrap:wrap">
        <input id="meetRoomInput" value="${esc(meet.room)}" placeholder="Xona kodi (masalan: student-1)" style="margin:0;flex:1;min-width:180px">
        ${!meet.joined ? `<button type="button" data-meet="join">Xonaga kirish</button>` : `<button type="button" class="ghost" data-meet="leave">Chiqish</button>`}
      </div>
      <div class="tools" style="margin-top:12px;flex-wrap:wrap">
        <button type="button" class="ghost ${meet.camOn ? 'on' : ''}" data-meet="cam">${meet.camOn ? '📷 Kamera/Mikrofon ON' : '📷 Kamera/Mikrofon'}</button>
        <button type="button" class="ghost ${meet.sharing ? 'on' : ''}" data-meet="share">${meet.sharing ? '🖥 Ekran ulashilmoqda' : '🖥 Ekranimni ko‘rsat'}</button>
        ${!meet.recording ? `<button type="button" class="ghost" data-meet="rec-start">⏺ Zapis boshlash</button>` : `<button type="button" class="ghost off" data-meet="rec-stop">⏹ Zapisni saqlash</button>`}
      </div>
    </div>
    <div class="grid">
      <div class="card"><b>Sizning ekran / kamerangiz</b><br><br><video id="meetLocal" autoplay playsinline muted style="width:100%;border-radius:10px;background:#090d16;max-height:320px"></video></div>
      <div class="card"><b>Suhbatdosh (o‘quvchi / ustoz)</b><br><br><video id="meetRemote" autoplay playsinline style="width:100%;border-radius:10px;background:#090d16;max-height:320px"></video></div>
    </div>`;
  },
  ai() {
    return `<h1>🤖 AI yordamchi</h1><p class="muted">Darsda tushunmaganingizni so‘rang. Muhim joylarini ustoz bilan tekshiring.</p><br>
    ${chat.map(m => `<div class="card mine"><b>${esc(m.q)}</b></div><div class="card" style="white-space:pre-wrap">${esc(m.a ?? 'Javob yozilmoqda…')}</div>`).join('')}
    <form id="ask"><textarea name="message" rows="3" maxlength="2000" placeholder="Savolingiz" required></textarea><button class="wide" ${waiting ? 'disabled' : ''}>So‘rash</button></form>`;
  },
  exam() {
    if (!staff()) {
      return '<h1>Imtihon</h1>' + (E.courses.map(c => {
        const cr = course(c.course);
        const ready = c.lessonsCompleted !== false;
        return `<div class="card"><b>${esc(cr.title)}</b>
          <p class="muted">${c.count} ta savol · Darslar: ${cr.completedLessons ?? 0}/${cr.totalLessons ?? 0}</p>
          ${c.taken ? '<p>✅ Topshirilgan. Natija “Sertifikat” bo‘limida.</p>'
            : !c.count ? '<p class="muted">Imtihon hali tayyor emas.</p>'
                : !ready ? `<p class="muted">🔒 Avval barcha darslarni (${cr.completedLessons ?? 0}/${cr.totalLessons ?? 0}) tugating.</p>`
                    : `<button class="wide" data-start="${c.course}">Boshlash</button>`}</div>`;
      }).join('') || '<div class="card muted">Kursga yozilmagansiz.</div>');
    }
    exCourse ??= S.courses[0].id;
    const list = E.questions.filter(q => q.course === exCourse);
    const tries = E.attempts.filter(a => a.course === exCourse);
    return `<h1>Imtihon savollari</h1><select id="exCourse">${S.courses.map(c => `<option value="${c.id}" ${c.id === exCourse ? 'selected' : ''}>${esc(c.title)}</option>`).join('')}</select>
    <form class="card" data-api="/api/exam/question"><input type="hidden" name="course" value="${exCourse}">
      <textarea name="text" rows="2" placeholder="Savol" required></textarea>
      ${[0, 1, 2, 3].map(i => `<input name="o${i}" placeholder="${'ABCD'[i]} variant" required>`).join('')}
      <select name="correct">${[0, 1, 2, 3].map(i => `<option value="${i}">To‘g‘ri javob: ${'ABCD'[i]}</option>`).join('')}</select>
      <button class="wide">Savol qo‘shish</button></form>
    ${list.map((q, i) => `<div class="card"><b>${i + 1}. ${esc(q.text)}</b><p class="muted">${q.options.map((o, k) => (k === q.correct ? '✅ ' : '▫️ ') + esc(o)).join('<br>')}</p>
      <button class="ghost" data-del-q="${q.id}">🗑 O‘chirish</button></div>`).join('')}
    ${tries.length ? '<h2>Topshirganlar</h2>' : ''}${tries.map(a => `<div class="card row"><span>${esc(S.users.find(u => u.id === a.user)?.name ?? 'O‘chirilgan')}<br>
      <small>${a.done ? 'Yakunlangan' : 'Davom etmoqda'} · oynadan chiqish: ${a.leaves}</small></span>
      <button class="ghost" data-reset="${a.user}">Qayta ruxsat</button></div>`).join('')}`;
  },
  home() {
    return `${dashboardCard()}${individualCard()}
    ${S.homeVideo ? player(S.homeVideo) : `<div class="card muted">🎬 Bosh ekran videosi hali yuklanmagan.${owner() ? ' Pastdan yuklang.' : ''}</div>`}
    ${owner() ? '<br>' + uploadForm('home', 'Bosh ekran videosini yuklash', 'video/*') : ''}
    <h2>O‘quv yo‘nalishlari</h2><div class="grid">${S.courses.map(c =>
        `<button class="card course ${c.mine ? '' : 'locked'}" data-course="${c.id}"><i>${c.mine ? c.icon : '🔒'}</i><b>${esc(c.title)}</b><br>
      <small>${c.mine ? `${c.completedLessons ?? 0}/${c.totalLessons ?? S.lessons.filter(l => l.course === c.id).length} dars` : 'Yozilmagansiz'}</small></button>`).join('')}</div>
    ${owner() ? `<h2>Yangi kurs</h2><form class="card" data-api="/api/course/add"><input name="title" placeholder="Kurs nomi" required><input name="code" placeholder="Sertifikat kodi (masalan: FIN, SMM)"><button class="wide">Qo‘shish</button></form>` : ''}`;
  },
  course() {
    const c = course(courseId), list = S.lessons.filter(l => l.course === courseId);
    const courseTasks = (S.assignments || []).filter(a => a.course === courseId);
    const doneCount = list.filter(l => l.completed).length;

    return `<button class="ghost" data-go="home">← Orqaga</button><h2>${c.icon} ${esc(c.title)}</h2>
    ${!staff() && list.length ? `<div class="card"><div class="row"><b>Darslar ketma-ketligi</b><span>${doneCount} / ${list.length}</span></div><br><progress max="${list.length}" value="${doneCount}"></progress>
      <p class="muted" style="margin-top:8px">${doneCount >= list.length ? '✅ Barcha darslar tugatilgan! «Imtihon» bo‘limida yakuniy testni topshiring.' : '🔒 Keyingi darslar avvalgi dars tugatilgach ketma-ket ochiladi.'}</p></div>` : ''}
    ${staff() ? `<details class="card"><summary>➕ Yangi darslik joylash</summary><form class="upload" data-kind="lesson">
      <input name="title" placeholder="Dars mavzusi" required><textarea name="text" rows="4" maxlength="1500" placeholder="Qisqacha tushuncha"></textarea>
      <input type="file" name="file" accept="video/*" required><button class="wide">Joylash</button><progress max="1" value="0" hidden></progress></form></details>` : ''}
    ${list.map((l, i) => {
      const unlocked = isLessonUnlocked(courseId, i, list);
      if (!unlocked) {
        return `<div class="card locked"><b>🔒 ${i + 1}. ${esc(l.title)}</b><p class="muted" style="margin-top:6px">Avval ${i}-darsni tugating — tizim ketma-ket qulfni ochadi.</p></div>`;
      }
      return `<div class="card">${player(l.video)}<h2>${i + 1}. ${esc(l.title)}</h2>
      <p class="muted" style="white-space:pre-wrap">${esc(l.text)}</p>
      <div class="tools" style="margin-top:12px">
        ${!staff() ? (l.completed ? '<button class="ghost on" disabled>✓ Tugatilgan</button>' : `<button class="ghost" data-complete-lesson="${l.id}">✓ Darsni tugatdim</button>`) : ''}
        ${staff() ? `<button class="ghost" data-del-lesson="${l.id}">🗑 O‘chirish</button>` : ''}
      </div></div>`;
    }).join('') || '<div class="card muted">Hozircha darslar yo‘q.</div>'}

    <h2>📌 Amaliy vazifalar</h2>
    ${staff() ? `<form class="card" data-api="/api/assignment/add">
      <b>Yangi amaliy vazifa qo‘shish</b><br><br>
      <input type="hidden" name="course" value="${courseId}">
      <input name="title" placeholder="Vazifa nomi" required>
      <textarea name="description" rows="3" placeholder="Vazifa sharti va talablari" required></textarea>
      <input type="date" name="dueDate">
      <input type="number" name="earlyBonusCoins" min="0" max="50" value="10" placeholder="Vaqtida oldin topshirish Coin bonusi">
      <button class="wide">Vazifa yaratish</button>
    </form>` : ''}
    ${courseTasks.map(a => {
      const mySub = (S.submissions || []).find(sub => sub.assignment === a.id && sub.student === S.me.id);
      const taskSubs = (S.submissions || []).filter(sub => sub.assignment === a.id);
      return `<div class="card">
        <div class="row"><b>${esc(a.title)}</b><small class="muted">${a.dueDate ? 'Muddat: ' + esc(a.dueDate) : ''} · 🪙 +${a.earlyBonusCoins ?? 10} bonus</small></div>
        <p class="muted" style="white-space:pre-wrap;margin-top:8px">${esc(a.description)}</p>
        ${staff() ? `<button class="ghost" data-del-task="${a.id}" style="margin-top:8px">🗑 Vazifani o‘chirish</button>` : ''}
        ${!staff() ? `<form data-api="/api/assignment/submit" style="margin-top:12px">
          <input type="hidden" name="assignment" value="${a.id}">
          <textarea name="answer" rows="2" placeholder="Javobingiz yoki bajarilgan ish izohi" required>${esc(mySub?.answer ?? '')}</textarea>
          <input name="link" placeholder="Havola (ixtiyoriy)" value="${esc(mySub?.link ?? '')}">
          <button class="ghost">${mySub ? 'Javobni yangilash' : 'Vazifani topshirish'}</button>
          ${mySub?.grade !== null && mySub?.grade !== undefined ? `<p style="margin-top:8px"><b>Baho: ${mySub.grade}/100</b> ${mySub.feedback ? '· ' + esc(mySub.feedback) : ''}</p>` : (mySub ? '<p class="muted" style="margin-top:8px">⏳ Tekshirilmoqda</p>' : '')}
        </form>` : ''}
        ${staff() && taskSubs.length ? `<div style="border-top:1px solid var(--line);margin-top:12px;padding-top:10px">
          <b>Topshirilgan ishlar (${taskSubs.length})</b>
          ${taskSubs.map(sub => {
        const stUser = S.users.find(u => u.id === sub.student);
        return `<form class="card" data-api="/api/assignment/review" style="margin-top:8px">
              <b>${esc(stUser?.name ?? 'Student')}</b> <small class="muted">(${esc(sub.updatedAt ?? '')})</small>
              <p style="margin:6px 0">${esc(sub.answer)}</p>
              ${sub.link ? `<p><a href="${esc(sub.link)}" target="_blank" rel="noopener">${esc(sub.link)}</a></p>` : ''}
              <input type="hidden" name="assignment" value="${a.id}">
              <input type="hidden" name="student" value="${sub.student}">
              <div class="tools">
                <input type="number" name="grade" min="0" max="100" placeholder="Baho (0-100)" value="${sub.grade ?? ''}" required style="margin:0">
                <input name="feedback" placeholder="Izoh" value="${esc(sub.feedback ?? '')}" style="margin:0">
                <button class="ghost">Baholash</button>
              </div>
            </form>`;
      }).join('')}
        </div>` : ''}
      </div>`;
    }).join('') || '<div class="card muted">Bu yo‘nalishda hali vazifalar yo‘q.</div>'}`;
  },
  coins() {
    const rate = S.coinRateUzs ?? 1000;
    const maxDisc = S.maxDiscountPct ?? 25;
    const txs = (S.coinTxs || []).filter(t => staff() || t.userId === S.me.id);
    const news = Object.values(S.newsItems || {});
    const alerts = (S.parentAlerts || []).filter(pa => staff() || pa.studentId === S.me.id);

    return `<h1>🪙 Coin iqtisodiyoti va Ota-ona nazorati</h1>
    <p class="muted">1 tasdiqlangan Coin = <b>${rate} so‘m</b> ekvivalenti · Maksimal kurs chegirmasi: <b>${maxDisc}%</b>. Coin faqat haqiqiy natija, muddatidan oldin topshiriq va tasdiqlangan yangilik uchun beriladi.</p><br>

    ${!staff() ? `<div class="card">
      <b>💼 Sizning Coin hamyoningiz</b><br><br>
      <div class="grid">
        <div class="card"><small class="muted">Kutilayotgan (Pending)</small><br><b>${S.me.pendingCoins ?? 0}</b></div>
        <div class="card"><small class="muted">Tasdiqlangan (Verified)</small><br><b style="color:#16a34a">${S.me.verifiedCoins ?? 0}</b></div>
        <div class="card"><small class="muted">Taxminiy qiymat</small><br><b>${((S.me.verifiedCoins ?? 0) * rate).toLocaleString()} so‘m</b></div>
      </div>
      <form data-api="/api/coin/redeem" style="margin-top:12px">
        <div class="tools">
          <input type="number" name="amount" min="20" placeholder="Coin miqdori (kamida 20)" required style="margin:0">
          <select name="purpose" style="margin:0"><option value="DISCOUNT">Kurs to‘loviga chegirma</option><option value="PAYOUT">Pul mukofotiga so‘rov</option></select>
          <button class="ghost">Almashtirishga so‘rov</button>
        </div>
      </form>
    </div>` : ''}

    ${staff() ? `<div class="card">
      <b>⚖️ Coin tasdiqlash / Jarima qo‘llash</b>
      <form data-api="/api/coin/verify" style="margin-top:10px">
        <div class="tools" style="flex-wrap:wrap">
          <select name="user" style="margin:0">${students().map(u => `<option value="${u.id}">${esc(u.name)} (Pending: ${u.pendingCoins ?? 0})</option>`).join('')}</select>
          <input type="number" name="amount" min="1" placeholder="Tasdiqlash Coin" required style="margin:0">
          <input name="reason" placeholder="Sabab (masalan: modul yakunlandi)" style="margin:0">
          <button class="ghost">Tasdiqlash (VERIFIED)</button>
        </div>
      </form>
      <form data-api="/api/coin/penalty" style="margin-top:10px">
        <div class="tools" style="flex-wrap:wrap">
          <select name="user" style="margin:0">${students().map(u => `<option value="${u.id}">${esc(u.name)} (Verified: ${u.verifiedCoins ?? 0})</option>`).join('')}</select>
          <input type="number" name="amount" min="1" placeholder="Jarima Coin" required style="margin:0">
          <input name="reason" placeholder="Intizom buzilishi sababi" required style="margin:0">
          <button class="ghost off">Jarima yechish</button>
        </div>
      </form>
      ${owner() ? `<form data-api="/api/coin/settings" style="margin-top:12px;border-top:1px solid var(--line);padding-top:10px">
        <b>Owner iqtisodiy sozlamalari</b>
        <div class="tools" style="margin-top:8px">
          <input type="number" name="coinRateUzs" min="100" value="${rate}" placeholder="1 Coin = so‘m" required style="margin:0">
          <input type="number" name="maxDiscountPct" min="5" max="80" value="${maxDisc}" placeholder="Max chegirma %" required style="margin:0">
          <button class="ghost">Saqlash</button>
        </div>
      </form>` : ''}
    </div>` : ''}

    <h2>📰 Foydali yangilik / maqola yaratish (Moderatsiya)</h2>
    <form class="card" data-api="/api/news/add">
      <input name="title" placeholder="Yangilik yoki foydali qo‘llanma sarlavhasi" required>
      <textarea name="body" rows="3" placeholder="Foydali ma’lumot, tahlil yoki konspekt (nusxa ko‘chirilmagan bo‘lsin)" required></textarea>
      <button class="wide">Moderatsiyaga yuborish</button>
    </form>
    ${news.map(n => `<div class="card">
      <div class="row"><b>${esc(n.title)}</b><small>${esc(n.status)} · 🪙 +${n.rewardCoins}</small></div>
      <small class="muted">Muallif: ${esc(n.authorName)} · ${esc(n.createdAt)}</small>
      <p style="margin-top:6px;white-space:pre-wrap">${esc(n.body)}</p>
      ${staff() && n.status === 'PENDING_REVIEW' ? `<form class="tools" data-api="/api/news/review" style="margin-top:8px">
        <input type="hidden" name="id" value="${n.id}">
        <select name="decision" style="margin:0"><option value="APPROVE">Tasdiqlash</option><option value="REJECT">Rad etish</option></select>
        <input type="number" name="coins" min="0" max="50" value="10" placeholder="Coin" style="margin:0">
        <button class="ghost">Qaror</button>
      </form>` : ''}
    </div>`).join('')}

    <h2>📲 Ota-onaga yuborilgan ogohlantirishlar</h2>
    ${alerts.slice(0, 15).map(pa => `<div class="card row">
      <div><b>${esc(pa.parentName || 'Ota-ona')}</b> <small class="muted">(${esc(pa.parentPhone || 'raqam kiritilmagan')} · ${esc(pa.createdAt)})</small><br><small>${esc(pa.message)}</small></div>
      ${staff() && !pa.sent ? `<button type="button" class="ghost" data-mark-alert="${pa.id}">✓ Yuborildi</button>` : `<small>${pa.sent ? '✅ Yuborilgan' : '⏳ Navbatda'}</small>`}
    </div>`).join('') || '<div class="card muted">Hozircha ogohlantirishlar yo‘q.</div>'}

    <h2>📜 Coin tranzaksiyalar tarixi</h2>
    ${txs.slice(0, 25).map(t => `<div class="card row">
      <div><b>${t.status === 'SPENT' || t.status === 'PENALTY' ? '-' : '+'}${esc(t.amount)} Coin</b> · <small>${esc(t.reason)}</small><br><small class="muted">${esc(t.createdAt)}</small></div>
      <small><b>${esc(t.status)}</b></small>
    </div>`).join('') || '<div class="card muted">Hali tranzaksiyalar yo‘q.</div>'}`;
  },
  vacancies() {
    const list = Object.values(S.vacancies || {});
    const apps = S.vacancyApps || [];
    return `<h1>💼 Vakansiyalar va Karyera markazi</h1>
    <p class="muted">Kursni muvaffaqiyatli tugatgan va yuqori ko‘rsatkichga ega talabalar uchun hamkor tashkilotlar va ish o‘rinlari.</p><br>
    ${staff() ? `<form class="card" data-api="/api/vacancy/add">
      <b>Yangi vakansiya qo‘shish</b><br><br>
      <input name="company" placeholder="Kompaniya / Tashkilot nomi" required>
      <input name="title" placeholder="Lavozim (masalan: Junior SMM, Buxgalter yordamchisi)" required>
      <input name="location" placeholder="Joylashuv (masalan: Toshkent)" value="Toshkent">
      <input name="salary" placeholder="Maosh oralig‘i (masalan: 4 000 000 - 6 000 000 so‘m)">
      <input type="number" name="minScore" min="0" max="100" value="75" placeholder="Minimal o‘tish bali">
      <textarea name="requirements" rows="2" placeholder="Asosiy talablar"></textarea>
      <button class="wide">Vakansiyani joylash</button>
    </form>` : ''}
    ${list.map(v => {
      const already = apps.some(a => a.vacancyId === v.id && a.studentId === S.me.id);
      return `<div class="card">
        <div class="row"><b>${esc(v.title)}</b><small>${esc(v.salary || 'Kelishiladi')}</small></div>
        <small class="muted">${esc(v.company)} · ${esc(v.location)} · Min. ball: <b>${v.minScore}%</b></small>
        <p style="margin-top:8px">${esc(v.requirements)}</p>
        ${!staff() ? (already ? '<p style="margin-top:8px">✅ Ariza yuborilgan</p>' : `<form data-api="/api/vacancy/apply" style="margin-top:10px">
          <input type="hidden" name="vacancy" value="${v.id}">
          <div class="tools"><input name="note" placeholder="Qisqacha o‘zingiz haqingizda" style="margin:0"><button class="ghost">Ariza topshirish</button></div>
        </form>`) : `<p class="muted" style="margin-top:8px">Arizalar soni: <b>${apps.filter(a => a.vacancyId === v.id).length}</b></p>`}
      </div>`;
    }).join('') || '<div class="card muted">Hozircha vakansiyalar e’lon qilinmagan.</div>'}`;
  },
  attendance() {
    const statusLabel = {PRESENT: '✅ Bor (K)', EXCUSED: '🟡 Sababli (S)', ABSENT: '❌ NB'};
    if (!staff()) {
      const rows = getAllAttendanceRows().filter(r => r.user === S.me.id).sort((a, b) => b.date.localeCompare(a.date));
      const myCourses = S.courses.filter(c => S.me.courses.includes(c.id));
      return `<h1>HEMIS Davomat</h1>` +
          (myCourses.map(c => {
            const st = studentCourseStats(c.id, S.me.id);
            return `<div class="card row"><div><b>${esc(c.title)}</b><br><small>Bor: ${st.present} · Sababli: ${st.excused} · NB: ${st.absent} · Jami: ${st.total}</small>${st.warning ? '<br><small style="color:#e11d48">⚠️ NB ulushi 25% dan yuqori</small>' : ''}</div>
              <b>${st.pct !== null ? st.pct + '%' : '—'}</b></div>`;
          }).join('')) +
          `<h2>Davomat qaydnomasi</h2>` +
          (rows.map(a => `<div class="card row"><div><b>${esc(course(a.course)?.title ?? 'Yo‘nalish')}</b><br><small>${a.date}</small></div>
            <span>${statusLabel[a.status]}</span></div>`).join('') || '<div class="card muted">Hali yo‘qlama qilinmagan.</div>');
    }
    att.course ??= S.courses[0]?.id;
    att.date ??= S.today;
    const list = students().filter(u => u.courses.includes(att.course));
    const totalPresent = list.filter(u => getAttStatus(att.course, att.date, u.id) === 'PRESENT').length;
    const totalExcused = list.filter(u => getAttStatus(att.course, att.date, u.id) === 'EXCUSED').length;
    const totalAbsent = list.filter(u => getAttStatus(att.course, att.date, u.id) === 'ABSENT').length;

    return `<h1>HEMIS Yo‘qlama</h1>
    <div class="card">
      <div class="row" style="gap:10px;flex-wrap:wrap">
        <select id="attCourse" style="flex:1;min-width:200px;margin:0">${S.courses.map(c => `<option value="${c.id}" ${c.id === att.course ? 'selected' : ''}>${esc(c.title)}</option>`).join('')}</select>
        <input type="date" id="attDate" value="${att.date}" style="width:auto;margin:0">
        <button type="button" class="ghost" data-att-all="PRESENT">✓ Barchasi Bor</button>
        <a class="btn" href="/api/export/csv?course=${att.course}" download>⬇ CSV Hisobot</a>
      </div>
      <p class="muted" style="margin-top:10px">Sana bo‘yicha: <b>${list.length}</b> talaba · Bor: <b>${totalPresent}</b> · Sababli: <b>${totalExcused}</b> · NB: <b>${totalAbsent}</b></p>
    </div>
    ${list.map(u => {
      const cur = getAttStatus(att.course, att.date, u.id);
      const st = studentCourseStats(att.course, u.id);
      return `<div class="card row" style="gap:12px;flex-wrap:wrap">
        <div>
          <b>${esc(u.name)}</b> ${st.warning ? '<small style="color:#e11d48">⚠️ NB 25%+</small>' : ''}<br>
          <small class="muted">Tel: ${esc(u.phone || '—')} · Ota-ona: ${esc(u.parentName || '—')} (${esc(u.parentPhone || '—')})</small><br>
          <small class="muted">Jami: ${st.total} · Bor: ${st.present} · Sababli: ${st.excused} · NB: ${st.absent} · Davomat: <b>${st.pct !== null ? st.pct + '%' : '—'}</b></small>
        </div>
        <div class="tools" style="margin:0">
          <button class="ghost ${cur === 'PRESENT' ? 'on' : ''}" data-att="${u.id}" data-st="PRESENT">Bor (K)</button>
          <button class="ghost ${cur === 'EXCUSED' ? 'on' : ''}" data-att="${u.id}" data-st="EXCUSED">Sababli (S)</button>
          <button class="ghost ${cur === 'ABSENT' ? 'off' : ''}" data-att="${u.id}" data-st="ABSENT">NB</button>
        </div>
      </div>`;
    }).join('') || '<div class="card muted">Bu kursda student yo‘q.</div>'}`;
  },
  certificates() {
    const list = staff() ? students() : S.users;
    const verifyBox = `<div class="card">
      <b>🔍 Sertifikat haqiqiyligini tekshirish</b>
      <form id="verifyForm" class="tools" style="margin-top:10px">
        <input name="certId" placeholder="Masalan: TS-2026-FIN-0001" required style="margin:0">
        <button class="ghost">Tekshirish</button>
      </form>
      ${verifyResult ? `<div style="margin-top:10px">
        ${verifyResult.ok ? `<p>✅ <b>Haqiqiy sertifikat</b> — <b>${esc(verifyResult.student)}</b> · ${esc(verifyResult.course)} · ${verifyResult.score}/100 (${esc(verifyResult.grade)}) · ${esc(verifyResult.date)}</p>`
        : `<p style="color:#e11d48">❌ ${esc(verifyResult.error)}</p>`}
      </div>` : ''}
    </div><br>`;

    return `<h1>Yakuniy imtihon va sertifikat</h1><p class="muted">O‘tish bali: ${S.pass} / 100 · Barcha darslar + yakuniy test shart</p><br>` +
        verifyBox +
        (list.map(u => `<div class="card"><b>${esc(u.name)}</b>${u.courses.map(id => {
          const cr = course(id);
          const score = u.scores[id];
          const st = studentCourseStats(id, u.id);
          const lessonsOk = staff() || (cr.totalLessons > 0 && cr.completedLessons >= cr.totalLessons);
          const ready = lessonsOk && score >= S.pass;
          return `<div style="border-top:1px solid var(--line);margin-top:12px;padding-top:12px"><div class="row"><span>${esc(cr.title)} <small class="muted">· Davomat: ${st.pct !== null ? st.pct + '%' : '—'}</small></span>
      ${staff() ? '' : `<b>${score ?? '—'}</b>`}</div>
      ${staff() ? `<form class="tools" data-api="/api/score"><input type="hidden" name="user" value="${u.id}"><input type="hidden" name="course" value="${id}">
        <input type="number" name="score" min="0" max="100" placeholder="Ball" value="${score ?? ''}" required style="margin:0"><button class="ghost">Saqlash</button></form>` : ''}
      <div class="tools">${ready ? `<a class="btn" href="/api/certificate?user=${u.id}&course=${id}" download>⬇ PDF sertifikat</a>` :
              `<small>${!lessonsOk ? 'Avval barcha darslarni tugating' : score === undefined ? 'Imtihon natijasi kiritilmagan' : 'O‘tish bali to‘planmadi'}</small>`}</div></div>`;
        }).join('') || '<p class="muted">Kursga yozilmagan.</p>'}</div>`).join('') || '<div class="card muted">Studentlar yo‘q.</div>');
  },
  users() {
    return `<h1>Akkauntlar, Ota-ona nazorati va 360° ko‘rinish</h1>
    ${!teacher() ? `<form class="card" data-api="/api/user/add"><b>Yangi akkaunt va Ota-ona ma’lumotlari</b><br><br>
    <input name="name" placeholder="Ism familiya" required><input name="login" placeholder="Login" autocapitalize="none" required>
    <input name="password" placeholder="Parol (kamida 6 belgi)" minlength="6" required>
    <input name="phone" placeholder="Talaba telefoni (+998...)">
    <input name="region" placeholder="Viloyat (masalan: Toshkent sh.)"><input name="district" placeholder="Tuman / Shahar">
    <input name="address" placeholder="Yashash manzili (ko‘cha, uy)">
    <input name="parentName" placeholder="Ota-ona / Vasiy ism-familiyasi">
    <input name="parentPhone" placeholder="Ota-ona telefoni (+998...)">
    <input name="parentTelegram" placeholder="Ota-ona Telegram (@username)">
    <select name="role"><option value="STUDENT">Student</option>${owner() ? '<option value="TEACHER">O‘qituvchi (Teacher)</option><option value="ADMIN">Administrator</option>' : ''}</select>
    <p class="muted">Student yoziladigan kurslar:</p>${courseChecks()}<br><button class="wide">Akkaunt yaratish</button></form>` : ''}
    ${S.users.filter(u => u.role !== 'OWNER' && (owner() || u.role === 'STUDENT' || (teacher() && u.role === 'STUDENT'))).map(u => {
      const courseSummary = (u.courses || []).map(cid => {
        const cr = course(cid);
        if (!cr) return '';
        const st = studentCourseStats(cid, u.id);
        const doneCount = S.lessons.filter(l => l.course === cid && (u.completedLessons || []).includes(l.id)).length;
        const totalCount = S.lessons.filter(l => l.course === cid).length;
        return `<small class="muted">• ${esc(cr.title)}: ${doneCount}/${totalCount} dars · Davomat: ${st.pct !== null ? st.pct + '%' : '—'} · Ball: ${u.scores?.[cid] ?? '—'}</small><br>`;
      }).join('');
      const indRoom = `ind-u${u.id}`;
      return `<details class="card"><summary>${esc(u.name)} <small>@${esc(u.login)} · ${u.role} · 🪙 ${u.verifiedCoins ?? 0} (⏳ ${u.pendingCoins ?? 0})</small></summary>
      <div style="margin:8px 0">
        <small class="muted">📍 ${esc(u.region || '—')}, ${esc(u.district || '—')} ${esc(u.address || '')}</small><br>
        <small class="muted">👨‍👩‍👦 Ota-ona: <b>${esc(u.parentName || '—')}</b> · Tel: <b>${esc(u.parentPhone || '—')}</b> · TG: ${esc(u.parentTelegram || '—')}</small><br>
        ${courseSummary || '<small class="muted">Kurs biriktirilmagan</small>'}
      </div>
      ${u.role === 'STUDENT' ? `<button type="button" class="ghost" data-open-room="${indRoom}" style="margin-bottom:8px">🎥 Individual Meet (${indRoom})</button>` : ''}
      ${!teacher() ? `<form data-api="/api/user/edit"><input type="hidden" name="id" value="${u.id}">
      <input name="phone" placeholder="Telefon" value="${esc(u.phone || '')}">
      <input name="parentName" placeholder="Ota-ona ismi" value="${esc(u.parentName || '')}">
      <input name="parentPhone" placeholder="Ota-ona telefoni" value="${esc(u.parentPhone || '')}">
      <input name="address" placeholder="Manzil" value="${esc(u.address || '')}">
      ${courseChecks(u.courses)}<br>
      <input name="password" placeholder="Yangi parol (ixtiyoriy)"><div class="row"><button>Saqlash</button>
      <button type="button" class="ghost" data-del-user="${u.id}">🗑 O‘chirish</button></div></form>` : ''}</details>`;
    }).join('')}`;
  },
  profile() {
    certCourse ??= S.courses[0]?.id;
    const courseSelect = `<select name="course">${S.courses.map(c =>
        `<option value="${c.id}" ${c.id === certCourse ? 'selected' : ''}>${esc(c.title)} ${c.hasCertTemplate ? '✓' : ''}</option>`).join('')}</select>`;
    const logsHtml = staff() && (S.auditLogs || []).length
        ? `<div class="card"><b>📋 Audit jurnali (oxirgi amallar)</b><br><br>` +
        S.auditLogs.slice(0, 20).map(e => `<div style="border-top:1px solid var(--line);padding:6px 0"><small class="muted">${esc(e.time)} · <b>${esc(e.actor)}</b> · ${esc(e.action)}</small><br><small>${esc(e.detail ?? '')}</small></div>`).join('') +
        `</div>`
        : '';
    return `<h1>Profil va Ma’lumotlar</h1>
    <form class="card" data-api="/api/profile/update">
      <b>Shaxsiy va Ota-ona kontaktlari</b><br><br>
      <input name="phone" placeholder="Telefon raqamingiz" value="${esc(S.me.phone || '')}">
      <input name="region" placeholder="Viloyat" value="${esc(S.me.region || '')}">
      <input name="district" placeholder="Tuman / Shahar" value="${esc(S.me.district || '')}">
      <input name="address" placeholder="Yashash manzili" value="${esc(S.me.address || '')}">
      <input name="parentName" placeholder="Ota-ona / Vasiy ism-familiyasi" value="${esc(S.me.parentName || '')}">
      <input name="parentPhone" placeholder="Ota-ona telefon raqami" value="${esc(S.me.parentPhone || '')}">
      <input name="parentTelegram" placeholder="Ota-ona Telegram (@username)" value="${esc(S.me.parentTelegram || '')}">
      <button class="wide">Ma’lumotlarni saqlash</button>
    </form>
    ${staff() && !teacher() ? `<button class="wide" data-a="backup">💾 Zaxira nusxa yaratish</button>` : ''}
    ${staff() ? `<form class="card" data-api="/api/password"><input type="password" name="password" placeholder="Yangi parol" minlength="6" required><button class="wide">Parolni almashtirish</button></form>` : ''}
    ${owner()
        ? uploadForm('logo', 'Platforma logotipi (png/jpg)', 'image/png,image/jpeg')
        + uploadForm('course_cert', 'Yo‘nalish sertifikat namunasi (png/jpg)', 'image/png,image/jpeg', courseSelect)
        + uploadForm('certificate', 'Umumiy zaxira sertifikat foni (png/jpg)', 'image/png,image/jpeg')
        : ''}
    ${logsHtml}
    <button class="wide" data-a="logout">Chiqish</button>`;
  }
};

function render() {
  document.body.classList.toggle('exam-mode', !!E?.active && !!S);
  if (!S) {
    nav.innerHTML = '';
    app.innerHTML = `<div class="login"><img src="/logo.jpg" alt="logo"><h1>Top School Academy</h1><small>Bilim — kelajak kapitali</small>
    <form id="login"><input name="login" placeholder="Login" autocapitalize="none" autocomplete="username" required>
    <input name="password" type="password" placeholder="Parol" autocomplete="current-password" required><button class="wide">Kirish</button></form></div>`;
    return;
  }
  if (E.active) { app.innerHTML = examPage(); nav.innerHTML = ''; startClock(); return; }
  app.innerHTML = head() + syncStatusBar() + screens[view]();
  const tabs = [
    ['home', '🏠', 'Bosh'],
    ['coins', '🪙', 'Coin'],
    ['vacancies', '💼', 'Vakansiya'],
    ['meet', '🎥', 'Meet'],
    ['ai', '🤖', 'AI'],
    ['exam', '📝', 'Imtihon'],
    ['attendance', '🗓', 'Davomat'],
    ['certificates', '🎓', 'Sertifikat'],
    ...(staff() ? [['users', '👥', 'Akkaunt']] : []),
    ['profile', '⚙️', 'Profil']
  ];
  nav.innerHTML = tabs.map(([v, i, t]) => `<button data-go="${v}" class="${v === view ? 'active' : ''}"><span>${i}</span>${t}</button>`).join('');
  if (view === 'meet') syncMeetVideos();
}

document.addEventListener('click', async e => {
  const b = e.target.closest('button'); if (!b) return;
  const d = b.dataset;
  if (d.openRoom) {
    meet.room = d.openRoom; go('meet'); await joinMeetRoom(d.openRoom);
  } else if (d.a === 'sync') await flushQueue();
  else if (d.meet === 'join') await joinMeetRoom($('#meetRoomInput')?.value || meet.room);
  else if (d.meet === 'leave') await leaveMeetRoom();
  else if (d.meet === 'cam') await toggleCamMic();
  else if (d.meet === 'share') await toggleScreenShare();
  else if (d.meet === 'rec-start') startMeetRecording();
  else if (d.meet === 'rec-stop') stopMeetRecording();
  else if (d.go) go(d.go);
  else if (d.course) course(+d.course).mine ? go('course', +d.course) : toast('Bu kursga yozilish uchun administratorga murojaat qiling');
  else if (d.completeLesson) act('/api/lesson/complete', {lesson: d.completeLesson}, 'Dars tugatildi ✓', 'Darsni tugatish');
  else if (d.markAlert) act('/api/parent/alert/mark-sent', {id: d.markAlert}, 'Ogohlantirish belgilandi ✓');
  else if (d.a === 'size') b.closest('.player').classList.toggle('big');
  else if (d.a === 'full') { const v = b.closest('.player').querySelector('video'); (v.requestFullscreen || v.webkitEnterFullscreen).call(v); }
  else if (d.a === 'backup') { const r = await api('/api/backup', {}); toast('Zaxira yaratildi: ' + r.file); await refresh(); }
  else if (d.a === 'logout') { await leaveMeetRoom(); await api('/api/logout', {}); S = null; E = null; chat = []; view = 'home'; render(); }
  else if (d.delLesson && confirm('Dars o‘chirilsinmi?')) act('/api/lesson/delete', {id: d.delLesson}, 'O‘chirildi');
  else if (d.delTask && confirm('Vazifa o‘chirilsinmi?')) act('/api/assignment/delete', {id: d.delTask}, 'O‘chirildi');
  else if (d.delUser && confirm('Akkaunt o‘chirilsinmi?')) act('/api/user/delete', {id: d.delUser}, 'O‘chirildi');
  else if (d.start && confirm('Imtihon bir marta topshiriladi. Boshlaysizmi?')) { await api('/api/exam/start', {course: d.start}); await refresh(); scrollTo(0, 0); }
  else if (d.a === 'finish' && confirm('Yakunlaysizmi?')) { view = 'certificates'; await act('/api/exam/finish', {}, 'Imtihon yakunlandi'); }
  else if (d.delQ && confirm('Savol o‘chirilsinmi?')) act('/api/exam/delete', {id: d.delQ}, 'O‘chirildi');
  else if (d.reset && confirm('Natija o‘chirilib, qayta topshirishga ruxsat berilsinmi?')) act('/api/exam/reset', {user: d.reset, course: exCourse});
  else if (d.att) act('/api/attendance', {user: d.att, course: att.course, date: att.date, status: d.st}, 'Davomat saqlandi ✓', 'Davomat belgilash');
  else if (d.attAll) {
    const list = students().filter(u => u.courses.includes(att.course));
    if (!list.length) return toast('Bu kursda student yo‘q');
    for (const u of list) await act('/api/attendance', {user: u.id, course: att.course, date: att.date, status: d.attAll}, 'Davomat saqlandi ✓', 'Barchasi Bor');
    await refresh(); toast('Barcha talabalar «Bor» deb belgilandi ✓');
  }
});
document.addEventListener('input', e => {
  if (e.target.id === 'meetRoomInput') meet.room = e.target.value;
  if (e.target.type === 'range') e.target.closest('.player').querySelector('video').volume = e.target.value;
});
document.addEventListener('change', e => {
  if (e.target.dataset.q) api('/api/exam/answer', {question: e.target.dataset.q, choice: e.target.value}).catch(refresh);
  if (e.target.id === 'exCourse') { exCourse = +e.target.value; render(); }
  if (e.target.id === 'attCourse') { att.course = +e.target.value; render(); }
  if (e.target.id === 'attDate' && e.target.value) { att.date = e.target.value; render(); }
  if (e.target.closest('.upload[data-kind="course_cert"]') && e.target.name === 'course') { certCourse = +e.target.value; }
});
document.addEventListener('submit', async e => {
  e.preventDefault();
  const f = e.target, data = Object.fromEntries(new FormData(f));
  if (f.id === 'login') { await api('/api/login', data); view = 'home'; return refresh(); }
  if (f.id === 'verifyForm') {
    const code = data.certId.trim();
    try { const res = await api('/api/verify?id=' + encodeURIComponent(code)); verifyResult = {ok: true, ...res}; }
    catch (err) { verifyResult = {ok: false, error: err.message}; }
    return render();
  }
  if (f.classList.contains('upload')) return upload(f);
  if (f.id === 'ask') {
    if (waiting) return;
    const data2 = {message: data.message};
    chat.filter(m => m.ok).slice(-6).forEach((m, i) => { data2['q' + i] = m.q; data2['a' + i] = m.a; });
    const m = {q: data.message}; chat.push(m); waiting = true; drawChat();
    try { m.a = (await api('/api/ai', data2)).answer; m.ok = true; } catch (err) { m.a = '⚠️ ' + err.message; }
    waiting = false; return drawChat();
  }
  if (f.querySelector('[name=c]')) { data.courses = [...f.querySelectorAll('[name=c]:checked')].map(i => i.value).join(','); delete data.c; }
  await act(f.dataset.api, data, 'Saqlandi ✓', 'Vazifa topshirish');
});

function upload(f) {
  const file = f.file.files[0], bar = f.querySelector('progress'), btn = f.querySelector('button');
  const q = new URLSearchParams({kind: f.dataset.kind, filename: file.name});
  if (f.dataset.kind === 'lesson') { q.set('course', courseId); q.set('title', f.elements.title.value); q.set('text', f.elements.text.value); }
  if (f.dataset.kind === 'course_cert') { q.set('course', f.elements.course.value); }
  const x = new XMLHttpRequest();
  x.open('POST', '/api/upload?' + q); x.setRequestHeader('X-App', '1');
  bar.hidden = false; btn.disabled = true;
  x.upload.onprogress = e => bar.value = e.loaded / e.total;
  x.onload = async () => {
    if (x.status !== 200) { btn.disabled = false; return toast(JSON.parse(x.responseText).error); }
    await refresh(); toast('Yuklandi ✓');
  };
  x.onerror = () => { btn.disabled = false; toast('Yuklashda xato'); };
  x.send(file);
}

window.addEventListener('online', () => { isOnline = true; flushQueue(); refresh(); });
window.addEventListener('offline', () => { isOnline = false; render(); toast('🟠 Internet uzildi — amallar offline navbatga tushadi'); });

document.addEventListener('visibilitychange', () => {
  if (!E?.active) return;
  if (document.hidden) fetch('/api/exam/leave', {method: 'POST', headers: {'X-App': '1'}, keepalive: true});
  else setTimeout(async () => { await refresh(); toast(E?.active ? 'Ogohlantirish! Yana chiqsangiz imtihon yakunlanadi' : 'Imtihon yakunlandi'); }, 500);
});
['copy', 'cut', 'contextmenu', 'selectstart', 'dragstart'].forEach(t =>
    document.addEventListener(t, e => { if (E?.active) e.preventDefault(); }));

if ('serviceWorker' in navigator && isSecureContext) navigator.serviceWorker.register('/sw.js');
refresh();