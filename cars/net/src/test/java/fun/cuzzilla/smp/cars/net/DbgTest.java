package fun.cuzzilla.smp.cars.net;

import org.junit.jupiter.api.Test;

class DbgTest {
    @Test void dbg() {
        CarSpec s = PhysCar.netSpec(Bench.sedan());
        Bench.World w = new Bench.World();
        PhysCar a = Bench.car(w, 0, 0, 0), b = Bench.car(w, 0, 8, 0);
        a.engine(true);
        Push push = new Push();
        CarView va = new CarView(), vb = new CarView();
        int H = Net.STEP_HZ;
        for (int i = 1; i <= 8 * H; i++) {
            int ia = i <= 3 * H ? CarInput.pack(1, 0, 0, 0) : i <= 6 * H ? CarInput.pack(0, 0, 0, CarInput.HANDBRAKE) : 0;
            push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {ia, 0}, 2, ia);
        }
        a.engine(false);
        for (int i = 1; i <= 20 * H; i++) {
            push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {0, 0}, 2, 0);
        }
        a.view(va);
        b.view(vb);
        System.out.println(String.format("DBG after stage 1: pusher x %.3f z %.3f q %.4f %.4f %.4f %.4f | pushed x %.3f z %.3f q %.4f %.4f %.4f %.4f", va.px, va.pz, va.qx, va.qy, va.qz, va.qw, vb.px, vb.pz, vb.qx, vb.qy, vb.qz, vb.qw));
        b.engine(true);
        for (int i = 1; i <= (int) (1.5 * H); i++) {
            push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {0, 0}, 2, 0);
        }
        a.engine(true);
        for (int i = 1; i <= (int) (7.5 * H); i++) {
            int ia = i <= 4 * H ? (i > H / 2 ? CarInput.pack(1, 0, 0, 0) : 0) : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
            push.step(new CarSim[] {a, b}, new CarSpec[] {s, s}, new int[] {ia, 0}, 2, ia);
            if (i % (H / 2) == 0) {
                a.view(va);
                b.view(vb);
                System.out.println(String.format("DBG %.1f s: pusher x %.2f z %.2f v %.1f | pushed x %.2f z %.2f v %.1f", i / (double) H, va.px, va.pz, M.len(va.vx, va.vy, va.vz), vb.px, vb.pz, M.len(vb.vx, vb.vy, vb.vz)));
            }
        }
    }
}
