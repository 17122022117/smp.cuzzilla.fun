package fun.cuzzilla.smp.cars.net;

import java.util.PriorityQueue;
import java.util.Random;
import java.util.function.Consumer;

/**
 * A discrete-event network for the netcode tests: time in seconds, links with latency, jitter, loss, outages.
 * Our real transport is a WebSocket (TCP): nothing is lost or reordered, a lost segment shows up as a stall followed by
 * a burst. {@link Link#tcp} models that; with tcp = false the link is a datagram path that really drops and reorders,
 * to prove the code does not depend on TCP's ordering.
 */
final class NetSim {
    static final class Link {
        double oneWay, jitter, loss;
        boolean tcp = true;
        /** Outages: the link delivers nothing from outageAt + k × outageEvery for outageLen seconds. */
        double outageEvery, outageLen, outageAt;
        double lastDelivery;
        long bytes, packets, lost;

        Link(double oneWay, double jitter, double loss) {
            this.oneWay = oneWay;
            this.jitter = jitter;
            this.loss = loss;
        }
    }

    private record Ev(double t, long order, Runnable run) {
    }

    private final PriorityQueue<Ev> queue = new PriorityQueue<>((a, b) -> a.t != b.t ? Double.compare(a.t, b.t) : Long.compare(a.order, b.order));
    private long order;
    final Random rng;
    /**
     * A message type that came after protocol 5 (the beat, 18, and whatever is added later) draws its delay and its
     * loss from a stream of its own, per type: it is delayed, lost and held in order like any message of its link, but
     * the draws of everything else stay the ones they were, so a new message type does not turn every draw of every
     * table into another network (the beat did, drawn from the one stream: docs/CARS-PLAN.md § Netcode, "Seeds").
     */
    static final int OWN_STREAM_FROM = Net.S_BEAT;
    private final java.util.Map<Integer, Random> own = new java.util.HashMap<>();
    private final long seed;
    double now;

    NetSim(long seed) {
        this.seed = seed;
        rng = new Random(seed);
    }

    private Random draws(byte[] data) {
        int type = data.length == 0 ? 0 : data[0] & 255;
        if (type == Net.S_JOINT && (jointFlags(data) & Net.JOINT_FIRST) != 0) {
            type = 256 + Net.JOINT_FIRST;                // (a later message of an old type: its own stream too)
        }
        return type < OWN_STREAM_FROM ? rng : own.computeIfAbsent(type, k -> new Random(seed * 1000003L + k));
    }

    /** The flags byte of an S_JOINT: after the type, the car (varint) and the epoch. */
    private static int jointFlags(byte[] data) {
        int i = 1;
        while (i < data.length && (data[i] & 0x80) != 0) {
            i++;
        }
        return i + 2 < data.length ? data[i + 2] & 255 : 0;
    }

    void at(double t, Runnable r) {
        queue.add(new Ev(Math.max(t, now), order++, r));
    }

    void send(Link l, byte[] data, Consumer<byte[]> rx) {
        l.bytes += data.length;
        l.packets++;
        Random rng = draws(data);
        double t = now + l.oneWay * (1 + l.jitter * (rng.nextDouble() * 2 - 1));
        // a datagram link (a comparison row: our transport is a WebSocket) carries only the two streams where the
        // newest message replaces the last, snapshots and reports (type 1 both ways); everything else, which must
        // arrive and in order (hello, add, drive, corrections), goes the reliable way on it too
        boolean tcp = l.tcp || data.length == 0 || data[0] != 1;
        if (rng.nextDouble() < l.loss) {
            l.lost++;
            if (!tcp) {
                return;
            }
            t += Math.max(0.2, 3 * l.oneWay);            // retransmission: Linux's minimum RTO, or dup-ack recovery
        }
        if (l.outageEvery > 0 && t >= l.outageAt) {
            double into = (t - l.outageAt) % l.outageEvery;
            if (into < l.outageLen) {
                t += l.outageLen - into;
            }
        }
        if (tcp) {
            t = Math.max(t, l.lastDelivery);             // in order: everything behind a late segment waits for it
            l.lastDelivery = t;
        }
        at(t, () -> rx.accept(data));
    }

    void run(double until) {
        while (!queue.isEmpty() && queue.peek().t <= until) {
            Ev e = queue.poll();
            now = e.t;
            e.run.run();
        }
        now = until;
    }
}
