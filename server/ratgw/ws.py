"""Just enough WebSocket (RFC 6455) for a gateway's connection: whole text messages, pings, a size limit. No extensions."""
import base64, hashlib, os, struct, threading

MAX = 256 * 1024


class Closed(Exception):
    pass


def accept(key):
    return base64.b64encode(hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()


class Ws:
    def __init__(self, rfile, sock, client=False):
        self.r, self.s, self.client, self.lock = rfile, sock, client, threading.Lock()

    def _read(self, n):
        b = b""
        while len(b) < n:
            x = self.r.read(n - len(b))
            if not x:
                raise Closed()
            b += x
        return b

    def recv(self):
        """One message: text, or None for a ping or pong."""
        data = b""
        while True:
            a, b = self._read(2)
            fin, op, masked, n = a & 0x80, a & 15, b & 0x80, b & 127
            if a & 0x70 or bool(masked) == self.client:
                raise Closed()
            if n == 126:
                n = struct.unpack(">H", self._read(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._read(8))[0]
            if n + len(data) > MAX or (op >= 8 and (n > 125 or not fin)):
                raise Closed()
            mask = self._read(4) if masked else None
            p = self._read(n)
            if mask and n:
                k = (mask * (n // 4 + 1))[:n]
                p = (int.from_bytes(p, "big") ^ int.from_bytes(k, "big")).to_bytes(n, "big")
            if op == 8:
                raise Closed()
            if op == 9:
                self.send(p, 10)
                return None
            if op == 10:
                return None
            if op not in (0, 1) or (op == 0) != bool(data):
                raise Closed()
            data += p
            if fin:
                try:
                    return data.decode("utf-8")
                except UnicodeDecodeError:
                    raise Closed()

    def send(self, data, op=1):
        if isinstance(data, str):
            data = data.encode()
        n = len(data)
        m = 0x80 if self.client else 0
        head = bytes([0x80 | op]) + (bytes([m | n]) if n < 126 else bytes([m | 126]) + struct.pack(">H", n) if n < 65536 else bytes([m | 127]) + struct.pack(">Q", n))
        if self.client:
            k = os.urandom(4)
            data = k + bytes(c ^ k[i % 4] for i, c in enumerate(data))
        with self.lock:                  # a ping's answer and a command can be sent at the same moment
            self.s.sendall(head + data)
