#!/usr/bin/env bash
# Runs Party TTS in Prism's stand-in game (Linux): Prism's own end-to-end test starts the game with
# Prism injected and this plugin in its plugins folder, then tests/fake-game-steps.sh drives it
# (party lines to a stand-in Discord webhook: picks, cleaning, bursts, slow down, the key kept out of logs).
# Usage: tests/fake-game.sh /path/to/prism   (a Prism checkout; needs Java, Gradle, Rust, python3)
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
PRISM="$(cd "${1:?usage: tests/fake-game.sh /path/to/prism}" && pwd)"
RUN="$PRISM/tests/run.sh"
V=$(sed -n 's/.*String VERSION = "\(.*\)".*/\1/p' "$PRISM"/java/core/src/main/java/prism/core/Prism.java | head -1)
# built for the Prism in that checkout, so its version check lets it load
(cd "$PRISM/java" && gradle -q :api:jar)
mkdir -p "$HERE/libs" && cp "$PRISM/java/api/build/libs/prism-api.jar" "$HERE/libs/"
(cd "$HERE" && gradle -q jar -PprismVersion="$V")
OUT="$(mktemp -d)"; trap 'rm -rf "$OUT"' EXIT; : > "$OUT/posts"
cp "$HERE/build/libs/party-tts.jar" "$OUT/party-tts.jar"
# a stand-in Discord: webhook posts land in $OUT/posts (204), "slowme" gets one 429 first, GET answers the Test button
WEBPORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
python3 - "$WEBPORT" "$OUT/posts" >/dev/null 2>&1 <<'PY' &
import http.server, sys
slowed = set()
class H(http.server.BaseHTTPRequestHandler):
    def ok(self):
        return self.path.split("?")[0] == "/api/webhooks/123/s3cr3tT0ken"
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0)).decode()
        if not self.ok(): code, out = 401, '{"message":"Invalid Webhook Token"}'
        elif "slowme" in body and body not in slowed:
            slowed.add(body); code, out = 429, '{"retry_after": 0.4, "global": false}'
        else:
            with open(sys.argv[2], "a") as f: f.write(self.path + " " + body + "\n")
            code, out = 204, ""
        self.send_response(code); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out.encode())
    def do_GET(self):
        code, out = (200, '{"id":"123"}') if self.ok() else (401, "{}")
        self.send_response(code); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out.encode())
http.server.HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
WEB=$!; trap 'kill $WEB 2>/dev/null; rm -rf "$OUT"' EXIT
export PARTY_POSTS="$OUT/posts"
# Prism's test up to its first connection, with this plugin added and short waits, then our steps
STOP=$(grep -n 'echo "ok  connect event' "$RUN" | cut -d: -f1)
HOOK=$(grep -n 'jar cf "$W/home/plugins/hooktest.jar"' "$RUN" | head -1 | cut -d: -f1)
head -n "$STOP" "$RUN" \
  | sed -e "s#^ROOT=.*#ROOT=\"$PRISM\"#" \
        -e "${HOOK}a cp \"$OUT/party-tts.jar\" \"\$W/home/plugins/party-tts.jar\"" \
        -e "s#-Dprism.sources.stand-in=\"#-Dprism.sources.stand-in=\"discord.com=127.0.0.1:$WEBPORT,#" \
        -e "s#-Dprism.sources.http=\"127.0.0.1:\$APIPORT\"#-Dprism.sources.http=\"127.0.0.1:\$APIPORT,127.0.0.1:$WEBPORT\"#" \
        > "$OUT/run.sh"
cat "$HERE/tests/fake-game-steps.sh" >> "$OUT/run.sh"
bash "$OUT/run.sh"
