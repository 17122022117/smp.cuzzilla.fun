FROM python:3.12.16-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
# build context = repo root (docker-compose.yml), so the shared brand/ assets can be included
COPY gateway/requirements.txt gateway/constraints.txt ./
RUN pip install --no-cache-dir -r requirements.txt -c constraints.txt
COPY gateway/smpgate ./smpgate
COPY brand ./brand
RUN useradd -r -u 10001 gateway && mkdir /data && chown gateway /data
USER gateway
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD python -c "import urllib.request;urllib.request.urlopen('http://127.0.0.1:8080/healthz')"
CMD ["python", "-m", "smpgate.app"]
