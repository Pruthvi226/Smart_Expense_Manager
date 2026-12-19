"""Durable, independently owned inbox. Atomic event deduplication and writes."""
from contextlib import contextmanager
from datetime import datetime, timezone
import os
import sqlite3
from typing import Literal
from uuid import UUID
from fastapi import FastAPI, Depends, HTTPException, Query, Response
from pydantic import BaseModel, ConfigDict, Field
from common import require_token

class Event(BaseModel):
    model_config = ConfigDict(extra="forbid")
    eventId: UUID
    userId: int = Field(gt=0, le=9223372036854775807)
    type: Literal["WELCOME", "LARGE_EXPENSE", "BUDGET_ALERT", "USER_DELETED"]
    title: str = Field(max_length=200)
    message: str = Field(max_length=1000)

def create_app(path: str):
    @contextmanager
    def db():
        con = sqlite3.connect(path, timeout=5)
        con.row_factory = sqlite3.Row
        try:
            with con:
                yield con
        finally:
            con.close()

    with db() as con:
        con.executescript("""
        PRAGMA journal_mode=WAL;
        CREATE TABLE IF NOT EXISTS processed_events (id TEXT PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS deleted_users (user_id INTEGER PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS notifications (
          id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL, title TEXT NOT NULL,
          message TEXT NOT NULL, type TEXT NOT NULL, is_read INTEGER NOT NULL DEFAULT 0,
          created_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS user_inbox ON notifications(user_id, id DESC);
        """)

    app = FastAPI(title="SEM Notifications", docs_url=None, redoc_url=None, openapi_url=None)
    auth = [Depends(require_token)]

    @app.get("/health")
    def health():
        with db() as con:
            con.execute("SELECT 1 FROM notifications LIMIT 1").fetchall()
        return {"status": "ok"}

    @app.post("/internal/v1/events", dependencies=auth)
    def event(e: Event):
        with db() as con:
            con.execute("BEGIN IMMEDIATE")
            if not con.execute("INSERT OR IGNORE INTO processed_events VALUES (?)", (str(e.eventId),)).rowcount:
                return {"duplicate": True}
            if e.type == "USER_DELETED":
                con.execute("INSERT OR IGNORE INTO deleted_users VALUES (?)", (e.userId,))
                con.execute("DELETE FROM notifications WHERE user_id=?", (e.userId,))
            elif not con.execute("SELECT 1 FROM deleted_users WHERE user_id=?", (e.userId,)).fetchone():
                con.execute("INSERT INTO notifications(user_id,title,message,type,created_at) VALUES(?,?,?,?,?)",
                            (e.userId, e.title, e.message, e.type, datetime.now(timezone.utc).replace(tzinfo=None).isoformat()))
        return {"duplicate": False}

    def serialize(r):
        return {"id": r["id"], "userId": r["user_id"], "title": r["title"], "message": r["message"],
                "type": r["type"], "isRead": bool(r["is_read"]), "createdAt": r["created_at"]}

    @app.get("/internal/v1/users/{user_id}/notifications", dependencies=auth)
    def inbox(user_id: int, page: int = Query(0, ge=0, le=100000), size: int = Query(20, ge=1, le=100)):
        with db() as con:
            con.execute("BEGIN")
            total = con.execute("SELECT count(*) FROM notifications WHERE user_id=?", (user_id,)).fetchone()[0]
            rows = con.execute("SELECT * FROM notifications WHERE user_id=? ORDER BY id DESC LIMIT ? OFFSET ?",
                               (user_id, size, page*size)).fetchall()
        pages = (total + size - 1)//size
        return {"content": [serialize(r) for r in rows], "pageNumber": page, "pageSize": size,
                "totalElements": total, "totalPages": pages, "last": page+1 >= pages}

    @app.patch("/internal/v1/users/{user_id}/notifications/{notification_id}/read", dependencies=auth, status_code=204)
    def read(user_id: int, notification_id: int):
        with db() as con:
            if not con.execute("UPDATE notifications SET is_read=1 WHERE id=? AND user_id=?",
                               (notification_id,user_id)).rowcount:
                raise HTTPException(404, "Notification not found")
        return Response(status_code=204)

    @app.get("/internal/v1/users/{user_id}/export", dependencies=auth)
    def export(user_id: int):
        with db() as con:
            rows = con.execute("SELECT * FROM notifications WHERE user_id=? ORDER BY id LIMIT 10001", (user_id,)).fetchall()
        if len(rows) > 10000:
            raise HTTPException(413, "Export exceeds configured limit")
        return [serialize(r) for r in rows]
    return app

# Uvicorn uses the factory; no database is created at import time.
def app_factory():
    return create_app(os.environ.get("NOTIFICATION_DB", "/data/notifications.sqlite3"))
