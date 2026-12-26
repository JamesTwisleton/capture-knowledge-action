"""The parts of Google that the machine talks to. State is files in /google/state, which the check edits."""
import base64, http.server, json, pathlib, ssl, threading, urllib.parse

STATE = pathlib.Path("/google/state")


class Google(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def answer(self, status, body=b""):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def handle_any(self):
        length = self.headers.get("Content-Length")
        sent = self.rfile.read(int(length)) if length else b""
        host, url = self.headers["Host"], urllib.parse.urlsplit(self.path)
        if host == "metadata.google.internal":
            if self.headers.get("Metadata-Flavor") != "Google":
                return self.answer(403)
            if url.path.endswith("/service-accounts/default/token"):
                return self.answer(200, b'{"access_token":"the-machines-token","expires_in":3599}')
            file = STATE / "metadata" / url.path.rsplit("/", 1)[1]
            return self.answer(200, file.read_bytes()) if file.exists() else self.answer(404)
        if self.headers.get("Authorization") != "Bearer the-machines-token":
            return self.answer(401)
        if (STATE / "broken" / host).exists():
            return self.answer(403)
        if host == "secretmanager.googleapis.com":
            file = STATE / "secrets" / url.path.split("/")[5]
            if (STATE / "broken" / file.name).exists():
                return self.answer(503)
            if not file.exists():
                return self.answer(404)
            return self.answer(200, json.dumps({"payload": {"data": base64.b64encode(file.read_bytes()).decode()}}).encode())
        if host == "storage.googleapis.com" and url.path == "/upload/storage/v1/b/made-up-bucket/o" and self.command == "POST":
            query = urllib.parse.parse_qs(url.query)
            assert query["uploadType"] == ["media"]
            (STATE / "bucket" / query["name"][0]).write_bytes(sent)
            return self.answer(200, b"{}")
        if host == "monitoring.googleapis.com" and url.path == "/v3/projects/made-up/timeSeries" and self.command == "POST":
            (STATE / "reports").open("a").write(json.dumps(json.loads(sent)) + "\n")
            return self.answer(200, b"{}")
        self.answer(400)

    do_GET = do_POST = handle_any


for folder in ("metadata", "secrets", "broken", "bucket"):
    (STATE / folder).mkdir(parents=True, exist_ok=True)
secure = http.server.ThreadingHTTPServer(("169.254.169.254", 443), Google)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain("/google/cert.pem", "/google/key.pem")
secure.socket = context.wrap_socket(secure.socket, server_side=True)
threading.Thread(target=secure.serve_forever, daemon=True).start()
http.server.ThreadingHTTPServer(("169.254.169.254", 80), Google).serve_forever()
