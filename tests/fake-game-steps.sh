# ---- Party TTS in the fake game
L="$W/home/logs/prism.log"; O="$W/out.txt"; C="$W/home/config"; P="$PARTY_POSTS"
posts() { grep -c "$1" "$P" || true; }
wait_post() { for _ in $(seq 1 100); do grep -q "$1" "$P" && return 0; sleep 0.1; done; fail "no webhook post like '$1': $(cat "$P")"; }
wait_for "$L" "enabled Party TTS"
# the webhook link, pasted whole on Sources and keys
key() { printf '{"keys": {"discord-webhook": "plain:%s"}}\n' "$(printf '%s' "$1" | base64 -w0)" > "$C/prism.sources.json"; sleep 1; }
key "https://discord.com/api/webhooks/123/s3cr3tT0ken"
say "/ptts status"
wait_for "$O" "§cOff§7, webhook §fset§7, reading §fnobody picked"
say "/ptts" "/ptts pick Jake"
wait_for "$O" "Party TTS §aon"
wait_for "$O" "Reading §fJake"
flag system "$(printf '%s\n' 'Party > [MVP+] Jake: rush mid https://x.com/y gg' 'Party > Bob: not picked' 'Party > [VIP] Tester: my own line' 'Guild > Jake: guild line' '[MVP+] Jake: lobby chat')"
wait_post '"content":"rush mid link good game","username":"Jake","avatar_url":"https://mc-heads.net/avatar/Jake/64","allowed_mentions":{"parse":\[\]}'
sleep 1
grep -q "not picked\|my own line\|guild line\|lobby chat" "$P" && fail "posted a line it shouldn't: $(cat "$P")"
grep -q "^/api/webhooks/123/s3cr3tT0ken " "$P" || fail "posted to the wrong address: $(head -1 "$P")"
say "/ptts status"
wait_for "$O" "§aOn§7, webhook §fset§7, reading §fJake§7, 1 sent"
echo "ok  picked member's party line cleaned and posted as them (link, word list); others, you, guild and lobby chat not"

# everyone but me, then your own lines on
say "/prism set party-tts tts.read Everyone but me"
flag system "Party > Bob: now bob counts"
wait_post '"content":"now bob counts","username":"Bob"'
say "/prism set party-tts tts.mine true"
flag system "Party > [VIP] Tester: me too"
wait_post '"content":"me too","username":"Tester"'
# a burst: 5 go at once, the rest wait for the limit and go together
N=$(wc -l < "$P")
flag system "$(for i in 1 2 3 4 5 6 7 8; do echo "Party > Jake: burst $i"; done)"
wait_post 'burst 8'
sleep 0.5
for i in 1 2 3 4 5 6 7 8; do [ "$(posts "burst $i[^0-9]")" = 1 ] || fail "burst $i not posted once: $(tail -8 "$P")"; done
grep -q 'burst [0-9]\. burst' "$P" || fail "the post at the limit didn't take the waiting lines: $(tail -8 "$P")"
[ $(( $(wc -l < "$P") - N )) -le 5 ] || fail "more than 5 posts in 2 seconds: $(tail -8 "$P")"
# Discord's slow down: waits and sends it again
flag system "Party > Jake: slowme please"
wait_post '"content":"slowme please"'
echo "ok  Everyone but me, my own lines, a burst kept to the limit (late lines joined), Discord's slow down"

say "/ptts test"
wait_for "$O" "Test sent: the TTS bot should say it"
wait_post '"content":"Prism party chat test","username":"Party chat"'
say "/ptts"
wait_for "$O" "Party TTS §coff"
flag system "Party > Jake: while off"
sleep 1
grep -q "while off" "$P" && fail "posted while off"
# a link to another site is refused, and the token is never in the log
key "https://evil.example/api/webhooks/123/s3cr3tT0ken"
say "/ptts test"
wait_for "$O" "Test failed: the key is a link to another page"
grep -q "s3cr3tT0ken" "$L" && fail "the webhook token is in the log"
echo "ok  test post, off switch, a link to another site refused, token kept out of the log"
echo "ALL PASSED"
