package partytts;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Lines waiting to be posted, kept to Discord's webhook limits (5 posts in 2 seconds, and about 30 a
 * minute in one channel). A line is posted as soon as the limits allow; the last post the 2 second limit
 * allows, and every post once the minute's limit is nearly used, takes the same person's waiting lines
 * with it as one message (so a burst isn't read seconds late), and a
 * line still waiting after 15 seconds is dropped (a callout read that late is worse than none). Times
 * are passed in, so it's easy to test. The same person saying the same thing again within
 * {@link #REPEAT} (spam, or a line Hypixel shows twice) is read once.
 */
final class Outbox {
    static final int LIMIT = 5;
    static final long WINDOW = 2000, STALE = 15000;
    static final int MINUTE_LIMIT = 30;
    static final long REPEAT = 10000;
    static final long MINUTE = 60000;
    /** Posts left in the minute when lines start being joined. */
    private static final int MINUTE_LOW = 5;
    private static final int JOINED_MAX = 400;

    static final class Post {
        final String name, words;
        final long at;

        Post(String name, String words, long at) {
            this.name = name;
            this.words = words;
            this.at = at;
        }
    }

    private final Deque<Post> waiting = new ArrayDeque<>();
    private final Deque<Long> sent = new ArrayDeque<>();
    private long blockedUntil;
    private int dropped;
    /** Lines added in the last {@link #REPEAT}, to skip repeats. */
    private final Deque<Post> heard = new ArrayDeque<>();

    /** Queues a line; false (and nothing queued) when it repeats one from the last {@link #REPEAT}. */
    synchronized boolean add(String name, String words, long now) {
        while (!heard.isEmpty() && now - heard.peekFirst().at > REPEAT) heard.pollFirst();
        for (Post h : heard) if (same(h.name, name) && h.words.equalsIgnoreCase(words.trim())) return false;
        heard.addLast(new Post(name, words.trim(), now));
        waiting.add(new Post(name, words, now));
        notifyAll();
        return true;
    }

    /** The next post to send now (counted as sent), or null. */
    synchronized Post next(long now) {
        while (!waiting.isEmpty() && now - waiting.peekFirst().at > STALE) {
            waiting.pollFirst();
            dropped++;
        }
        if (waiting.isEmpty() || now < blockedUntil) return null;
        prune(now);
        int recent = recent(now);
        if (recent >= LIMIT || sent.size() >= MINUTE_LIMIT) return null;
        // the last post a limit allows for now: it takes what's waiting
        boolean last = recent == LIMIT - 1 || sent.size() >= MINUTE_LIMIT - MINUTE_LOW;
        Post first = waiting.pollFirst();
        StringBuilder words = new StringBuilder(first.words);
        while (last && !waiting.isEmpty() && same(waiting.peekFirst().name, first.name)
                && words.length() + waiting.peekFirst().words.length() + 2 <= JOINED_MAX) {
            char end = words.charAt(words.length() - 1);
            words.append(end == '.' || end == '!' || end == '?' ? " " : ". ").append(waiting.pollFirst().words);
        }
        sent.addLast(now);
        return new Post(first.name, words.toString(), first.at);
    }

    /** Puts a post back at the front (Discord said slow down) and waits {@code ms} before the next. */
    synchronized void retry(Post p, long ms, long now) {
        waiting.addFirst(p);
        blockedUntil = now + ms;
    }

    /** How long until {@link #next} could give something (Long.MAX_VALUE when nothing waits). */
    synchronized long waitMs(long now) {
        if (waiting.isEmpty()) return Long.MAX_VALUE;
        prune(now);
        long w = Math.max(0, blockedUntil - now);
        if (recent(now) >= LIMIT) w = Math.max(w, nthNewest(LIMIT) + WINDOW - now);
        if (sent.size() >= MINUTE_LIMIT) w = Math.max(w, sent.peekFirst() + MINUTE - now);
        return w;
    }

    /** The next post to send, or null after sleeping until one may be ready (at most {@code maxMs}). */
    synchronized Post take(long maxMs) throws InterruptedException {
        long now = System.currentTimeMillis();
        Post p = next(now);
        if (p == null) {
            long w = Math.min(waitMs(now), maxMs);
            if (w > 0) wait(w);   // add() wakes it; holding the lock, a line can't slip in unseen
        }
        return p;
    }

    /** Drops everything waiting (sending was turned off). */
    synchronized void clear() { waiting.clear(); }

    private void prune(long now) {
        while (!sent.isEmpty() && now - sent.peekFirst() >= MINUTE) sent.pollFirst();
    }

    /** Posts in the last {@link #WINDOW}. */
    private int recent(long now) {
        int n = 0;
        for (java.util.Iterator<Long> it = sent.descendingIterator(); it.hasNext(); ) {
            if (now - it.next() >= WINDOW) break;
            n++;
        }
        return n;
    }

    /** The send time {@code n} posts back (1 = newest). */
    private long nthNewest(int n) {
        java.util.Iterator<Long> it = sent.descendingIterator();
        long t = 0;
        for (int i = 0; i < n && it.hasNext(); i++) t = it.next();
        return t;
    }

    synchronized int dropped() { return dropped; }

    synchronized int size() { return waiting.size(); }

    private static boolean same(String a, String b) { return a == null ? b == null : a.equals(b); }
}
