FROM python:3.12.16-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt constraints.txt ./
RUN pip install --no-cache-dir -r requirements.txt -c constraints.txt
COPY smpbot ./smpbot
# same UID as the gateway: the gateway DB is SQLite WAL, so reading it needs write access to its -shm file
RUN useradd -r -u 10001 bot && mkdir /data && chown bot /data
USER bot
VOLUME /data
HEALTHCHECK --interval=30s --timeout=3s CMD python -c "import urllib.request;urllib.request.urlopen('http://127.0.0.1:8090/healthz')"
CMD ["python", "-m", "smpbot.main"]
