package partytts;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.command.CommandCall;
import prism.api.command.CommandException;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.KeyEvent;
import prism.api.event.LocationEvent;
import prism.api.game.LocalPlayer;
import prism.api.game.TabEntry;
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
    private Setting<Boolean> send, mine, names, guild, auto;
    private Setting<String> read, words;
    private Setting<List<String>> picked;
    /** Mojang's session server: a party member's name from their UUID, when they aren't in your tab list. */
    private Source names2;
    private final Map<UUID, String> nameOf = new ConcurrentHashMap<>();
    /** When to ask Hypixel who's in the party (0: no need); asked at most every {@link #PARTY_GAP} ms. */
    private volatile long askPartyAt, askedPartyAt;
    private static final long PARTY_GAP = 3000;
    /** Hypixel's lines when the party changes. */
    private static final Pattern PARTY_CHANGED = Pattern.compile(
            "joined the party|left the party|removed from the party|has disbanded|You have joined .+'s? party|transferred to|kicked .+ from the party|You left the party|has been disbanded");
    private Setting<Integer> toggleKey;
    private final Outbox outbox = new Outbox();
    private volatile Thread poster;
    private volatile String lastError;
    private volatile int posted;
    /** Discord said the webhook is gone (401/404): sending waits for a new key or for sending to be turned on again. */
    private volatile boolean broken;

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        webhook = ctx.sources().source("discord-webhook", "Discord webhook", "Party TTS posts party chat here", "discord.com")
                .key("{key}").test(HOOK);
        Section s = ctx.settings().section("tts", "Party TTS")
                .describe("Party chat leaves the game: tell your party. Only one person in the party turns this on.");
        send = s.toggle("send", "Send party chat", false).describe("Posts party chat to your Discord channel");
        s.source(webhook);
        read = s.choice("read", "Read", PICKED, PICKED, ALL_BUT_ME, EVERYONE).describe("Whose lines are sent").needs(send);
        picked = s.livePicks("picked", "Picked members", 8).describe("Your party, from Hypixel: click who to read (/ptts pick <name>)").needs(send);
        names2 = ctx.sources().source("mojang-sessions", "Mojang", "Party members' names", "sessionserver.mojang.com");
        mine = s.toggle("mine", "My own lines", false).describe("With Picked members, sends yours too (for when you're the muted one)").needs(send);
        names = s.toggle("names", "Show names", true).describe("Posts each line as the one who typed it").needs(send);
        words = s.text("words", "Word list", "gg=good game, ez=easy, gl=good luck, wp=well played")
                .describe("Words to say differently, like gg=good game").needs(send);
        guild = s.toggle("guild", "Guild chat", false).describe("Sends guild chat too").needs(send);
        auto = s.toggle("auto", "Prism's messages", false).describe("Sends lines Prism sent for you, like Dodging party of 2").needs(send);
        toggleKey = s.key("key", "Toggle key", 0).describe("Turns sending off and on");

        ctx.commands().register(Command.builder("ptts").alias("pcd")
                .description("Party chat to your Discord call")
                .usage("[pick <name> | unpick <name> | test | status]")
                .executes(this::command)
                .build());
        ctx.events().on(ChatReceiveEvent.class, this::chat);
        ctx.events().on(ChatReceiveEvent.class, e -> {
            if (e.type() != ChatReceiveEvent.Type.ACTION_BAR && PARTY_CHANGED.matcher(e.message().replaceAll("§.", "")).find()) askParty(800);
        });
        ctx.events().on(LocationEvent.class, e -> askParty(1500));
        ctx.scheduler().every(500, this::partyTick);
        askParty(0);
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
        if (!send.get() || broken || !webhook.usable() || e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        if (e.byPrism() && !auto.get()) return;   // Prism or a plugin sent it (auto dodge, flags, game stats...), not typed
        Lines.Said said = Lines.parse(e.message(), guild.get());
        if (said == null || !wanted(said.name)) return;
        String text = Lines.clean(said.words, Lines.wordList(words.get()));
        if (text == null) return;
        outbox.add(names.get() ? said.name : null, text, System.currentTimeMillis());   // false: a repeat, skipped
    }

    private boolean wanted(String name) {
        String who = read.get();
        if (isMe(name)) return EVERYONE.equals(who) || (PICKED.equals(who) && mine.get());
        if (EVERYONE.equals(who) || ALL_BUT_ME.equals(who)) return true;
        for (String p : pickedNames()) if (p.equalsIgnoreCase(name)) return true;
        return false;
    }

    private boolean isMe(String name) {
        LocalPlayer me = ctx.game().player();
        return me != null && (name.equalsIgnoreCase(me.name()) || name.equalsIgnoreCase(stripped(me.shownName())));
    }

    private static String stripped(String s) { return s == null ? "" : s.replaceAll("§.", ""); }

    private Set<String> pickedNames() {
        return new LinkedHashSet<>(picked.get());
    }

    // ------------------------------------------------------------------ who's in the party

    private void askParty(long inMs) {
        long at = System.currentTimeMillis() + inMs;
        if (askPartyAt == 0 || at < askPartyAt) askPartyAt = at;
    }

    /** Client thread: asks Hypixel's Mod API for the party when it's time (no chat command is sent). */
    private void partyTick() {
        long now = System.currentTimeMillis();
        if (askPartyAt == 0 || now < askPartyAt || now - askedPartyAt < PARTY_GAP || !ctx.hypixel().connected()) return;
        askPartyAt = 0;
        askedPartyAt = now;
        ctx.hypixel().party().thenAccept(p -> ctx.scheduler().runOnClientThread(() -> {
            List<UUID> ids = new ArrayList<>(p.inParty() ? p.members().keySet() : java.util.Collections.<UUID>emptySet());
            LocalPlayer me = ctx.game().player();
            if (me != null) ids.remove(me.uuid());
            for (TabEntry t : ctx.game().tabList()) if (t.uuid() != null && t.name() != null && ids.contains(t.uuid())) nameOf.put(t.uuid(), t.name());
            showMembers(ids);
            for (UUID id : ids) {
                if (nameOf.containsKey(id)) continue;
                names2.get("/session/minecraft/profile/" + id.toString().replace("-", "")).thenAccept(r -> {
                    Matcher m = Pattern.compile("\"name\"\\s*:\\s*\"([A-Za-z0-9_]{1,16})\"").matcher(r.ok() ? r.body() : "");
                    if (!m.find()) return;
                    nameOf.put(id, m.group(1));
                    ctx.scheduler().runOnClientThread(() -> showMembers(ids));
                });
            }
        })).exceptionally(e -> null);   // not on Hypixel, or it didn't answer: the list stays as it was
    }

    private void showMembers(List<UUID> ids) {
        List<String> out = new ArrayList<>();
        for (UUID id : ids) {
            String n = nameOf.get(id);
            if (n != null) out.add(n);
        }
        picked.options(out);
    }

    // ------------------------------------------------------------------ posting (own thread)

    private void postLoop() {
        while (poster == Thread.currentThread()) {
            try {
                if (!send.get() || broken) outbox.clear();   // lines from before sending was turned off stay unsent
                Outbox.Post p = outbox.take(1000);
                if (p == null) continue;
                // longer than Prism's own connect + read timeouts, so a slow Discord ends as Prism's error
                Reply r = webhook.post(HOOK, Lines.post(p.name, p.words)).get(25, TimeUnit.SECONDS);
                if (r.ok()) {
                    posted++;
                    lastError = null;
                } else if (r.status() == 429) {
                    outbox.retry(p, retryAfter(r), System.currentTimeMillis());
                } else if (r.status() == 0 && "rate limited".equals(r.error())) {
                    outbox.retry(p, 1000, System.currentTimeMillis());   // Prism holds the webhook after a 429: try again shortly
                } else if (r.status() == 401 || r.status() == 404) {
                    lastError = "Discord said " + r.status() + " (is the webhook deleted?)";
                    ctx.log().warn("posting failed: " + lastError);
                    broken = true;
                    outbox.clear();
                    ctx.scheduler().runOnClientThread(() -> ctx.game().say(Style.WARN + "Party TTS stopped: Discord doesn't know this webhook. Paste a new link in "
                            + Style.VALUE + "Sources and keys" + Style.TEXT + "."));
                } else {
                    lastError = r.status() == 0 ? r.error() : "Discord said " + r.status();
                    ctx.log().warn("posting failed: " + lastError);
                }
            } catch (InterruptedException e) {
                return;
            } catch (java.util.concurrent.TimeoutException e) {
                lastError = "timed out";
                ctx.log().warn("posting failed: timed out");
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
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
        if (send.get()) broken = false;
        ctx.game().say("Party TTS " + (send.get() ? Style.GOOD + "on" : Style.BAD + "off") + Style.TEXT + ".");
        if (!send.get()) return;
        String problem = problem();
        if (problem != null) ctx.game().say(Style.WARN + problem);
        else if (PICKED.equals(read.get()) && pickedNames().isEmpty() && !mine.get())
            ctx.game().say(Style.WARN + "Nobody's picked yet: " + Style.VALUE + "/ptts pick <name>");
    }

    /** Why nothing can be sent, or null. */
    private String problem() {
        if (!webhook.hasKey()) return "No webhook yet: paste its link in " + Style.VALUE + "Sources and keys" + Style.TEXT + " (Discord webhook)";
        if (!webhook.enabled()) return "The Discord webhook is turned off in " + Style.VALUE + "Sources and keys";
        if (broken) return "Discord doesn't know this webhook: paste a new link in " + Style.VALUE + "Sources and keys"
                + Style.TEXT + ", then " + Style.VALUE + "/ptts test";
        return null;
    }

    private void command(CommandCall call) throws CommandException {
        List<String> args = call.args();
        String what = args.isEmpty() ? "" : args.get(0).toLowerCase(Locale.ROOT);
        switch (what) {
            case "":
                toggle();
                break;
            case "pick":
            case "unpick": {
                if (args.size() < 2) throw CommandException.usage();
                Set<String> now = pickedNames();
                String name = args.get(1);
                boolean had = false;
                for (String n : new ArrayList<>(now)) if (n.equalsIgnoreCase(name)) {
                    now.remove(n);
                    had = true;
                }
                if (what.equals("pick")) now.add(name);
                picked.set(new ArrayList<>(now));
                call.reply(what.equals("pick") ? "Reading " + Style.VALUE + name
                        : had ? "Not reading " + Style.VALUE + name + Style.TEXT + " any more" : Style.VALUE + name + Style.TEXT + " wasn't picked");
                if (what.equals("pick")) {
                    if (isMe(name) && !mine.get()) call.reply(Style.WARN + "That's you: turn on " + Style.VALUE + "My own lines" + Style.TEXT + " too");
                    if (!PICKED.equals(read.get())) call.reply(Style.DIM + "(Read is set to " + read.get() + ")");
                    else if (!send.get()) call.reply(Style.DIM + "(Sending is off: " + call.label() + " turns it on)");
                }
                break;
            }
            case "test": {
                String problem = webhook.hasKey() && webhook.enabled() ? null : problem();
                if (problem != null) throw new CommandException(Style.plain(problem));
                webhook.post(HOOK, Lines.post(null, "Prism party chat test")).thenAccept(r -> ctx.scheduler().runOnClientThread(() -> {
                    if (r.ok()) {
                        broken = false;
                        ctx.game().say(Style.GOOD + "Test sent" + Style.TEXT + ": the TTS bot should say it.");
                    } else {
                        ctx.game().say(Style.BAD + "Test failed: " + (r.status() == 0 ? r.error() : "Discord said " + r.status()));
                    }
                }));
                break;
            }
            case "status": {
                String who = read.get();
                if (PICKED.equals(who)) {
                    Set<String> p = pickedNames();
                    who = p.isEmpty() ? (mine.get() ? "you" : "nobody (" + call.label() + " pick <name>)")
                            : String.join(", ", p) + (mine.get() ? " and you" : "");
                }
                String problem = problem();
                int dropped = outbox.dropped();
                call.reply("Party TTS" + Style.SEP + (send.get() ? Style.GOOD + "on" : Style.BAD + "off") + Style.TEXT
                        + ", reading " + Style.VALUE + who + Style.TEXT + ", " + Style.NUMBER + posted + Style.TEXT + " sent"
                        + (dropped > 0 ? ", " + Style.NUMBER + dropped + Style.TEXT + " too late" : ""));
                if (problem != null) call.reply(Style.WARN + problem);
                else if (lastError != null) call.reply("Last error: " + Style.BAD + lastError);
                break;
            }
            default:
                throw CommandException.usage();
        }
    }
}
