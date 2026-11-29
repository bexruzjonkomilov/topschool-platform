# Top School Academy — qo'llanma

## 1. Ishga tushirish (kompyuterda)
Kerak: JDK 17 yoki yangiroq.
- IntelliJ IDEA: File > Open > TopSchool papkasi. `src` ustida o'ng tugma > Mark Directory as > Sources Root.
  `Main` ni Run qiling (Working directory = TopSchool papkasi).
- Yoki terminal: Linux/Mac `./run.sh`, Windows `run.bat`.

Birinchi ishga tushganda konsolda owner logini va paroli chiqadi (data/owner-parol.txt da ham bor).
Kirgach parolni almashtiring va shu faylni o'chiring.

## 2. Telefonga o'rnatish
Kompyuter va telefon bitta Wi-Fi tarmog'ida bo'lsin. Konsoldagi "Telefonda: http://..." manzilini oching.
- iPhone: Safari > Ulashish (Share) > "Bosh ekranga qo'shish" (Add to Home Screen).
- Android: Chrome > ⋮ > "Bosh ekranga qo'shish". HTTP manzilda bu oddiy yorliq bo'ladi;
  to'liq "Ilovani o'rnatish" uchun HTTPS kerak (3-bo'lim).
Ochilmasa: kompyuter firewall'ida 8080-portga ruxsat bering.

## 3. Hamma joydan ishlashi uchun (internetga chiqarish)
1. VPS server oling, JDK o'rnating, TopSchool papkasini ko'chiring.
2. Domen oling va serverga yo'naltiring.
3. Caddy o'rnating (HTTPS ni o'zi oladi), Caddyfile:
       sizning-domen.uz {
           reverse_proxy localhost:8080
       }
4. 8080-portni tashqaridan yoping; faqat 80 va 443 ochiq bo'lsin.
Internetga HTTPSsiz chiqarmang: parollar ochiq holda uzatiladi.

## 4. Rollar
| Amal | Owner | Admin | Student |
|---|---|---|---|
| Admin akkaunt ochish | ha | yo'q | yo'q |
| Student akkaunt ochish | ha | ha | yo'q |
| Darslik joylash / o'chirish | ha | ha | yo'q |
| Yo'qlama va imtihon bali | ha | ha | yo'q |
| Bosh video, logotip, shablon, yangi kurs | ha | yo'q | yo'q |
| Yozilgan kurs darslarini ko'rish | ha | ha | ha |
| O'z davomati va sertifikati | - | - | ha |

## 5. Eslatmalar
- Logotip: Profil > Platforma logotipi. Bosh video: bosh ekranning o'zida.
- Video siqilmaydi, original holida saqlanadi. Hamma telefonda ochilishi uchun MP4 (H.264) tavsiya etiladi.
- Zaxira nusxa: `data` papkasini ko'chirib oling.
- Server qayta ishga tushsa, foydalanuvchilar qayta login qiladi.
- Sertifikat darajasi: 86+ A'lo, 71+ Yaxshi, 60+ Qoniqarli. O'tish bali: Certificate.java > PASS.
