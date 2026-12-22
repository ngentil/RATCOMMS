"""An AI asking for outputs (item 57 round B), against the gateway's real code and against the pretend gateway: what's allowed works, everything else is refused, and it's all in the log.
Run: python3 server/tests/test_control.py (needs what test_gateway.py needs)."""
import json, os, re, subprocess, sys, time, unittest
here = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [here, os.path.dirname(here)]
from test_server import Site, until
from test_gateway import GitHub, Sim
from ratgw import control, pretend
from ratgw.db import h


class Common:
    """The same checks for the real gateway's code and the pretend one, so neither can drift from the other."""
    LIGHT, GATE = (2, 2), (2, 1)

    def setUp(self):
        self.x = x = Site()
        self.site, self.gk = x.db.add_site("Site")
        for n, c in (("Asker", 0), ("Claude", 1)):
            x.db.q("INSERT INTO ais(name,key,site,control,made) VALUES(?,?,?,?,0)", n, h("ai_" + n), self.site, c)
        self.phone, self.thief = pretend.Phone(), pretend.Phone()
        self.start()
        until(lambda: x.db.site(self.site)["status"])

    def tearDown(self):
        self.finish()
        self.x.end()

    def call(self, name, key="ai_Claude", **a):
        r = self.x.ask("POST", "/mcp", json.dumps({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": a}}), Authorization="Bearer " + key)
        r = json.loads(r.text)
        return r["result"].get("structuredContent") or r["result"]["content"][0]["text"] if "result" in r else r["error"]["message"]

    def switch(self, bo, on=True, key="ai_Claude"):
        return self.call("switch_output", key, board=bo[0], output=bo[1], on=on)

    def tools(self, key):
        r = self.x.ask("POST", "/mcp", '{"jsonrpc":"2.0","id":1,"method":"tools/list"}', Authorization="Bearer " + key)
        return {t["name"] for t in json.loads(r.text)["result"]["tools"]}

    def log(self):
        return [r["text"] for r in self.x.db.recent(self.site, 200, kinds=["control"])]

    def question(self, phone=None):
        return until(lambda: self.owner("/owner/ask", phone=phone)[1]["ask"])

    def owner(self, path, body=None, phone=None):
        return (phone or self.phone).ask("127.0.0.1", self.x.port, self.x.fp, path, body)

    def slowly(self, bo, on=True):
        """Asks in the background, since the answer waits for the owner."""
        import threading
        out = []
        t = threading.Thread(target=lambda: out.append(self.switch(bo, on)), daemon=True)
        t.start()
        return lambda: (t.join(40), out[0])[1]

    def test_it(self):
        x = self.x
        # Off until it's turned on at the site: refused by the gateway itself, and logged.
        self.assertEqual(self.tools("ai_Asker"), {"site_status", "site_faults", "recent_events"})
        self.assertIn("switch_output", self.tools("ai_Claude"))
        self.assertIn("can't use it", self.switch(self.LIGHT, key="ai_Asker"))
        self.assertFalse(self.call("list_controls")["control_is_on_at_the_site"])
        r = self.switch(self.LIGHT)
        self.assertFalse(r["done"])
        self.assertIn("turned off at the site", r["result"])
        self.assertFalse(self.lit())
        self.turn_on()
        until(lambda: self.call("list_controls")["control_is_on_at_the_site"])
        o = self.call("list_controls")["outputs"]
        self.assertEqual({(q["board"], q["output"]): q["needs_the_owners_yes"] for q in o}, {self.GATE: True, self.LIGHT: False})
        # A light: straight away, and only "done" because the board said so.
        r = self.switch(self.LIGHT)
        self.assertEqual((r["done"], r["result"]), (True, "done"))
        self.assertTrue(self.lit())
        self.assertTrue(self.switch(self.LIGHT, False)["done"])
        # Not on the list.
        r = self.switch(self.OTHER)
        self.assertFalse(r["done"])
        self.assertIn("isn't on the site's list", r["result"])
        # The gate: the owner is asked, sees exactly what it is, and says yes.
        go = self.slowly(self.GATE)
        q = self.question()
        self.assertEqual((q["who"], q["name"], q["on"], q["gateway"]), ("Claude", "Gate motor", True, "0000c001"))
        self.assertFalse(self.open())
        code, a = self.phone.answer("127.0.0.1", x.port, x.fp, q, True)
        self.assertEqual((code, a["done"]), (200, True))
        self.assertTrue(go()["done"])
        self.assertTrue(self.open())
        # The same yes again: that question is over.
        self.assertEqual(self.phone.answer("127.0.0.1", x.port, x.fp, q, True)[0], 409)
        self.shut()
        # No.
        go = self.slowly(self.GATE)
        self.phone.answer("127.0.0.1", x.port, x.fp, self.question(), False)
        self.assertIn("owner said no", go()["result"])
        # Fake yeses: another phone's, one for something else, and yesterday's. The server passes them all on; the gateway refuses.
        go = self.slowly(self.GATE)
        q2 = self.question()
        for sig in (self.thief.sign(self.text(q2)), self.phone.sign(self.text(dict(q2, on=False))), self.phone.sign(self.text(dict(q2, name="Lights"))), self.phone.sign(self.text(q)), "00" * 40):
            x.s.hub.get(self.site).send({"t": "yes", "id": q2["id"], "yes": True, "sig": sig})
        until(lambda: sum("wasn't from the owner's phone" in t for t in self.log()) == 5)
        self.assertFalse(self.open())
        # A phone that isn't set up can't even see the question.
        self.assertEqual(self.owner("/owner/ask", phone=self.thief)[0], 401)
        # The connection drops while it's waiting: nothing is left to run, on either side.
        x.s.hub.get(self.site).close()
        self.assertIn("dropped", go()["result"])
        until(lambda: x.s.hub.get(self.site), 20)
        time.sleep(0.5)
        self.assertIsNone(self.owner("/owner/ask")[1]["ask"])
        x.s.hub.get(self.site).send({"t": "yes", "id": q2["id"], "yes": True, "sig": self.phone.sign(self.text(q2))})
        time.sleep(1)
        self.assertFalse(self.open())
        # A hacked server that has the real connection: unsigned, changed, repeated and old commands.
        link, kh = x.s.hub.get(self.site), x.db.site(self.site)["key"]
        n = int(x.db.meta("cmd%d" % self.site)) + 1000
        def send(resign=True, **k):
            c = {"t": "cmd", "id": "x%d" % time.monotonic_ns(), "n": n, "exp": int(time.time()) + 10, "board": self.LIGHT[0], "output": self.LIGHT[1], "on": True, "who": "Mallory", "board_name": self.names()[0], "name": "Lights"}
            c["mac"] = control.sign(kh, c)
            c.update(k)
            if resign:
                c["mac"] = control.sign(kh, c)
            before = len(self.log())
            link.send(c)
            until(lambda: len(self.log()) > before)
            return self.log()[0]
        self.assertIn("wasn't signed", send(False, mac=""))
        self.assertIn("wasn't signed", send(False, output=9))
        self.assertIn("came too late", send(exp=int(time.time()) - 30))
        self.assertIn("sent again", send())                                   # the late one used that number up
        n += 1
        self.assertIn("isn't on the site's list", send(name="Gate motor"))     # the light's number with the gate's name
        self.assertFalse(self.lit() or self.open())
        self.assertIn("Mallory", self.log()[0])
        x.db.meta("cmd%d" % self.site, str(n + 5))
        # Turned off again at the site.
        self.turn_off()
        until(lambda: not self.call("list_controls")["control_is_on_at_the_site"])
        self.assertIn("turned off at the site", self.switch(self.LIGHT)["result"])
        self.assertEqual(self.owner("/owner/ask")[0], 401)
        # Every one of them is in the log, with who asked.
        l = "\n".join(self.log())
        for w in ("Claude asked for Lights on", "done", "Claude asked for Gate motor on", "waiting for the owner", "the owner said no"):
            self.assertIn(w, l)

    def text(self, q):
        return pretend.yes_canon(q["gateway"], q["nonce"], q["board"], q["name"], q["on"], q["who"])


class TheRealOne(Common, unittest.TestCase):
    OTHER = (1, 1)

    @classmethod
    def setUpClass(cls):
        cls.gh = GitHub()
        Sim.build(cls.gh)

    def start(self):
        s = self.s = Sim(self.gh)
        s({"cmd": "gw_dest", "do": "add", "kind": "server", "to": "https://127.0.0.1:%d" % self.x.port, "secret": self.gk})
        until(lambda: s.dest()["state"] == "confirm")
        s({"cmd": "gw_dest", "do": "confirm", "id": 0, "fp": self.x.fp})

    def finish(self):
        self.s.kill()

    def turn_on(self):
        r = self.s({"cmd": "gw_control", "on": True, "items": [{"node": "000000b2", "ch": 1, "ask": False}, {"node": "000000b2", "ch": 2, "ask": False}],
                    "owner": {"name": "Owner's phone", "pub": self.phone.point, "token": self.phone.token_hash}})
        self.assertTrue(r["items"][0]["ask"])          # a gate asks, whatever was ticked

    def turn_off(self):
        self.s({"cmd": "gw_control", "on": False})

    def names(self):
        return ("Front RX",)

    def lit(self):
        return bool(self.s("status")["outs"] & 2)

    def open(self):
        return bool(self.s("status")["outs"] & 1)

    def shut(self):
        go = self.slowly(self.GATE, False)
        self.phone.answer("127.0.0.1", self.x.port, self.x.fp, self.question(), True)
        self.assertTrue(go()["done"])

    def test_only_what_the_board_says(self):
        """The TX and the RX have the last word, and silence is never "done"."""
        self.turn_on()
        until(lambda: self.call("list_controls")["control_is_on_at_the_site"])
        for code, words in ((1, "isn't turned on at the TX"), (2, "may or may not"), (3, "can't be controlled"), (4, "rule or interlock"), (6, "switches itself off")):
            self.s("tx %d" % code)
            r = self.switch(self.LIGHT)
            self.assertFalse(r["done"])
            self.assertIn(words, r["result"])
        self.s("tx -1")
        n = self.s("status")["asked"]
        r = self.switch(self.LIGHT)
        self.assertFalse(r["done"])
        self.assertIn("may or may not", r["result"])
        self.assertLessEqual(self.s("status")["asked"] - n, 5)
        self.s("tx 0")
        time.sleep(2)
        self.assertFalse(self.lit())                    # the TX is back: nothing was waiting for it
        # No answer from the owner is a no, after 60 seconds.
        go = self.slowly(self.GATE)
        q = self.question()
        self.s("skip 61")
        self.assertIn("didn't answer in time", go()["result"])
        self.x.s.hub.get(self.site).send({"t": "yes", "id": q["id"], "yes": True, "sig": self.phone.sign(self.text(q))})
        time.sleep(1)
        self.assertFalse(self.open())
        # Settings, the owner's phone and the numbers all survive a power cut.
        flash = self.s.kill()
        self.s = Sim(self.gh, flash)
        until(lambda: self.x.s.hub.get(self.site) and self.call("list_controls")["control_is_on_at_the_site"], 20)
        self.assertEqual(self.s({"cmd": "gw_control"})["owners"], ["Owner's phone"])
        self.s({"cmd": "gw_control", "owner_remove": "Owner's phone"})
        self.assertIn("no phone is set up", self.switch(self.GATE)["result"])


class ThePretendOne(Common, unittest.TestCase):
    LIGHT, GATE, OTHER = (3, 1), (2, 1), (3, 2)

    def start(self):
        self.g = pretend.Pretend()
        self.keep()

    def keep(self):
        import threading
        def go():
            while not self.x.stop.is_set():
                try:
                    self.g.run_once("127.0.0.1", self.x.port, self.gk, self.x.fp, self.x.stop)
                except Exception:
                    pass
                time.sleep(0.3)
        threading.Thread(target=go, daemon=True).start()

    def finish(self):
        pass

    def turn_on(self):
        self.g.control_on, self.g.phones = True, (self.phone,)
        self.g.changes += 1

    def turn_off(self):
        self.g.control_on = False
        self.g.changes += 1

    def names(self):
        return ("Workshop RX",)

    def lit(self):
        return (3, "Lights") in self.g.on

    def open(self):
        return (2, "Gate motor") in self.g.on

    def shut(self):
        self.g.press(2, "Gate motor", False)


if __name__ == "__main__":
    unittest.main(verbosity=1, warnings="ignore")
