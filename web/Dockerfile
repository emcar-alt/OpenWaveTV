FROM python:3.12-slim

RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY fetch_hls.py ./
COPY openwave ./openwave
COPY static ./static
RUN mkdir -p static/vendor && python3 fetch_hls.py static/vendor \
    && useradd --uid 10001 --no-create-home openwave \
    && mkdir /data && chown openwave /data && chmod 700 /data \
    && chmod -R a+rX /app

USER openwave
ENV DATA_DIR=/data PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s CMD python3 -c "import urllib.request;urllib.request.urlopen('http://127.0.0.1:8080/healthz',timeout=4)"
CMD ["python3", "-m", "openwave.app"]
