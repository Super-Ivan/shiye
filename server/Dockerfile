FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS sqlite_build
# 固定 SQLite 官方源码与 SHA3-256，包含 WAL-reset 修复。仅构建阶段安装编译器。
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev
WORKDIR /build
RUN python -c "import hashlib,io,urllib.request,zipfile; b=urllib.request.urlopen('https://www.sqlite.org/2026/sqlite-amalgamation-3550000.zip',timeout=90).read(); hashlib.sha3_256(b).hexdigest()=='d1ae05ff834bde94ce8d795034d3727ea12fae09711b96703539ba580b824214' or exit(1); zipfile.ZipFile(io.BytesIO(b)).extract('sqlite-amalgamation-3550000/sqlite3.c')"
RUN gcc -O2 -fPIC -shared -Wl,-soname,libsqlite3.so.0 -DSQLITE_THREADSAFE=1 -DSQLITE_ENABLE_COLUMN_METADATA -DSQLITE_ENABLE_FTS5 -DSQLITE_ENABLE_RTREE -DSQLITE_ENABLE_MATH_FUNCTIONS -DSQLITE_ENABLE_DBSTAT_VTAB sqlite-amalgamation-3550000/sqlite3.c -o libsqlite3.so.0 -lm -ldl -lpthread

FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
COPY --from=sqlite_build /build/libsqlite3.so.0 /opt/shiye/lib/libsqlite3.so.0
ENV LD_LIBRARY_PATH=/opt/shiye/lib
RUN python -c "import sqlite3; assert sqlite3.sqlite_version=='3.55.0' and sqlite3.threadsafety==3"
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && pip check
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HUB_DATA=/data
COPY *.py ./
COPY web/ ./web/
USER 1000:1001
CMD ["gunicorn","--no-control-socket","--workers","1","--threads","6","--timeout","60","--bind","0.0.0.0:8443","--certfile","/tls/hub.crt","--keyfile","/tls/hub.key","hub:app"]

