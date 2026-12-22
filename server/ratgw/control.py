"""Passing on what an AI asks to have switched (item 57 round B). This server decides nothing: the gateway does, from its own list, and for gates,
doors and locks only with a signature from the owner's phone that neither this server nor the AI can make. Nothing is ever kept for later."""
import hashlib, hmac, json, re, secrets, threading, time
from .db import text

CMD_S, YES_S = 10, 60


def line(s):
    return "".join(" " if ord(c) < 32 or ord(c) == 127 else c for c in s)


def canon(c):
    return "RatGW command v1\n%s\n%d\n%d\n%d\n%d\n%s\n%s\n%s\n%s\n" % (line(c["id"]), c["n"], c["exp"], c["board"], c["output"], "on" if c["on"] else "off", line(c["who"]), line(c["board_name"]), line(c["name"]))


def sign(key_hash_hex, c):
    return hmac.new(bytes.fromhex(key_hash_hex), canon(c).encode(), hashlib.sha256).hexdigest()


class Control:
    def __init__(self, server):
        self.s, self.lock = server, threading.Condition()
        self.asked = {}      # id -> what was asked, and how it went
        self.owners = {}     # site -> hashes of the tokens the owner's phones show
        server.control = self

    # ---------- the AI's side ----------
    def tools(self, who):
        from .mcp import tool
        if not who["control"]:
            return []
        act = {"readOnlyHint": False, "destructiveHint": True, "idempotentHint": False, "openWorldHint": True}
        return [
            tool("list_controls", "What can be switched", "The outputs this site allows to be switched, and which of them need the owner's yes on their phone each time. The list is kept at the site and can't be changed from here."),
            tool("switch_output", "Switch an output", "Asks the site's gateway to switch one output from list_controls. Real things move: only use it when the person has asked for exactly this. Some need the owner to say yes on their "
                 "phone within 60 seconds. It only worked if the answer says done: true, which means the board itself confirmed it. Never say it worked otherwise.", {
                     "board": {"type": "integer", "description": "The board's number, from list_controls."}, "output": {"type": "integer", "description": "The output's number, from list_controls."},
                     "on": {"type": "boolean", "description": "true to switch it on, false for off. A gate's button only takes true: it's one press."}}, ("board", "output", "on"), act),
            tool("check_request", "How a request went", "How a switch_output that was waiting for the owner went.", {"request": {"type": "string", "description": "The request switch_output gave."}}, ("request",))]

    def do(self, name, who, a):
        return {"list_controls": self.listing, "switch_output": self.switch, "check_request": self.check}[name](who, a)

    def head(self, who):
        from .mcp import Bad
        o, s, st = self.s.mcp.head(who)
        c = (st or {}).get("control") or {"on": False, "outputs": []}
        if not who["control"]:
            raise Bad("This login can only ask.")
        return o, s, c

    def listing(self, who, a):
        o, s, c = self.head(who)
        o["control_is_on_at_the_site"] = c["on"]
        o["outputs"] = [{"board": x["board"], "output": x["output"], "board_name": x["board_name"], "name": x["name"], "needs_the_owners_yes": x["ask"]} for x in c["outputs"]]
        if not c["on"]:
            o["how"] = "Control is off. The installer turns it on in the Ratcomms app, at the site. It can't be turned on from here."
        return o

    def switch(self, who, a):
        from .mcp import Bad
        b, n, on = a.get("board"), a.get("output"), a.get("on")
        if type(b) is not int or type(n) is not int or type(on) is not bool:
            raise Bad("board and output are numbers from list_controls, and on is true or false.")
        o, s, c = self.head(who)
        x = next((x for x in c["outputs"] if x["board"] == b and x["output"] == n), {"board_name": "", "name": ""})
        link = self.s.hub.get(s["id"])
        if not link:
            raise Bad("Not done: the gateway isn't connected. Nothing was kept to run later.")
        now = time.time()
        with self.lock:
            for k in [k for k, v in self.asked.items() if now - v["at"] > 3600]:
                del self.asked[k]
            if len([1 for v in self.asked.values() if v["ai"] == who["id"] and now - v["at"] < 60]) >= 10:
                raise Bad("Not done: that's ten requests in a minute. Wait a little.")
            last = int(self.s.db.meta("cmd%d" % s["id"]) or 0)
            num = max(last + 1, int(now))                    # always up, even if the data file is put back from a backup
            self.s.db.meta("cmd%d" % s["id"], str(num))
            i = secrets.token_hex(8)
            r = self.asked[i] = {"at": now, "ai": who["id"], "site": s["id"], "state": "sent", "what": "%s %s at %s" % (x["name"] or "output %d" % n, "on" if on else "off", x["board_name"] or "board %d" % b), "text": "", "ok": False, "ask": None}
        # Even one that isn't on the list goes to the gateway: it's the gateway that refuses, and writes down who tried.
        cmd = {"t": "cmd", "id": i, "n": num, "exp": int(now) + CMD_S, "board": b, "output": n, "on": on, "who": line(who["name"])[:40], "board_name": x["board_name"], "name": x["name"]}
        cmd["mac"] = sign(s["key"], cmd)
        try:
            link.send(cmd)
        except OSError:
            r.update(state="over", text="not done: the connection dropped")
        self.wait(r, 8, ("sent",))
        if r["state"] == "asked":
            self.wait(r, 20, ("asked",))                     # a quick yes is answered here; a slow one through check_request
        return self.say(i, r)

    def wait(self, r, s, states):
        end = time.time() + s
        with self.lock:
            while r["state"] in states and time.time() < end:
                self.lock.wait(end - time.time() if end > time.time() else 0)

    def say(self, i, r):
        o = {"request": i, "asked_for": r["what"], "done": r["ok"]}
        if r["state"] == "asked" and time.time() - r["at"] < YES_S + 5:
            o["waiting"] = "The owner is being asked on their phone. It has NOT happened. They have %d seconds left; no answer means no. Use check_request." % max(0, int(YES_S - (time.time() - r["at"])))
        elif r["state"] in ("sent", "asked"):
            o["result"] = "No answer came back, so it may or may not have happened. Look at site_status and recent_events before saying anything."
        else:
            o["result"] = r["text"]
        return o

    def check(self, who, a):
        from .mcp import Bad
        with self.lock:
            r = self.asked.get(a.get("request")) if isinstance(a.get("request"), str) else None
        if not r or r["ai"] != who["id"]:
            raise Bad("There's no request like that.")
        return self.say(a["request"], r)

    # ---------- the gateway's side ----------
    def from_gateway(self, link, o):
        with self.lock:
            r = self.asked.get(o.get("id")) if isinstance(o.get("id"), str) else None
            if not r or r["site"] != link.site:
                return
            if o["t"] == "result" and r["state"] != "over":
                r.update(state="over", ok=o.get("ok") is True, text=text(o.get("text"), 200), ask=None)
            elif o["t"] == "ask" and r["state"] == "sent" and isinstance(o.get("ask"), dict):
                r.update(state="asked", ask={k: v for k, v in o["ask"].items() if isinstance(v, (str, bool, int)) and len(str(v)) < 300}, asked_at=time.time())
            self.lock.notify_all()

    def set_owners(self, site, tokens):
        self.owners[site] = {t for t in tokens if isinstance(t, str) and re.fullmatch("[0-9a-f]{64}", t)} if isinstance(tokens, list) else set()

    def gone(self, link):
        """The gateway's connection dropped: it has thrown away whatever was open, and so does this."""
        with self.lock:
            for r in self.asked.values():
                if r["site"] == link.site and r["state"] in ("sent", "asked"):
                    r.update(state="over", ask=None, text="not done: the connection to the site dropped" if r["state"] == "asked" else "the connection to the site dropped, so it may or may not have happened")
            self.lock.notify_all()

    # ---------- the owner's phone ----------
    def http(self, r, path, body):
        """The app looks here while it's open. The token only lets it see its own site's question and pass an answer on: the gateway checks the signature."""
        a = r.headers.get("Authorization") or ""
        t = hashlib.sha256(a[7:].encode()).hexdigest() if a.startswith("Bearer ") and len(a) < 200 else ""
        site = next((s for s, ts in list(self.owners.items()) if t in ts), None)
        j = lambda code, o: r.out(code, json.dumps(o, ensure_ascii=False), "application/json")
        if site is None:
            return j(401, {"error": "This phone isn't set up for a site here, or control is off."})
        if path == "/owner/ask" and body is None:
            with self.lock:
                q = next((x for x in self.asked.values() if x["site"] == site and x["state"] == "asked" and x["ask"] and time.time() - x["asked_at"] < YES_S), None)
                return j(200, {"ask": dict(q["ask"], seconds=int(YES_S - (time.time() - q["asked_at"]))) if q else None})
        if path == "/owner/answer" and body is not None:
            try:
                o = json.loads(body)
                i, yes, sig = o["id"], o["yes"] is True, o.get("sig") or ""
            except (ValueError, KeyError, TypeError, RecursionError):
                return j(400, {"error": "That answer didn't make sense."})
            with self.lock:
                q = self.asked.get(i) if isinstance(i, str) else None
            link = self.s.hub.get(site)
            if not q or q["site"] != site or q["state"] != "asked" or not link or (yes and not (isinstance(sig, str) and re.fullmatch("[0-9a-f]{16,160}", sig))):
                return j(409, {"error": "That question is over."})
            link.send({"t": "yes", "id": i, "yes": yes, "sig": sig if yes else ""})
            self.wait(q, 8, ("asked",))
            return j(200, {"done": q["ok"], "text": q["text"] or "No answer from the site yet."})
        return j(404, {})


def make(server):
    return Control(server)
