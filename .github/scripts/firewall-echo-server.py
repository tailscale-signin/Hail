#!/usr/bin/env python3
"""TCP (new and persistent connections) and UDP acknowledgements for controlled fixtures."""
import socketserver
import struct
import threading


class Echo(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(2)
        try:
            while True:
                packet = b""
                while len(packet) < 8:
                    chunk = self.request.recv(8 - len(packet))
                    if not chunk:
                        return
                    packet += chunk
                value, = struct.unpack(">Q", packet)
                self.request.sendall(struct.pack(">Q", value ^ 0x5A8CF130263B))
        except (TimeoutError, ConnectionError, OSError):
            # Deny and process-death fixtures deliberately retire live sockets.
            return


class UdpEcho(socketserver.BaseRequestHandler):
    def handle(self):
        packet, sock = self.request
        if len(packet) != 8:
            return
        value, = struct.unpack(">Q", packet)
        sock.sendto(struct.pack(">Q", value ^ 0x5A8CF130263B), self.client_address)


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


if __name__ == "__main__":
    with Server(("127.0.0.1", 18765), Echo) as server, \
            socketserver.ThreadingUDPServer(("127.0.0.1", 18765), UdpEcho) as udp:
        udp.daemon_threads = True
        threading.Thread(target=udp.serve_forever, daemon=True).start()
        server.serve_forever()
