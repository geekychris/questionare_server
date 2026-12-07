#!/usr/bin/env python3
"""A tiny SMTP catcher for local runs (Mailpit stands in for it in the lab): accepts mail without TLS or login and
writes each message to <dir>/<n>.eml. Use with QUESTIONNAIRE_MAIL_HOST=127.0.0.1 QUESTIONNAIRE_MAIL_PORT=<port> QUESTIONNAIRE_MAIL_TLS=none.

    python3 scripts/smtp-sink.py 2525 /tmp/mail
"""
import os
import socketserver
import sys


class Handler(socketserver.StreamRequestHandler):
    def reply(self, text):
        self.wfile.write((text + "\r\n").encode())

    def handle(self):
        self.reply("220 sink ready")
        rcpts, data = [], None
        while True:
            line = self.rfile.readline()
            if not line:
                return
            cmd = line.decode("latin-1").strip()
            up = cmd.upper()
            if up.startswith(("EHLO", "HELO")):
                self.reply("250 sink")
            elif up.startswith("MAIL FROM"):
                rcpts = []
                self.reply("250 ok")
            elif up.startswith("RCPT TO"):
                rcpts.append(cmd[8:])
                self.reply("250 ok")
            elif up == "DATA":
                self.reply("354 end with .")
                lines = []
                while True:
                    l = self.rfile.readline().decode("utf-8", "replace")
                    if l.rstrip("\r\n") == ".":
                        break
                    lines.append(l[1:] if l.startswith("..") else l)
                n = len(os.listdir(self.server.out)) + 1
                with open(os.path.join(self.server.out, f"{n}.eml"), "w", encoding="utf-8") as f:
                    f.write(f"X-Rcpt: {' '.join(rcpts)}\r\n" + "".join(lines))
                self.reply("250 queued")
            elif up == "RSET":
                self.reply("250 ok")
            elif up == "QUIT":
                self.reply("221 bye")
                return
            else:
                self.reply("250 ok")


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True


if __name__ == "__main__":
    port, out = int(sys.argv[1]), sys.argv[2]
    os.makedirs(out, exist_ok=True)
    srv = Server(("127.0.0.1", port), Handler)
    srv.out = out
    srv.serve_forever()
