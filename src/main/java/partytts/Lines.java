package partytts;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reading party chat lines and getting their words ready for text to speech. No game calls, so it's easy to test. */
final class Lines {
    private Lines() {}

    static final int MAX = 200;

    /** Who said it and what, from a chat line. */
    static final class Said {
        final String name, words;

        Said(String name, String words) {
            this.name = name;
            this.words = words;
        }
    }

    // "Party > [MVP+] Jake: rush mid", "Guild > [VIP] Sam [PRO]: gg", "Officer > [MVP++] Kai [Officer]: hi"
    private static final String WHO = "(?:\\[[^\\]]+\\] )*([A-Za-z0-9_]{1,16})(?: \\[[^\\]]+\\])*: (.+)$";
    // a chat mod's timestamp before the line ("[5:35 PM] ", "[17:35:02] ")
    private static final String TIME = "(?:\\[\\d{1,2}:\\d{2}(?::\\d{2})?(?: ?[AaPp][Mm])?\\] )?";
    private static final Pattern PARTY = Pattern.compile("^" + TIME + "Party > " + WHO);
    private static final Pattern GUILD = Pattern.compile("^" + TIME + "(?:Guild|Officer) > " + WHO);
    /** A chat mod's count of a stacked repeat after the words ("gg [x6]", "gg (x2)"). */
    private static final Pattern STACKED = Pattern.compile("\\s*[\\[(]x\\d{1,4}[\\])]$");

    /** A party line (or a guild or officer line when {@code guild}), or null. {@code line} is without colour codes. */
    static Said parse(String line, boolean guild) {
        if (line == null) return null;
        String l = line.replaceAll("§.", "").trim();
        Matcher m = PARTY.matcher(l);
        if (!m.matches() && guild) m = GUILD.matcher(l);
        if (!m.matches()) return null;
        String words = STACKED.matcher(m.group(2)).replaceFirst("").trim();
        return words.isEmpty() ? null : new Said(m.group(1), words);
    }

    /** A chat line pasted into a message ("Party > [MVP++] Kai: t"): its start. */
    private static final Pattern PASTED = Pattern.compile("^(?:(?:Party|Guild|Officer) > )(?:\\[[^\\]]+\\] )*[A-Za-z0-9_]{1,16}(?: \\[[^\\]]+\\])*: ");
    private static final Pattern LINK = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+|\\b[\\w-]+(?:\\.[\\w-]+)*\\.(?:com|net|org|gg|io|me|tv|ws|co|xyz|ly)(?:/\\S*)?\\b");
    /** Long runs of one letter or mark ("noooooo", "!!!!!!"); numbers are left whole. */
    private static final Pattern RUN = Pattern.compile("([^\\d\\s])\\1{3,}");

    /**
     * The words as the voice should say them: links as "link", long runs of one character cut to
     * three, the word list applied, and cut at {@link #MAX} characters. Null when nothing is left to
     * say (no letters or digits).
     */
    static String clean(String words, Map<String, String> say) {
        if (words == null) return null;
        String s = words.replaceAll("§.", "");
        s = PASTED.matcher(s).replaceFirst("");   // someone pasted another chat line: just its words
        s = LINK.matcher(s).replaceAll("link");
        s = RUN.matcher(s).replaceAll("$1$1$1");
        if (say != null && !say.isEmpty()) {
            StringBuilder out = new StringBuilder();
            Matcher m = Pattern.compile("[A-Za-z0-9']+").matcher(s);
            int last = 0;
            while (m.find()) {
                String w = say.get(m.group().toLowerCase(Locale.ROOT));
                out.append(s, last, m.start()).append(w != null ? w : m.group());
                last = m.end();
            }
            s = out.append(s.substring(last)).toString();
        }
        s = s.replaceAll("\\s+", " ").trim();
        if (!s.matches(".*[\\p{L}\\p{N}].*")) return null;
        if (s.length() > MAX) {
            int cut = s.lastIndexOf(' ', MAX - 3);
            s = s.substring(0, cut > MAX / 2 ? cut : MAX - 3) + "...";
        }
        return s;
    }

    /** "gg=good game, ez=easy" as a map (lower-case words). */
    static Map<String, String> wordList(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String pair : text.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String from = pair.substring(0, eq).trim().toLowerCase(Locale.ROOT), to = pair.substring(eq + 1).trim();
            if (!from.isEmpty() && !to.isEmpty() && from.matches("[a-z0-9']+")) out.put(from, to);
        }
        return out;
    }

    /** Whether Discord takes this as a webhook's username. */
    static boolean webhookName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return !n.contains("discord") && !n.contains("clyde") && !n.equals("everyone") && !n.equals("here");
    }

    /** A JSON string literal. */
    static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /**
     * A webhook message: the words, shown as {@code name} (null: "Party chat") with their head, pinging
     * nobody. A name Discord won't take as a webhook's (it has "discord" or "clyde" in it, or is
     * "everyone" or "here") goes before the words instead.
     */
    static String post(String name, String words) {
        String who = name == null ? "Party chat" : name;
        if (name != null && !webhookName(name)) {
            who = "Party chat";
            words = name + ": " + words;
        }
        StringBuilder b = new StringBuilder("{\"content\":").append(json(words)).append(",\"username\":").append(json(who));
        if (name != null) b.append(",\"avatar_url\":").append(json("https://mc-heads.net/avatar/" + name + "/64"));
        return b.append(",\"allowed_mentions\":{\"parse\":[]}}").toString();
    }
}
