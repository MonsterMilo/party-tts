package partytts;

import java.util.Map;

/** Checks reading party lines, cleaning them for the voice, the webhook message and the rate limit, without the game. */
public final class SelfTest {
    private static int failed;

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }

    private static void eq(Object got, Object want, String what) { check(want == null ? got == null : want.equals(got), what + ": got " + got); }

    public static void main(String[] args) {
        Lines.Said s = Lines.parse("Party > [MVP+] Jake: rush mid they have no bed", false);
        check(s != null && s.name.equals("Jake") && s.words.equals("rush mid they have no bed"), "party line with rank");
        s = Lines.parse("§9Party §8> §7Bob_2§f: hi: there", false);
        check(s != null && s.name.equals("Bob_2") && s.words.equals("hi: there"), "party line, no rank, colours");
        check(Lines.parse("Guild > [VIP] Sam [PRO]: gg", false) == null, "guild off");
        s = Lines.parse("Guild > [VIP] Sam [PRO]: gg", true);
        check(s != null && s.name.equals("Sam"), "guild on");
        check(Lines.parse("[MVP+] Jake: hi", true) == null && Lines.parse("Party Finder > x", false) == null, "not party chat");

        Map<String, String> words = Lines.wordList("gg=good game, ez = easy, bad, =x");
        eq(words.size(), 2, "word list");
        eq(Lines.clean("GG ez", words), "good game easy", "words replaced");
        eq(Lines.clean("ggez", words), "ggez", "only whole words");
        eq(Lines.clean("look https://example.com/a?b=c now", null), "look link now", "links");
        eq(Lines.clean("join hypixel.net", null), "join link", "bare sites");
        eq(Lines.clean("noooooooo!!!!!!", null), "nooo!!!", "runs cut");
        eq(Lines.clean("?!? ...", null), null, "nothing to say");
        String longLine = Lines.clean(new String(new char[60]).replace("\0", "word "), null);
        check(longLine.length() <= Lines.MAX && longLine.endsWith("..."), "long lines cut");

        eq(Lines.post("Jake", "say \"hi\"\n"), "{\"content\":\"say \\\"hi\\\"\\n\",\"username\":\"Jake\",\"avatar_url\":\"https://mc-heads.net/avatar/Jake/64\",\"allowed_mentions\":{\"parse\":[]}}", "webhook body");
        check(Lines.post(null, "x").contains("\"username\":\"Party chat\"") && !Lines.post(null, "x").contains("avatar"), "no names");

        Outbox o = new Outbox();
        for (int i = 0; i < 4; i++) o.add("A" + i, "line " + i, 0);
        o.add("B", "one", 1);
        o.add("B", "two", 2);
        o.add("C", "three", 3);
        for (int i = 0; i < 4; i++) eq(o.next(10).words, "line " + i, "post " + i + " goes at once, alone");
        Outbox.Post joined = o.next(20);
        check(joined != null && joined.words.equals("one. two") && joined.name.equals("B"), "the 5th post takes the same person's waiting lines");
        check(o.next(30) == null, "6th waits for the limit");
        eq(o.waitMs(30), 1980L, "wait until the first leaves the window");
        eq(o.next(2010).words, "three", "then the next person");
        o.add("D", "late", 3000);
        o.retry(o.next(3000), 500, 3000);
        check(o.next(3100) == null && o.next(3600) != null, "waits after Discord's slow down");
        o.add("E", "stale", 4000);
        check(o.next(4000 + Outbox.STALE + 1) == null && o.dropped() == 1, "stale lines dropped");

        check(PartyTtsPlugin.retryAfter(reply(429, "{\"retry_after\": 0.75}", null)) == 750, "retry_after in the body");
        check(PartyTtsPlugin.retryAfter(reply(429, "", "2")) == 2000, "Retry-After header");
        if (failed > 0) {
            System.out.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("self test ok");
    }

    private static prism.api.source.Reply reply(int status, String body, String retry) {
        return new prism.api.source.Reply() {
            public int status() { return status; }
            public String body() { return body; }
            public String header(String name) { return "Retry-After".equalsIgnoreCase(name) ? retry : null; }
            public String error() { return ""; }
        };
    }
}
