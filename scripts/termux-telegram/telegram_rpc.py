"""Private, one-request Termux client. Fixed JSON protocol, no network listener."""
import asyncio
import datetime as dt
import fcntl
import hashlib
import json
import logging
import os
from pathlib import Path
import re
import sqlite3
import sys
import time

from telethon import TelegramClient, errors, functions, types, utils

BASE = Path.home() / ".ir-telethon-1221"
SECRETS = BASE / "secrets"
UTC = dt.timezone.utc


def outcome(status, **extra):
    return {"status": status, **extra}


def parse_date(s):
    v = dt.datetime.fromisoformat(s)
    if v.tzinfo is None:
        raise ValueError
    return v.astimezone(UTC)


def validate(q):
    allowed = {
        "status": set(), "search_chats": {"query", "limit"},
        "history": {"chat", "before", "since", "until", "limit"},
        "search_messages": {"chat", "query", "before", "since", "until", "limit"},
        "search_contacts": {"query", "limit"},
        "unread": {"limit"},
        "unread_messages": {"chat", "limit"},
        "save_draft": {"chat", "text", "operation_id"},
        "send": {"chat", "text", "operation_id"},
        "reply": {"chat", "text", "operation_id", "reply_to"},
        "receipt": {"operation_id"},
    }
    a = q["action"]
    if set(q) - {"action"} - allowed[a]:
        raise ValueError
    for k in allowed[a] & {"chat", "text", "operation_id", "reply_to", "query"}:
        if not isinstance(q.get(k), str) or not q[k].strip():
            raise ValueError
    for k, pattern in [("chat", r"(?:me|-?[1-9][0-9]{0,18})"), ("reply_to", r"[1-9][0-9]{0,9}"),
                       ("before", r"[1-9][0-9]{0,9}"), ("operation_id", r"[a-zA-Z0-9_-]{16,64}")]:
        if k in q and not re.fullmatch(pattern, q[k]):
            raise ValueError
    if len(q.get("text", "")) > 3500 or len(q.get("query", "")) > 80:
        raise ValueError
    if type(q.get("limit", 1)) is not int or not 1 <= q.get("limit", 1) <= 20:
        raise ValueError
    if a in {"history", "search_messages"}:
        start = parse_date(q["since"]) if "since" in q else None
        end = parse_date(q["until"]) if "until" in q else None
        if start and end and start >= end:
            raise ValueError


def ledger():
    db = sqlite3.connect(SECRETS / "receipts.sqlite", isolation_level=None)
    db.execute("CREATE TABLE IF NOT EXISTS ops (op TEXT PRIMARY KEY, digest TEXT, state TEXT, msg TEXT)")
    return db


def prior(db, q):
    row = db.execute("SELECT digest,state,msg FROM ops WHERE op=?", (q["operation_id"],)).fetchone()
    if not row:
        return None
    if q["action"] != "receipt" and row[0] != digest(q):
        return outcome("CONFLICT")
    return outcome(row[1], operation_id=q["operation_id"], message_id=row[2], cached=True)


def digest(q):
    return hashlib.sha256(json.dumps(q, sort_keys=True).encode()).hexdigest()


async def collect(c, q, peer):
    cap = q.get("limit", 10)
    start = parse_date(q["since"]) if "since" in q else None
    end = parse_date(q["until"]) if "until" in q else None
    rows = []
    cursor = None
    async for m in c.iter_messages(peer, offset_id=int(q.get("before", 0)),
                                   offset_date=end if "before" not in q else None, limit=cap + 1,
                                   search=q.get("query")):
        if start and m.date < start:
            break
        if end and m.date >= end:
            continue
        if len(rows) == cap:
            cursor = rows[-1]["id"]
            break
        body = m.raw_text or ""
        rows.append(dict(id=str(m.id), date=m.date.isoformat(), text=body[:450],
                         truncated=len(body) > 450, media=bool(m.media)))
    return outcome("OK", untrusted=True, messages=rows, next_before=cursor)


async def execute(c, q, db):
    action = q["action"]
    if action == "status":
        me = await c.get_me()
        return outcome("READY" if me and me.is_self and not me.bot else "LOGIN_REQUIRED")
    if action == "search_chats":
        matches = []
        async for d in c.iter_dialogs(limit=100):
            if q["query"].casefold() in (d.name or "").casefold():
                matches.append(dict(chat=str(d.id), title=(d.name or "")[:120]))
                if len(matches) >= q.get("limit", 10):
                    break
        return outcome("OK", untrusted=True, scope="up to 100 recent dialogs", matches=matches)
    if action == "search_contacts":
        result = await c(functions.contacts.GetContactsRequest(hash=0))
        matches = []
        for user in getattr(result, "users", []):
            name = " ".join(filter(None, [user.first_name, user.last_name]))
            username = getattr(user, "username", None) or ""
            if q["query"].casefold() in (name + " " + username).casefold():
                matches.append(dict(chat=str(user.id), title=name[:120], username=username[:80]))
                if len(matches) >= q.get("limit", 10):
                    break
        return outcome("OK", untrusted=True, matches=matches)
    if action == "unread":
        matches = []
        async for d in c.iter_dialogs(limit=100):
            if d.unread_count:
                matches.append(dict(chat=str(d.id), title=(d.name or "")[:120], unread_count=d.unread_count))
                if len(matches) >= q.get("limit", 10):
                    break
        return outcome("OK", untrusted=True, scope="up to 100 recent dialogs", matches=matches)
    target = q["chat"]
    if target == "me":
        me = await c.get_me()
        if not me or not me.is_self or me.bot:
            return outcome("LOGIN_REQUIRED")
        target = str(me.id)
        peer = types.InputPeerSelf()
    else:
        peer = await c.get_input_entity(int(target))
        if str(utils.get_peer_id(peer)) != target:
            return outcome("TARGET_MISMATCH")
    if action in {"history", "search_messages"}:
        return await collect(c, q, peer)
    if action == "unread_messages":
        result = await c(functions.messages.GetPeerDialogsRequest([types.InputDialogPeer(peer)]))
        if not result.dialogs or not hasattr(result.dialogs[0], "read_inbox_max_id"):
            return outcome("READ_FAILED")
        dialog = result.dialogs[0]
        if dialog.unread_count == 0:
            return outcome("OK", untrusted=True, messages=[], unread_count=0)
        rows = []
        async for m in c.iter_messages(peer, min_id=dialog.read_inbox_max_id, limit=100):
            if m.out:
                continue
            body = m.raw_text or ""
            rows.append(dict(id=str(m.id), date=m.date.isoformat(), text=body[:450],
                             truncated=len(body) > 450, media=bool(m.media)))
            if len(rows) >= q.get("limit", 10):
                break
        return outcome("OK", untrusted=True, messages=rows, unread_count=dialog.unread_count,
                       scope="up to 100 newest messages")
    rid = int(q.get("reply_to", 0))
    if rid:
        parent = await c.get_messages(peer, ids=rid)
        if not parent or parent.id != rid or str(parent.chat_id) != target:
            return outcome("REPLY_TARGET_NOT_FOUND")
    if action == "save_draft":
        old = await c(functions.messages.GetPeerDialogsRequest([types.InputDialogPeer(peer)]))
        if not old.dialogs or getattr(getattr(old.dialogs[0], "draft", None), "message", ""):
            return outcome("DRAFT_NOT_EMPTY_OR_UNKNOWN")
    op = q["operation_id"]
    db.execute("INSERT INTO ops VALUES(?,?,?,NULL)", (op, digest(q), "OUTCOME_UNKNOWN"))
    mid = None
    state = "OUTCOME_UNKNOWN"
    if action == "save_draft":
        if await c(functions.messages.SaveDraftRequest(peer=peer, message=q["text"], no_webpage=True)):
            state = "DRAFT_SAVED"
    else:
        sent = await c.send_message(peer, q["text"], reply_to=rid or None, parse_mode=None,
                                    link_preview=False, clear_draft=False)
        if getattr(sent, "id", None) and str(sent.chat_id) == target:
            state, mid = "SENT", str(sent.id)
    db.execute("UPDATE ops SET state=?,msg=? WHERE op=?", (state, mid, op))
    return outcome(state, operation_id=op, message_id=mid)


async def process(q):
    db = ledger()
    if "operation_id" in q:
        found = prior(db, q)
        if found or q["action"] == "receipt":
            return found or outcome("NO_RECEIPT")
    if not (SECRETS / "phone.session").is_file():
        return outcome("LOGIN_REQUIRED")
    c = TelegramClient(str(SECRETS / "phone"), **json.loads((SECRETS / "app.json").read_text()),
                       device_model="S26 Termux IR", receive_updates=False, connection_retries=1,
                       request_retries=0, flood_sleep_threshold=0, auto_reconnect=False)
    try:
        await c.connect()
        if not await c.is_user_authorized():
            return outcome("LOGIN_REQUIRED")
        return await execute(c, q, db)
    finally:
        await c.disconnect()
        db.close()


def main():
    os.umask(0o077)
    logging.disable(logging.CRITICAL)
    try:
        q = json.loads(sys.stdin.buffer.read(32769))
        validate(q)
    except Exception:
        return outcome("INVALID_REQUEST")
    with (BASE / "rpc.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return outcome("BUSY")
        try:
            return asyncio.run(asyncio.wait_for(process(q), 17))
        except errors.FloodWaitError as exc:
            return outcome("RATE_LIMITED", wait_seconds=exc.seconds)
        except Exception:
            return outcome("OUTCOME_UNKNOWN" if "operation_id" in q else "READ_FAILED")


if __name__ == "__main__":
    try:
        result = json.dumps(main(), ensure_ascii=False)
        print(result if len(result.encode()) < 56000 else '{"status":"REDUCE_LIMIT"}')
    except Exception:
        print('{"status":"OUTCOME_UNKNOWN"}')
