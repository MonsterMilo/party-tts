# Party TTS

A [Prism](https://github.com/MonsterMilo/prism) plugin for a Hypixel party sitting in a Discord call
where someone is muted and types instead: it posts their party chat to a Discord channel, and a TTS
bot in the call reads it aloud.

Only one person in the party needs it (everyone sees every party chat line). It only reads lines you
already see, and sends nothing to Hypixel.

## Install

1. Prism 1.0.0 or newer.
2. Download `party-tts.jar` from the [latest release](https://github.com/MonsterMilo/party-tts/releases/latest)
   and put it in Prism's plugins folder (or add it from the Prism app).
3. Turn it on in Prism's menu (plugins you add by hand start off).

## Setup (once per Discord server, about two minutes)

1. Make a text channel for it, for example #party-tts.
2. In that channel: Edit Channel, Integrations, Webhooks, New Webhook, Copy Webhook URL (a
   `https://discord.com/api/webhooks/...` link).
3. In Prism: paste the link into **Discord webhook** (on the plugin's page or Sources and keys), pick
   the muted friends under **Picked members** (your party, from Hypixel; or `/ptts pick <name>`), and turn on **Send party chat** (or type `/ptts`).
4. TTS Bot: `/setup #party-tts`, then `/set botignore` off (it skips webhook messages otherwise).
   `/set xsaid` on makes it say who said each line.
5. Join the call, have TTS Bot join it (`/join`: it doesn't join by itself for a webhook's message), and
   type `/ptts test`. The bot should say the test line.

Only one person in the party should send, or each line is read twice.

## Use

| Command | What it does |
|---|---|
| `/ptts` | Turns sending on or off (also a key you can set) |
| `/ptts pick <name>`, `/ptts unpick <name>` | Chooses whose lines are read |
| `/ptts test` | Posts a test line |
| `/ptts status` | Whether it's on, who is read, how many were sent, the last error |

`/pcd` works too.

## What gets posted

`Party > [MVP+] Jake: rush mid they have no bed` is posted as **Jake** (with his head) saying
`rush mid they have no bed`. Before posting: links become "link", long runs of one letter are cut
("gggggg" to "ggg"), words from the word list are swapped (gg = good game), and lines over 200
characters are cut. Nobody gets pinged.

Discord takes 5 posts in 2 seconds from a webhook, and about 30 a minute in one channel: in a burst,
the last post allowed takes the same person's waiting lines with it, and a line still waiting after 15
seconds is dropped. A name Discord won't show as a webhook's (one with "discord" or "clyde" in it) is
posted as "Party chat" with the name before the words.

If Discord says the webhook doesn't exist any more, sending stops and says so once. Paste a new link
and run `/ptts test` to start again.

## Settings

- Send party chat (off)
- Discord webhook: the channel's webhook link. Prism keeps it with your keys and never logs it.
- Read (Picked members): Picked members, Everyone but me, or Everyone (you included)
- Picked members: your party members (from Hypixel's Mod API, no chat command): click to pick
- My own lines (off): with Picked members, sends yours too, for when you're the muted one
- Show names (on): posts each line as the one who typed it (off: as "Party chat")
- Word list (gg=good game, ez=easy, gl=good luck, wp=well played)
- Guild chat (off): guild and officer chat too
- Prism's messages (off): lines your Prism sent for you (Auto Dodge's "Dodging party of 2", cheat flags, game stats...). Only your own Prism's: a friend's Prism lines look typed
- Toggle key (none)

Party chat (and guild chat, if that's on) leaves the game when this is on: tell your party.

## Build

```
curl -fsSL -o libs/prism-api.jar https://github.com/MonsterMilo/prism/releases/download/v1.0.0/prism-api.jar
gradle build          # build/libs/party-tts.jar, and the self test
tests/fake-game.sh /path/to/prism   # runs it in Prism's stand-in game with a stand-in Discord (Linux)
```

`libs/prism-api.jar` comes from the Prism release named in `gradle.properties`.
