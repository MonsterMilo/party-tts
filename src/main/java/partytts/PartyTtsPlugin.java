package partytts;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.KeyEvent;
import prism.api.game.LocalPlayer;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.source.Reply;
import prism.api.source.Source;

/**
 * Party TTS: posts chosen party members' Hypixel party chat to a Discord webhook, for a TTS bot in the
 * party's call to read aloud (for friends who are muted and type instead). Only reads lines you already
 * see; sends nothing to Hypixel. The webhook link is a key on Prism's Sources and keys page, so this
 * plugin never holds it. Chat handlers run on the client thread; posting runs on a thread of its own.
 */
public final class PartyTtsPlugin implements Plugin {
    static final String PICKED = "Picked members", ALL_BUT_ME = "Everyone but me", EVERYONE = "Everyone";
    private static final String HOOK = "/api/webhooks/{key}";

    private PluginContext ctx;
    private Source webhook;
    private Setting<Boolean> send, mine, names, guild;
    private Setting<String> read, picked, words;
    private Setting<Integer> toggleKey;
    private final Outbox outbox = new Outbox();
    private volatile Thread poster;
    private volatile String lastError;
    private volatile int posted;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        webhook = ctx.sources().source("discord-webhook", "Discord webhook", "Party TTS posts party chat here", "discord.com")
                .key("{key}").test(HOOK);
        Section s = ctx.settings().section("tts", "Party TTS")
                .describe("Party chat leaves the game: tell your party. One person in the party sends.");
        send = s.toggle("send", "Send party chat", false).describe("Posts party chat to your Discord channel");
        s.source(webhook);
        read = s.choice("read", "Read", PICKED, PICKED, ALL_BUT_ME, EVERYONE).describe("Whose lines are sent").needs(send);
        picked = s.text("picked", "Picked members", "").describe("Names, comma separated (/ptts pick <name>)").needs(send);
        mine = s.toggle("mine", "My own lines", false).describe("Sends yours too, for when you're the muted one").needs(send);
        names = s.toggle("names", "Show names", true).describe("Posts each line as the one who typed it").needs(send);
        words = s.text("words", "Word list", "gg=good game, ez=easy, gl=good luck, wp=well played")
                .describe("Words to say differently, like gg=good game").needs(send);
        guild = s.toggle("guild", "Guild chat", false).describe("Sends guild chat too").needs(send);
        toggleKey = s.key("key", "Toggle key", 0).describe("Turns sending off and on");

        ctx.commands().register(Command.builder("ptts").alias("pcd")
                .description("Party chat to your Discord call")
                .usage("[pick <name> | unpick <name> | test | status]")
                .executes(this::command)
                .build());
        ctx.events().on(ChatReceiveEvent.class, this::chat);
        ctx.events().on(KeyEvent.class, e -> {
            if (e.pressed() && toggleKey.get() != 0 && e.key() == toggleKey.get()) toggle();
        });
        Thread t = new Thread(this::postLoop, "Party TTS");
        t.setDaemon(true);
        poster = t;
        t.start();
    }

    @Override
    public void onDisable() {
        Thread t = poster;
        poster = null;
        if (t != null) t.interrupt();
    }

    // ------------------------------------------------------------------ party chat

    private void chat(ChatReceiveEvent e) {
        if (!send.get() || e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        Lines.Said said = Lines.parse(e.message(), guild.get());
        if (said == null || !wanted(said.name)) return;
        String text = Lines.clean(said.words, Lines.wordList(words.get()));
        if (text == null) return;
        outbox.add(names.get() ? said.name : null, text, System.currentTimeMillis());
    }

    private boolean wanted(String name) {
        boolean me = isMe(name);
        if (me) return mine.get();
        if (EVERYONE.equals(read.get()) || ALL_BUT_ME.equals(read.get())) return true;
        for (String p : pickedNames()) if (p.equalsIgnoreCase(name)) return true;
        return false;
    }

    private boolean isMe(String name) {
        LocalPlayer me = ctx.game().player();
        return me != null && (name.equalsIgnoreCase(me.name()) || name.equalsIgnoreCase(stripped(me.shownName())));
    }

    private static String stripped(String s) { return s == null ? "" : s.replaceAll("§.", ""); }

    private Set<String> pickedNames() {
        Set<String> out = new LinkedHashSet<>();
        for (String n : picked.get().split(",")) if (!n.trim().isEmpty()) out.add(n.trim());
        return out;
    }

    // ------------------------------------------------------------------ posting (own thread)

    private void postLoop() {
        while (poster == Thread.currentThread()) {
            try {
                long now = System.currentTimeMillis();
                Outbox.Post p = outbox.next(now);
                if (p == null) {
                    outbox.await(Math.min(outbox.waitMs(now), 1000));
                    continue;
                }
                Reply r = webhook.post(HOOK, Lines.post(p.name, p.words)).get(15, TimeUnit.SECONDS);
                if (r.ok()) {
                    posted++;
                    lastError = null;
                } else if (r.status() == 429) {
                    outbox.retry(p, retryAfter(r), System.currentTimeMillis());
                } else {
                    lastError = r.status() == 0 ? r.error() : "Discord said " + r.status() + (r.status() == 404 ? " (is the webhook deleted?)" : "");
                    ctx.log().warn("posting failed: " + lastError);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                lastError = String.valueOf(e.getMessage());
                ctx.log().warn("posting failed: " + e);
            }
        }
    }

    /** How long Discord asked to wait (ms): Retry-After, else retry_after in the body, else a second. */
    static long retryAfter(Reply r) {
        try {
            String h = r.header("Retry-After");
            if (h != null) return (long) (Double.parseDouble(h.trim()) * 1000);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"retry_after\"\\s*:\\s*([0-9.]+)").matcher(r.body());
            if (m.find()) return (long) (Double.parseDouble(m.group(1)) * 1000);
        } catch (RuntimeException ignored) {
            // a second, then
        }
        return 1000;
    }

    // ------------------------------------------------------------------ /ptts

    private void toggle() {
        send.set(!send.get());
        ctx.game().say("Party TTS " + (send.get() ? "§aon" : "§coff") + (send.get() && !webhook.hasKey() ? "§7, but there's no webhook yet (Sources and keys)" : ""));
    }

    private void command(CommandCall call) {
        List<String> args = call.args();
        String what = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
        switch (what) {
            case "":
                toggle();
                break;
            case "pick":
            case "unpick": {
                if (args.size() < 2) {
                    call.error("/ptts " + what + " <name>");
                    return;
                }
                Set<String> now = pickedNames();
                String name = args.get(1);
                boolean had = false;
                for (String n : new ArrayList<>(now)) if (n.equalsIgnoreCase(name)) {
                    now.remove(n);
                    had = true;
                }
                if (what.equals("pick")) now.add(name);
                picked.set(String.join(", ", now));
                call.reply(what.equals("pick") ? "Reading §f" + name : had ? "Not reading §f" + name + "§7 any more" : "§f" + name + "§7 wasn't picked");
                if (what.equals("pick") && !PICKED.equals(read.get())) call.reply("§8(Read is set to " + read.get() + ")");
                break;
            }
            case "test":
                if (!webhook.hasKey()) {
                    call.error("No webhook yet: paste its link on Sources and keys (Discord webhook)");
                    return;
                }
                webhook.post(HOOK, Lines.post(null, "Prism party chat test")).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
                    if (r.ok()) ctx.game().say("Test sent: the TTS bot should say it");
                    else ctx.game().say("§cTest failed: " + (r.status() == 0 ? r.error() : "Discord said " + r.status()));
                }));
                break;
            case "status": {
                String who = EVERYONE.equals(read.get()) || ALL_BUT_ME.equals(read.get()) ? read.get()
                        : pickedNames().isEmpty() ? "nobody picked" : String.join(", ", pickedNames());
                call.reply((send.get() ? "§aOn" : "§cOff") + "§7, webhook " + (webhook.hasKey() ? "§fset" : "§cnot set") + "§7, reading §f" + who
                        + (mine.get() ? "§7 and you" : "") + "§7, " + posted + " sent" + (outbox.dropped() > 0 ? ", " + outbox.dropped() + " too late" : "")
                        + (lastError != null ? "§7, last error: §c" + lastError : ""));
                break;
            }
            default:
                call.error("/ptts [pick <name> | unpick <name> | test | status]");
        }
    }
}
