FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && pip check
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HUB_DATA=/data
COPY *.py ./
COPY web/ ./web/
USER 1000:1001
CMD ["gunicorn","--no-control-socket","--workers","1","--threads","6","--timeout","60","--bind","0.0.0.0:8443","--certfile","/tls/hub.crt","--keyfile","/tls/hub.key","hub:app"]

