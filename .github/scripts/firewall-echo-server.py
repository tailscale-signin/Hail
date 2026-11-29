#!/usr/bin/env python3
"""TCP acknowledgements used only by the disposable Android firewall test fixture."""
import socketserver
import struct


class Echo(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(2)
        packet = b""
        while len(packet) < 8:
            chunk = self.request.recv(8 - len(packet))
            if not chunk:
                return
            packet += chunk
        value, = struct.unpack(">Q", packet)
        self.request.sendall(struct.pack(">Q", value ^ 0x5A8CF130263B))


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


if __name__ == "__main__":
    with Server(("127.0.0.1", 18765), Echo) as server:
        server.serve_forever()
