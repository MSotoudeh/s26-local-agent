"""Synthetic tests only. No account lookup or external connection."""
import asyncio
import datetime as dt
import sqlite3
import sys
import types
from unittest.mock import AsyncMock

if sys.platform == "win32":
    sys.modules["fcntl"] = types.SimpleNamespace()
import telegram_rpc as rpc
from telethon.tl.types import InputPeerChat

async def run():
    db = sqlite3.connect(":memory:", isolation_level=None)
    db.execute("CREATE TABLE ops (op TEXT PRIMARY KEY, digest TEXT, state TEXT, msg TEXT)")
    c = AsyncMock()
    c.get_input_entity.return_value = InputPeerChat(123)
    c.send_message.return_value = types.SimpleNamespace(id=91, chat_id=-123)
    c.get_messages.return_value = types.SimpleNamespace(id=42, chat_id=-123)
    q = dict(chat="-123", action="reply", text="test", reply_to="42", operation_id="example-operation-1")
    rpc.validate(q)
    result = await rpc.execute(c,q,db)
    assert result["status"] == "SENT" and result["message_id"]=="91"
    assert rpc.prior(db,q)["cached"]
    assert rpc.prior(db,dict(q,text="different"))["status"]=="CONFLICT"
    assert rpc.prior(db,dict(action="receipt",operation_id=q["operation_id"]))["message_id"]=="91"
    c.get_messages.return_value = None
    assert (await rpc.execute(c,q,db))["status"]=="REPLY_TARGET_NOT_FOUND"
    c.send_message.assert_awaited_once()
    draft = dict(chat="-123", action="save_draft", text="example", operation_id="example-operation-2")
    c.return_value = types.SimpleNamespace(dialogs=[types.SimpleNamespace(draft=types.SimpleNamespace(message="keep"))])
    assert (await rpc.execute(c,draft,db))["status"]=="DRAFT_NOT_EMPTY_OR_UNKNOWN"
    c.return_value = types.SimpleNamespace(dialogs=[types.SimpleNamespace(draft=None)])
    c.side_effect = [c.return_value,True]
    assert (await rpc.execute(c,draft,db))["status"]=="DRAFT_SAVED"
    q = dict(chat="-123",action="send",text="example",operation_id="example-operation-3")
    c.send_message.side_effect = TimeoutError()
    try:
        await rpc.execute(c,q,db)
    except TimeoutError:
        pass
    assert rpc.prior(db,q)["status"]=="OUTCOME_UNKNOWN"
    async def stream(*a, **kw):
        for i in [3,2,1]:
            yield types.SimpleNamespace(id=i, date=dt.datetime(2025,1,i,tzinfo=rpc.UTC),raw_text="Ø³"*500,media=None)
    c.iter_messages=stream
    result=await rpc.execute(c,dict(chat="-123",action="history",limit=1),db)
    assert result["next_before"]=="3" and result["messages"][0]["truncated"]
    c.get_me.return_value = types.SimpleNamespace(id=456, is_self=True, bot=False)
    c.send_message.side_effect = None
    c.send_message.return_value = types.SimpleNamespace(id=92, chat_id=456)
    saved = dict(action="send", chat="me", text="test", operation_id="example-operation-4")
    rpc.validate(saved)
    assert (await rpc.execute(c, saved, db))["status"] == "SENT"
    assert isinstance(c.send_message.call_args.args[0], rpc.types.InputPeerSelf)
    async def unread_stream(*args, **kwargs):
        yield types.SimpleNamespace(id=8, date=dt.datetime(2025,1,1,tzinfo=rpc.UTC),raw_text="incoming",media=None,out=False)
    c.side_effect=None
    c.return_value=types.SimpleNamespace(dialogs=[types.SimpleNamespace(read_inbox_max_id=7,unread_count=1)])
    c.iter_messages=unread_stream
    unread=await rpc.execute(c,dict(action="unread_messages",chat="me",limit=1),db)
    assert unread["messages"][0]["id"]=="8"
    for bad in [dict(q, chat="name"), dict(q, extra=True), dict(q, text="   "), dict(action="history",chat="-123",limit=21)]:
        try:
            rpc.validate(bad)
        except ValueError:
            continue
        raise AssertionError("invalid input accepted")
    print("PASS synthetic replies, drafts, conflict, receipt, timeout, history and invalid requests")
asyncio.run(run())
