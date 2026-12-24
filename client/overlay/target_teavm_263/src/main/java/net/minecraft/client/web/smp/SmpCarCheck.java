// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.check.CarCheck;
import org.teavm.jso.JSBody;

/**
 * The determinism check in the browser (client/test/qol/test_car_determinism.py): the physics core compiled into this
 * client must compute the same bits as the server's JVM. The test puts request lines in window.__smpCarCheck (the
 * checker's own: "golden i every", "spec id", "drive spec seed steps every", "pair specA specB seed steps every"), one
 * is answered per frame, and the answers are appended to window.__smpCarCheckOut, each with the milliseconds it took.
 * Only on a page served from this machine, like the car lab.
 */
final class SmpCarCheck {
	private static final boolean HERE = local();

	private SmpCarCheck() {
	}

	static void frame() {
		if (!HERE) {
			return;
		}
		String line = take();
		if (line == null) {
			return;
		}
		double t0 = SmpCars.now();
		String answer;
		try {
			// "blocks from to x y z": this client's world adapter, state by state (the parity test); else the checker's own
			if (line.startsWith("blocks ")) {
				String[] p = line.split(" ");
				answer = SmpCarWorld.describeText(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]),
					Integer.parseInt(p[4]), Integer.parseInt(p[5]));
			} else {
				answer = CarCheck.answer(line);
			}
		} catch (Throwable t) {
			answer = "error " + t;
		}
		give(answer, SmpCars.now() - t0);
	}

	@JSBody(script = "return /^(localhost|127\\.0\\.0\\.1)$/.test(location.hostname);")
	private static native boolean local();

	@JSBody(script = "var q = window.__smpCarCheck; if (!Array.isArray(q) || !q.length) { return null; }"
		+ " var t = q.shift(); return typeof t === 'string' ? t : null;")
	private static native String take();

	@JSBody(params = {"s", "ms"}, script = "(window.__smpCarCheckOut = window.__smpCarCheckOut || []).push({answer: s, ms: ms});")
	private static native void give(String s, double ms);
}
