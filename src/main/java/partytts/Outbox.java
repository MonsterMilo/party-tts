package partytts;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Lines waiting to be posted, kept to Discord's webhook limit (5 posts in 2 seconds). A line is posted
 * as soon as the limit allows; the last post the limit allows takes the same person's waiting lines
 * with it as one message (so a burst isn't read seconds late), and a
 * line still waiting after 15 seconds is dropped (a callout read that late is worse than none). Times
 * are passed in, so it's easy to test.
 */
final class Outbox {
    static final int LIMIT = 5;
    static final long WINDOW = 2000, STALE = 15000;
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

    synchronized void add(String name, String words, long now) {
        waiting.add(new Post(name, words, now));
        notifyAll();
    }

    /** The next post to send now (counted as sent), or null. */
    synchronized Post next(long now) {
        while (!waiting.isEmpty() && now - waiting.peekFirst().at > STALE) {
            waiting.pollFirst();
            dropped++;
        }
        if (waiting.isEmpty() || now < blockedUntil) return null;
        while (!sent.isEmpty() && now - sent.peekFirst() >= WINDOW) sent.pollFirst();
        if (sent.size() >= LIMIT) return null;
        boolean last = sent.size() == LIMIT - 1;   // the last post the limit allows for now: it takes what's waiting
        Post first = waiting.pollFirst();
        StringBuilder words = new StringBuilder(first.words);
        while (last && !waiting.isEmpty() && same(waiting.peekFirst().name, first.name)
                && words.length() + waiting.peekFirst().words.length() + 2 <= JOINED_MAX) {
            words.append(". ").append(waiting.pollFirst().words);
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
        while (!sent.isEmpty() && now - sent.peekFirst() >= WINDOW) sent.pollFirst();
        long w = Math.max(0, blockedUntil - now);
        if (sent.size() >= LIMIT) w = Math.max(w, sent.peekFirst() + WINDOW - now);
        return w;
    }

    /** Sleeps until something may be sent, at most {@code ms}. */
    synchronized void await(long ms) throws InterruptedException {
        if (ms > 0) wait(ms);
    }

    synchronized int dropped() { return dropped; }

    synchronized int size() { return waiting.size(); }

    private static boolean same(String a, String b) { return a == null ? b == null : a.equals(b); }
}
