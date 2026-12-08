# 24/7 Bulutli Server Telegram AI Bot

Ushbu papkadagi `bot.py` telefon o'chirilgan yoki ilova yopiq bo'lganda ham bulutli serverda **24/7** ishlashi uchun moslangan:
- `/health` HTTP endpoint (`Render`, `Cloud Run`, `Railway`, `Koyeb`, `Fly.io` tekshiruvlari uchun)
- **Webhook** (`WEBHOOK_URL` berilganda) va **24/7 Long-Polling** rejimi
- Tarmoq uzilganda avtomatik qayta ulanish (exponential backoff)
- **ChatGPT (OpenAI)**, **Groq**, **OpenRouter** va **Gemini** (OpenAI-mos URL orqali) bilan jonli streaming + rasm tahlili
- Shaxsiy chatlar, Guruhlar va **Telegram Business** qo'llab-quvvatlovi

## 1. Render / Railway / Koyeb da ishga tushirish
1. `cloud_bot/` papkasini GitHub repozitoriyangizga yuklang.
2. Hostingda **New Web Service** oching (`Root Directory: cloud_bot`, `Start Command: python bot.py`).
3. Environment Variables bo'limiga qo'shing:
   - `TELEGRAM_BOT_TOKEN` — @BotFather tokeningiz
   - `AI_API_KEY` — OpenAI / Groq / Gemini API kalitingiz
   - `AI_BASE_URL` va `AI_MODEL` (`.env.example` dagi namuna bo'yicha)
   - `WEBHOOK_URL` — xizmatingiz bergan HTTPS manzil (masalan `https://my-bot.onrender.com`)
4. Bepul rejimda server uyquga ketmasligi uchun [UptimeRobot](https://uptimerobot.com) orqali har 5 daqiqada `https://my-bot.onrender.com/health` manzilini ping qilib turing.

## 2. Ubuntu VPS da 24/7 ishga tushirish
```bash
sudo mkdir -p /opt/telegram-ai-bot
cp -r * /opt/telegram-ai-bot/
cd /opt/telegram-ai-bot
python3 -m venv venv
./venv/bin/pip install -r requirements.txt
cp .env.example .env
nano .env
sudo cp telegram-ai-bot.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now telegram-ai-bot
```

> Muhim: Bulutli bot ishlayotgan paytda telefoningizdagi ilova ichidagi botni **O'chirib** qo'ying, aks holda Telegram `409 Conflict` xatosini qaytaradi.
