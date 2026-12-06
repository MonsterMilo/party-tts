# Party TTS

A [Prism](https://github.com/MonsterMilo/prism) plugin for a Hypixel party sitting in a Discord call
where someone is muted and types instead: it posts their party chat to a Discord channel, and a TTS
bot in the call reads it aloud.

Only one person in the party needs it (everyone sees every party chat line). It only reads lines you
already see, and sends nothing to Hypixel.

## Setup (once per Discord server, about two minutes)

1. Make a text channel for it, for example #party-tts.
2. In that channel: Edit Channel, Integrations, Webhooks, New Webhook, Copy Webhook URL.
3. In Prism: paste the link into **Discord webhook** (on the plugin's page or Sources and keys), pick
   the muted friends (`/ptts pick <name>`), and turn on **Send party chat** (or type `/ptts`).
4. TTS Bot: `/setup #party-tts`, then `/set botignore` off (it skips webhook messages otherwise).
   `/set xsaid` on makes it say who said each line.
5. Join the call and type `/ptts test`. The bot should say the test line.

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

Discord takes 5 posts in 2 seconds from a webhook: in a burst, the last post allowed takes the same
person's waiting lines with it, and a line still waiting after 15 seconds is dropped.

## Settings

- Send party chat (off)
- Discord webhook: the channel's webhook link. Prism keeps it with your keys and never logs it.
- Read (Picked members): Picked members, Everyone but me, or Everyone
- Picked members: names, comma separated
- My own lines (off): sends yours too, for when you're the muted one
- Show names (on): posts each line as the one who typed it (off: as "Party chat")
- Word list (gg=good game, ez=easy, gl=good luck, wp=well played)
- Guild chat (off)
- Toggle key (none)

Party chat leaves the game when this is on: tell your party.

## Build

```
gradle build          # build/libs/party-tts.jar, and the self test
tests/fake-game.sh /path/to/prism   # runs it in Prism's stand-in game with a stand-in Discord (Linux)
```

`libs/prism-api.jar` comes from the Prism release named in `gradle.properties`.
