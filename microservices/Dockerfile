FROM python:3.12-slim
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && groupadd -g 10001 svc && useradd -u 10001 -g svc svc && mkdir /data && chown svc:svc /data
COPY common.py analytics.py notifications.py gateway.py gemini_copilot.py ./
USER svc
EXPOSE 8000
CMD ["uvicorn","analytics:app","--host","0.0.0.0","--port","8000","--limit-concurrency","32"]
