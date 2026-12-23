package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * A test circuit: the square (0,0) → (L,0) → (L,L) → (0,L) and back: +x along the first edge, +z along the second, -x
 * along the third, -z along the fourth. Road half-width W. Gates at the
 * middle of each edge (0 = start/finish on the bottom edge); gate 2 is a sector line. Or a sprint: a straight along +x
 * with gates every L/3.
 */
class SquareCourse implements Course {
    static final double L = 100, W = 6, GATE = 10;
    private final boolean circuit;
    private final List<Gate> gates = new ArrayList<>();

    SquareCourse(boolean circuit) {
        this.circuit = circuit;
        if (circuit) {
            gates.add(new Gate(0, L / 2, -GATE, L / 2, GATE, 1, 0, false));
            gates.add(new Gate(1, L - GATE, L / 2, L + GATE, L / 2, 0, 1, false));
            gates.add(new Gate(2, L / 2, L - GATE, L / 2, L + GATE, -1, 0, true));
            gates.add(new Gate(3, -GATE, L / 2, GATE, L / 2, 0, -1, false));
        } else {
            for (int i = 0; i < 4; i++) gates.add(new Gate(i, i * L / 3, -GATE, i * L / 3, GATE, 1, 0, i == 2));
        }
    }

    @Override public List<Gate> gates() {
        return gates;
    }

    @Override public boolean circuit() {
        return circuit;
    }

    @Override public double length() {
        return circuit ? 4 * L : L;
    }

    /** Distance from the centreline. */
    double off(double x, double z) {
        if (!circuit) return x < 0 || x > L ? Math.max(Math.abs(z), x < 0 ? -x : x - L) : Math.abs(z);
        double dx = Math.max(Math.max(-x, x - L), 0), dz = Math.max(Math.max(-z, z - L), 0);
        if (dx > 0 || dz > 0) return Math.hypot(dx, dz);
        return Math.min(Math.min(x, L - x), Math.min(z, L - z));      // inside the square: to the nearest edge
    }

    @Override public boolean onTrack(double x, double z) {
        return off(x, z) <= W;
    }

    @Override public double distanceAlong(double x, double z) {
        if (!circuit) return Math.max(0, Math.min(L, x));
        // nearest edge, measured from the start line (x = L/2 on the bottom edge), in the direction of travel
        double cx = Math.max(0, Math.min(L, x)), cz = Math.max(0, Math.min(L, z));
        double[] dist = {Math.abs(z), Math.abs(x - L), Math.abs(z - L), Math.abs(x)};
        int e = 0;
        for (int i = 1; i < 4; i++) if (dist[i] < dist[e]) e = i;
        double p = switch (e) {
            case 0 -> cx;
            case 1 -> L + cz;
            case 2 -> 2 * L + (L - cx);
            default -> 3 * L + (L - cz);
        };
        return Math.floorMod((long) Math.round((p - L / 2) * 1e6), (long) (4 * L * 1e6)) / 1e6;
    }

    /** The centreline point at distance d from the start line (circuit) or from x 0 (sprint). */
    static double[] at(boolean circuit, double d) {
        if (!circuit) return new double[] {d, 0};
        double p = Math.floorMod((long) Math.round((d + L / 2) * 1e6), (long) (4 * L * 1e6)) / 1e6;
        if (p < L) return new double[] {p, 0};
        if (p < 2 * L) return new double[] {L, p - L};
        if (p < 3 * L) return new double[] {L - (p - 2 * L), L};
        return new double[] {0, L - (p - 3 * L)};
    }
}
