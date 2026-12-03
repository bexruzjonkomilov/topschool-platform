#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

mkdir -p seed-data data/uploads

# Agar serverdan yuklab olingan yangi fayllar ~/Загрузки da bo'lsa, avtomatik ko'chirish
for f in db.bin exam.bin; do
  latest=$(ls -t "$HOME/Загрузки/${f}"* 2>/dev/null | head -n 1 || true)
  if [[ -n "$latest" && -f "$latest" ]]; then
    cp -f "$latest" "data/$f"
    echo "Yuklangan $f -> data/$f ga ko'chirildi"
  fi
done

if [[ ! -f "data/db.bin" ]]; then
  echo "Xato: data/db.bin topilmadi! Avval saytdan/serverdan db.bin ni yuklab oling yoki data/ ichiga qo'ying."
  exit 1
fi

cp -f "data/db.bin" "seed-data/db.bin"
echo "Yangilandi: seed-data/db.bin ($(wc -c < seed-data/db.bin) bayt)"

if [[ -f "data/exam.bin" ]]; then
  cp -f "data/exam.bin" "seed-data/exam.bin"
  echo "Yangilandi: seed-data/exam.bin ($(wc -c < seed-data/exam.bin) bayt)"
fi

if [[ -d "data/uploads" ]] && compgen -G "data/uploads/*" > /dev/null; then
  mkdir -p "seed-data/uploads"
  cp -rf "data/uploads/." "seed-data/uploads/"
  echo "Yangilandi: seed-data/uploads/"
fi

git add seed-data/
if git diff --cached --quiet; then
  echo "seed-data/ da yangi o'zgarish yo'q."
  exit 0
fi

MSG="${1:-Seed ma'lumotlari yangilandi}"
git commit -m "$MSG"

if [[ -n "${GH_TOKEN:-}" ]]; then
  git push "https://bexruzjonkomilov:${GH_TOKEN}@github.com/bexruzjonkomilov/topschool-platform.git" main
  git remote set-url origin https://github.com/bexruzjonkomilov/topschool-platform.git
  echo "GitHub main tarmog'iga push qilindi va origin tozalandi!"
else
  echo "Commit tayyor! Push qilish uchun:"
  echo "  GH_TOKEN=tokeningiz ./sync_seed.sh \"$MSG\""
  echo "yoki quyidagi buyruq bilan push qiling:"
  echo "  git push https://bexruzjonkomilov:<TOKEN>@github.com/bexruzjonkomilov/topschool-platform.git main && git remote set-url origin https://github.com/bexruzjonkomilov/topschool-platform.git"
fi
