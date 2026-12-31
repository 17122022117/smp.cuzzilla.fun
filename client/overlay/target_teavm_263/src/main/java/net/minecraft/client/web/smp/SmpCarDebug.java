// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.physics.CarState;
import net.minecraft.client.Minecraft;
import org.teavm.jso.JSBody;

/**
 * What the car tests read (client/test/cars): window.__smpCar, a JSON text rewritten every frame, and, while
 * window.__smpCarTrace is an array, one row per frame and car pushed onto it ([ms, car, x, y, z, yaw, speed, camera
 * rel x, y, z, the controls as sampled this frame (throttle + 2 brake + 4 |steer| + 8 handbrake), the packed input of
 * the car as drawn]). window.__smpCarAsk = "enter <car> <seat>" | "exit" | "menu" | "useat <car> <z>" sends that request once (the tests' way
 * to change seats without the server's menu). Only on a page served from this machine, like the car lab.
 */
final class SmpCarDebug {
	static final boolean HERE = local();

	private SmpCarDebug() {
	}

	static void frame(final double now) {
		if (!HERE) {
			return;
		}
		gameFrame(SmpCars.now());                      // (a test's frame record of the game's own frames: window.__smpGf)
		if (!screenHooked) {                           // every screen change, same-frame ones too: window.__smpScreens
			screenHooked = true;
			net.minecraft.client.renderer.entity.EntityRenderer.webNameShown = e ->   // names drawn: window.__smpNames
				nameRow(SmpCars.now(), e.getType().toShortString(), e.getCustomName() == null ? "" : e.getCustomName().getString());
			java.util.function.Consumer<net.minecraft.client.gui.screens.Screen> before = net.minecraft.client.gui.Gui.webScreenChangeHook;
			net.minecraft.client.gui.Gui.webScreenChangeHook = s -> {
				Minecraft mc = Minecraft.getInstance();
				screenRow(SmpCars.now(), s == null ? "-" : s.getClass().getSimpleName(),
					mc.mouseHandler.isMouseGrabbed(), mc.player != null && mc.player.isPassenger());
				if (before != null) {
					before.accept(s);
				}
			};
		}
		String ask = asked();                          // a test's request: "enter <car> <seat>", "exit", "menu", "pitch <degrees>"
		if (ask != null) {
			String[] a = ask.trim().split(" ");
			try {
				switch (a[0]) {
					case "enter" -> SmpCarNet.enter(Integer.parseInt(a[1]), Integer.parseInt(a[2]));
					case "exit" -> SmpCarNet.exit();
					case "menu" -> SmpCarNet.menu();
					case "pitch" -> Minecraft.getInstance().player.setXRot(Float.parseFloat(a[1]));   // the outside views' angle
					case "skins" -> Minecraft.getInstance().gui.setScreen(new SmpSkinScreen(null));   // the Skins screen (tests)
					case "browse" -> Minecraft.getInstance().gui.setScreen(new SmpBrowseSkins(new SmpSkinScreen(null)));   // (tests)
					case "cam" -> {                              // "cam old" | "cam <tau seconds>": which chase view (pictures);
						SmpCarCam.oldChase = "old".equals(a[1]);     // "cam fault": the spring with its old jump back in
						SmpCarCam.faultJump = "fault".equals(a[1]);
						if (!SmpCarCam.oldChase && !SmpCarCam.faultJump) {
							SmpCarCam.tau = Double.parseDouble(a[1]);
						}
						SmpCarCam.measureAgain();
					}
					case "useat", "usebefore" -> {               // "useat <car> <z>": one use click on the frame that car is drawn past z;
						useCar = Integer.parseInt(a[1]);         // "usebefore <car> <z>": on the last frame before it (the next frame,
						useZ = Double.parseDouble(a[2]);         // at this frame's travel, would be past z), so the picture on the
						useBefore = "usebefore".equals(a[0]);    // press never shows the car past z, however low the frame rate
						useLastZ = Double.NaN;
					}
					default -> {
					}
				}
			} catch (RuntimeException e) {
				System.out.println("[smp] cars test request " + ask + ": " + e);
			}
		}
		watchSelf();
		CarClient c = SmpCarNet.client();
		if (c == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		StringBuilder sb = new StringBuilder(512);
		sb.append("{\"hello\":").append(SmpCarNet.serverSpeaks).append(",\"me\":").append(mc.player == null ? 0 : mc.player.getId())
			.append(",\"car\":").append(SmpCarNet.myCar).append(",\"seat\":").append(SmpCarNet.mySeat)
			.append(",\"driving\":").append(c.driving()).append(",\"corrections\":").append(c.corrections)
			.append(",\"moved\":").append(c.predictor() == null ? 0 : c.predictor().corrections)       // (corrections that moved the picture, this drive)
			.append(",\"confirmed\":").append(c.predictor() == null ? 0 : c.predictor().confirmed)
			.append(",\"tows\":").append(c.tows).append(",\"joints\":").append(c.joints).append(",\"releases\":").append(c.releases)
			.append(",\"sent\":").append(SmpCarNet.sent).append(",\"received\":").append(SmpCarNet.received)
			.append(",\"malformed\":").append(SmpCarNet.malformed).append(",\"frames\":").append(SmpCarNet.frames)
			.append(",\"stepMs\":").append(SmpCarNet.stepMs).append(",\"maxStepMs\":").append(SmpCarNet.maxStepMs)
			.append(",\"asked\":").append(SmpCarWorld.asked)
			.append(",\"cam\":{\"mode\":\"").append(SmpCarCam.mode).append("\",\"distance\":").append(num(SmpCarCam.distance))
			.append(",\"yawOff\":").append(num(SmpCarCam.yawOff)).append(",\"lookOff\":").append(num(SmpCarCam.lookOff)).append(",\"slip\":").append(num(SmpCarCam.slip))
			.append(",\"fovAdd\":").append(num(SmpCarCam.fovAdd)).append(",\"yawStepMax\":").append(num(SmpCarCam.yawStepMax)).append(",\"yawRateMax\":").append(num(SmpCarCam.yawRateMax))
			.append(",\"tau\":").append(SmpCarCam.oldChase ? "\"old\"" : num(SmpCarCam.tau)).append(",\"height\":").append(num(SmpCarCam.height))
			.append(",\"seatOff\":").append(num(SmpCarCam.seatOff)).append(",\"seatOffMax\":").append(num(SmpCarCam.seatOffMax))
			.append(",\"shake\":").append(num(SmpCarCam.shake)).append(",\"relMoved\":").append(num(SmpCarCam.relMoved)).append(",\"relMovedMax\":").append(num(SmpCarCam.relMovedMax))
			.append(",\"rel\":[").append(num(SmpCarCam.REL[0])).append(',').append(num(SmpCarCam.REL[1])).append(',').append(num(SmpCarCam.REL[2])).append("]}")
			.append(",\"self\":{\"drawn\":").append(SmpCarNet.frames - selfFrame <= 1).append(",\"armsOnly\":").append(selfArms)
			.append(",\"posed\":").append(posedJson())
			.append(",\"offSeat\":").append(num(selfOff)).append(",\"belowSeat\":").append(num(selfBelow)).append(",\"times\":").append(selfTimes).append('}')
			.append(",\"input\":{\"throttle\":").append(SmpCarInput.throttle).append(",\"brake\":").append(SmpCarInput.brake)
			.append(",\"steer\":").append(SmpCarInput.steer).append(",\"handbrake\":").append(SmpCarInput.handbrake)
			.append(",\"lights\":").append(SmpCarInput.lights())
			.append(",\"manual\":").append(SmpCarInput.manual()).append(",\"forced\":").append(SmpCarInput.forced())
			.append(",\"ups\":").append(SmpCarInput.ups).append(",\"downs\":").append(SmpCarInput.downs).append("}");
		sb.append(",\"hud\":{\"speed\":").append(SmpCarHud.shownSpeed).append(",\"gear\":\"").append(SmpCarHud.shownGear)
			.append("\",\"revs\":").append(num(SmpCarHud.shownRevs)).append(",\"fuel\":").append(num(SmpCarHud.shownFuel))
			.append(",\"health\":").append(num(SmpCarHud.shownHealth)).append(",\"tyres\":\"").append(SmpCarHud.shownTyres)
			.append("\",\"radio\":").append(SmpCarHud.shownRadio).append(",\"note\":\"").append(SmpCarHud.shownNote).append("\",\"light\":").append(SmpCarHud.shownLight).append(",\"start\":").append(SmpCarHud.shownStart).append(",\"rects\":").append(SmpCarHud.shownRects)
			.append(",\"unitEnd\":").append(SmpCarHud.shownUnitEnd).append(",\"gearAt\":").append(SmpCarHud.shownGearAt)
			.append(",\"slots\":").append(slots()).append("}");
		sb.append(",\"fx\":{\"capRumbles\":").append(SmpCarInput.capRumbles).append(",\"crash\":").append(SmpCarNet.fxCrash).append(",\"horn\":").append(SmpCarNet.fxHorn).append(",\"ram\":").append(SmpCarNet.fxRam)
			.append(",\"armedClicks\":").append(SmpCarNet.armedClicks).append(",\"ownCrashes\":").append(SmpCarNet.ownCrashes).append(",\"rumbles\":").append(SmpCarInput.rumbles)
			.append(",\"statuses\":").append(SmpCarNet.statuses).append("}");
		sb.append(",\"pick\":{\"use\":").append(SmpCarPick.sentUse).append(",\"attack\":").append(SmpCarPick.sentAttack)
			.append(",\"notes\":").append(SmpCarPick.notes).append(",\"notesWithCar\":").append(SmpCarPick.notesWithCar)
			.append(",\"refusedLate\":").append(SmpCarPick.refusedLate)
			.append(",\"last\":").append(SmpCarPick.lastSent.isEmpty() ? "null" : SmpCarPick.lastSent).append('}');
		sb.append(",\"cards\":").append(SmpCards.drawn);
		sb.append(",\"menus\":").append(SmpCarNet.menus).append(",\"mine\":").append(SmpCarOwn.state()).append(",\"unloaded\":").append(SmpCarWorld.unloaded);
		sb.append(",\"sound\":{\"loops\":").append(SmpCarSound.loops).append(",\"shifts\":").append(SmpCarSound.shifts()).append(",\"shots\":").append(SmpCarSound.shots)
			.append(",\"asked\":").append(SmpCarSound.asked).append(",\"crashes\":").append(SmpCarSound.crashes)
			.append(",\"lastCrash\":\"").append(SmpCarSound.lastCrash).append("\",\"engine\":\"").append(SmpCarSound.loudest)
			.append("\",\"grinds\":").append(SmpCarSound.grinds).append(",\"wind\":").append(num(SmpCarSound.windGain)).append(",\"gain\":").append(num(SmpCarSound.loudestGain)).append(",\"rate\":").append(num(SmpCarSound.loudestRate)).append("}");
		CarState own = c.ownState();
		if (own != null) {
			sb.append(",\"own\":{\"fuel\":").append(num(own.fuel)).append(",\"gear\":").append(own.gear).append(",\"rpm\":").append(num(own.rpm()))
				.append(",\"speed\":").append(num(own.speed())).append(",\"steps\":").append(own.steps).append(",\"running\":").append(own.running)
				.append(",\"top\":").append(num(own.topSpeedScale)).append(",\"lines\":").append(SmpCarWake.lines).append(",\"wake\":").append(num(SmpCarWake.level)).append(",\"drift\":").append(SmpDriftHud.drawn).append(",\"mark\":").append(SmpCarHud.shownWake).append("}");
		}
		if (c.predictor() != null) {
			sb.append(",\"blend\":").append(num(c.predictor().blend.size()));
		}
		sb.append(",\"skid\":{\"marks\":").append(SmpCarSkid.marks()).append(",\"puffs\":").append(SmpCarSkid.puffs())
			.append(",\"laid\":").append(SmpCarSkid.laid).append(",\"puffed\":").append(SmpCarSkid.puffed)
			.append(",\"hardest\":").append(num(SmpCarSkid.hardest)).append(",\"mine\":").append(SmpCarSkid.mine()).append("}");
		sb.append(",\"over\":").append(SmpDriftOthers.drawn);
		sb.append(",\"ghost\":{");                         // how solid each car is drawn (SmpCarNet.ghost)
		for (CarClient.Known k : c.cars()) {
			SmpCars.Car there = SmpCars.get(k.id);
			if (there != null) {
				sb.append(sb.charAt(sb.length() - 1) == '{' ? "\"" : ",\"").append(k.id).append("\":").append(num(there.ghost));
			}
		}
		sb.append('}');
		sb.append(",\"cars\":[");
		boolean first = true;
		boolean trace = tracing();
		for (CarClient.Known k : c.cars()) {
			CarView v = c.view(k.id);
			if (v == null) {
				continue;
			}
			if (!first) {
				sb.append(',');
			}
			first = false;
			double yaw = -Math.toDegrees(M.yaw(v.qx, v.qy, v.qz, v.qw));
			SmpCarNet.Seen s = SmpCarNet.seen(k.id);
			sb.append("{\"id\":").append(k.id).append(",\"entity\":").append(k.entity).append(",\"model\":\"").append(k.model)
				.append("\",\"x\":").append(num(v.px)).append(",\"y\":").append(num(v.py)).append(",\"z\":").append(num(v.pz))
				.append(",\"yaw\":").append(num(yaw)).append(",\"speed\":").append(num(v.speed())).append(",\"rpm\":").append(num(v.rpm))
				.append(",\"gear\":").append(v.gear).append(",\"flags\":").append(v.flags).append(",\"input\":").append(v.input)
				.append(",\"lights\":").append(fun.cuzzilla.smp.cars.net.CarInput.has(v.input, fun.cuzzilla.smp.cars.net.CarInput.LIGHTS))
				.append(",\"horn\":").append(fun.cuzzilla.smp.cars.net.CarInput.has(v.input, fun.cuzzilla.smp.cars.net.CarInput.HORN))
				// the physics body's lean (degrees from upright), and what the pack's own body animation adds on the model
				.append(",\"tilt\":").append(num(Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, 1 - 2 * (v.qx * v.qx + v.qz * v.qz)))))))
				.append(",\"bodyRoll\":").append(num(packVar(s, "body_roll"))).append(",\"bodyPitch\":").append(num(packVar(s, "body_pitch")))
				.append(",\"sideways\":").append(num(packVar(s, "sideways_movement_math"))).append(",\"accelMath\":").append(num(packVar(s, "acceleration_math")))
				.append(",\"lateral\":").append(num(s != null && s.drawn != null && s.drawn.vars() != null ? s.drawn.vars().lateral : 0))
				.append(",\"travel\":").append(list(s != null && s.drawn != null && s.drawn.vars() != null ? s.drawn.vars().wheelTravel : null))
				.append(",\"wheelSteer\":").append(list(s != null && s.drawn != null && s.drawn.vars() != null ? s.drawn.vars().wheelSteer : null))
				.append(",\"steerPhys\":").append(steerOf(c.driving() == k.id ? c.ownState() : null))
				.append(",\"compression\":").append(list(v.compression)).append(",\"wheelOf\":").append(s == null || s.wheelOf == null ? "[]" : java.util.Arrays.toString(s.wheelOf))
				.append(",\"loaded\":").append(s != null && s.drawn != null && s.drawn.def() != null)
				.append(",\"riders\":").append(s == null ? 0 : s.riders.size())
				.append(",\"seats\":\"").append(s == null ? "" : s.riders.toString().replace("\"", ""))
				.append("\",\"paint\":\"").append(s != null && s.drawn != null && s.drawn.paint != null ? s.drawn.paint.replace("\"", "") : "");
			if (s != null && s.status != null) {
				sb.append("\",\"status\":{\"health\":").append(num(s.status.health)).append(",\"max\":").append(num(s.status.maxHealth))
					.append(",\"flags\":").append(s.status.flags).append(",\"radio\":").append(s.status.radio).append(",\"flat\":").append(s.status.flatMask)
					.append(",\"paint\":").append(s.status.paint).append(",\"fuel\":").append(s.status.fuel).append("}}");
			} else {
				sb.append("\"}");
			}
			if (trace) {
				row(now * 1000, k.id, v.px, v.py, v.pz, yaw, v.speed(), k.id == SmpCarNet.myCar ? SmpCarCam.REL[0] : 0,
					k.id == SmpCarNet.myCar ? SmpCarCam.REL[1] : 0, k.id == SmpCarNet.myCar ? SmpCarCam.REL[2] : 0,
					SmpCarInput.throttle + 2 * SmpCarInput.brake + 4 * Math.abs(SmpCarInput.steer) + (SmpCarInput.handbrake ? 8 : 0), v.input);
			}
			if (trace || k.id == useCar) {
				boxes(mc, v.px, v.pz);
				if (trace) {
					boxRow(now * 1000, k.id, (int) BOX[0], BOX[1], BOX[2], BOX[3], BOX[4]);
				}
				double ahead = useBefore && useLastZ == useLastZ && v.pz > useLastZ ? v.pz - useLastZ : 0;
				if (k.id == useCar) {
					useLastZ = v.pz;
				}
				if (k.id == useCar && v.pz + ahead >= useZ) {
					useCar = 0;
					net.minecraft.world.phys.HitResult hit = mc.hitResult;
					net.minecraft.world.entity.Entity on = hit instanceof net.minecraft.world.phys.EntityHitResult eh ? eh.getEntity() : null;
					used("{\"t\":" + num(now * 1000) + ",\"car\":" + k.id + ",\"x\":" + num(v.px) + ",\"z\":" + num(v.pz) + ",\"speed\":" + num(v.speed())
						+ ",\"hit\":\"" + (hit == null ? "none" : hit.getType().name()) + "\",\"entity\":\"" + (on == null ? "" : on.getType().toShortString())
						+ "\",\"at\":" + (hit == null ? "null" : "[" + num(hit.getLocation().x) + "," + num(hit.getLocation().y) + "," + num(hit.getLocation().z) + "]")
						+ ",\"boxes\":" + (int) BOX[0] + ",\"boxX\":" + num(BOX[1]) + ",\"boxZ\":" + num(BOX[2])
						+ ",\"picked\":" + (hit instanceof SmpCarPick.CarHit ch ? "{\"car\":" + ch.car + ",\"at\":[" + num(ch.x) + "," + num(ch.y) + "," + num(ch.z) + "]}" : "null")
						+ ",\"box\":" + (on == null ? 0 : SmpCarPick.boxCar(on)) + "}");
					net.minecraft.client.SmpKeys.click(mc.options.keyUse);
				}
			}
		}
		sb.append("]}");
		show(sb.toString());
	}

	private static String list(final double[] v) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; v != null && i < v.length; i++) {
			sb.append(i == 0 ? "" : ",").append(num(v[i]));
		}
		return sb.append(']').toString();
	}

	/** The physics' own angle of each of its wheels (degrees to the right), for the car this client simulates. */
	private static String steerOf(final CarState own) {
		if (own == null) {
			return "[]";
		}
		double[] d = new double[own.steerTan.length];
		for (int i = 0; i < d.length; i++) {
			d[i] = Math.toDegrees(Math.atan(own.steerTan[i]));
		}
		return list(d);
	}

	private static String num(final double v) {
		return Double.isNaN(v) || Double.isInfinite(v) ? "null" : Double.toString(v);
	}

	@JSBody(script = "return /^(localhost|127\\.0\\.0\\.1)$/.test(location.hostname);")
	private static native boolean local();

	@JSBody(params = "s", script = "window.__smpCar = s;")
	private static native void show(String s);

	@JSBody(script = "var a = window.__smpCarAsk; window.__smpCarAsk = null; return typeof a === 'string' ? a : null;")
	private static native String asked();

	@JSBody(script = "return Array.isArray(window.__smpCarTrace);")
	private static native boolean tracing();

	// ---- is the camera's own player drawn, and where (the rider hook is the renderer's: the tests listen in on it)
	private static net.minecraft.client.renderer.entity.player.AvatarRenderer.WebRide listening;
	/** Player models posed this frame and last (entity id → only the arms shown), for the tests (window.__smpCar.posed). */
	private static final java.util.Map<Integer, Boolean> POSED = new java.util.HashMap<>(), POSED_LAST = new java.util.HashMap<>();
	private static int posedFrame = -9, posedLastFrame = -9;

	static void posed(final int id, final boolean armsOnly) {
		if (!HERE) {
			return;
		}
		if (posedFrame != SmpCarNet.frames) {
			posedLastFrame = posedFrame;
			posedFrame = SmpCarNet.frames;
			POSED_LAST.clear();
			POSED_LAST.putAll(POSED);
			POSED.clear();
		}
		POSED.merge(id, armsOnly, (a, b) -> a || b);
	}

	private static String posedJson() {
		// (only what was posed in this frame or the one before: a model no longer drawn is no longer listed)
		java.util.Map<Integer, Boolean> m = new java.util.HashMap<>();
		if (posedLastFrame >= SmpCarNet.frames - 1) {
			m.putAll(POSED_LAST);
		}
		if (posedFrame >= SmpCarNet.frames - 1) {
			POSED.forEach((k, v) -> m.merge(k, v, (a, b) -> a || b));
		}
		StringBuilder sb = new StringBuilder("{");
		m.forEach((k, v) -> sb.append(sb.length() > 1 ? "," : "").append('"').append(k).append("\":").append(v));
		return sb.append('}').toString();
	}

	private static int selfFrame = -9, selfTimes, selfId = -1;
	private static boolean selfArms;
	private static double selfOff, selfBelow;
	private static final double[] SEAT = new double[3];
	private static final org.joml.Quaternionf SEAT_TURN = new org.joml.Quaternionf();

	private static void watchSelf() {
		net.minecraft.client.renderer.entity.player.AvatarRenderer.WebRide theirs = net.minecraft.client.renderer.entity.player.AvatarRenderer.webRide;
		if (theirs == null || theirs == listening) {
			return;
		}
		listening = new net.minecraft.client.renderer.entity.player.AvatarRenderer.WebRide() {
			@Override
			public void extract(final net.minecraft.world.entity.Avatar who, final net.minecraft.client.renderer.entity.state.AvatarRenderState state,
				final float partial) {
				theirs.extract(who, state, partial);
				if (who != Minecraft.getInstance().player) {
					return;
				}
				selfId = state.id;
				selfArms = SmpCarRiders.selfDriving();
				SmpCarNet.Seen seen = SmpCarNet.seen(SmpCarNet.myCar);
				SmpCars.Car car = seen == null ? null : seen.drawn;
				selfOff = selfBelow = Double.NaN;
				if (car != null && car.seat(SmpCarNet.seatOf(car, SmpCarNet.mySeat), SEAT, SEAT_TURN)) {
					// the body's root against the seat's point: how far below it along the seat's up, how far off to the side
					org.joml.Vector3f up = SEAT_TURN.transform(new org.joml.Vector3f(0, 1, 0));
					double dx = state.x - SEAT[0], dy = state.y - SEAT[1], dz = state.z - SEAT[2];
					double along = dx * up.x + dy * up.y + dz * up.z;
					selfBelow = -along;
					selfOff = Math.sqrt(Math.max(0, dx * dx + dy * dy + dz * dz - along * along));
				}
			}

			@Override
			public boolean turn(final net.minecraft.client.renderer.entity.state.AvatarRenderState state, final com.mojang.blaze3d.vertex.PoseStack poseStack) {
				if (state.id == selfId) {                    // the model is being put into the picture (not only looked up)
					selfFrame = SmpCarNet.frames;
					selfTimes++;
				}
				return theirs.turn(state, poseStack);
			}
		};
		net.minecraft.client.renderer.entity.player.AvatarRenderer.webRide = listening;
	}

	private static double packVar(final SmpCarNet.Seen s, final String name) {
		SmpCarVars v = s == null || s.drawn == null ? null : s.drawn.vars();
		return v == null ? 0 : v.get(name, 0);
	}

	// ---- where the client has a car's click boxes (vanilla Interaction entities), beside where the car is drawn (tests)
	private static int useCar;
	private static double useZ;
	private static boolean useBefore;
	private static double useLastZ = Double.NaN;             // (the car's drawn z on the previous frame: one frame's travel)
	private static final double[] BOX = new double[5];

	/** BOX = how many Interaction entities are within 12 blocks of that point, the mean of their positions as the pick
	 * sees them (the entity's own position), and of where this frame would draw them (old to new over the tick). */
	private static void boxes(final Minecraft mc, final double x, final double z) {
		java.util.Arrays.fill(BOX, 0);
		if (mc.level == null) {
			return;
		}
		float part = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof net.minecraft.world.entity.Interaction && Math.abs(e.getX() - x) < 12 && Math.abs(e.getZ() - z) < 12) {
				BOX[0]++;
				BOX[1] += e.getX();
				BOX[2] += e.getZ();
				BOX[3] += e.xo + (e.getX() - e.xo) * part;
				BOX[4] += e.zo + (e.getZ() - e.zo) * part;
			}
		}
		for (int i = 1; i < 5 && BOX[0] > 0; i++) {
			BOX[i] /= BOX[0];
		}
	}

	@JSBody(params = {"t", "id", "n", "x", "z", "lx", "lz"},
		script = "(window.__smpCarBoxes = window.__smpCarBoxes || []).length < 200000 && window.__smpCarBoxes.push([t, id, n, x, z, lx, lz]);")
	private static native void boxRow(double t, int id, int n, double x, double z, double lx, double lz);

	/** The game's frame times (performance.now) for a test that asked for them by setting window.__smpGf = []. */
	@JSBody(params = "t", script = "var r = window.__smpGf; if (r) { r.push(t); if (r.length > 20000) r.splice(0, 10000); }")
	private static native void gameFrame(double t);

	private static boolean screenHooked;

	/** The HUD kit's slots now (GUI pixels), for the car HUD's overlap checks. */
	private static String slots() {
		Minecraft mc = Minecraft.getInstance();
		int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
		StringBuilder b = new StringBuilder("{\"gui\":[" + w + "," + h + "]");
		for (SmpHudKit.Slot s : SmpHudKit.Slot.values()) {
			SmpHudKit.Rect r = SmpHudKit.slot(s, w, h);
			b.append(",\"").append(s.name()).append("\":[").append(r.x0()).append(',').append(r.y0()).append(',')
				.append(r.x1()).append(',').append(r.y1()).append(']');
		}
		return b.append(",\"stacked\":").append(SmpHudKit.stacked(mc)).append('}').toString();
	}

	/** A name tag drawn this frame [ms, entity type, custom name], at most one row per type and name each second. */
	@JSBody(params = {"t", "type", "name"},
		script = "var r = (window.__smpNames = window.__smpNames || []), k = type + '|' + name, l = (window.__smpNamesLast = window.__smpNamesLast || {});"
			+ " if ((l[k] || -1e9) < t - 1000 && r.length < 2000) { l[k] = t; r.push([t, type, name]); }")
	private static native void nameRow(double t, String type, String name);

	/** One row per screen change [ms, screen (- none), mouse grabbed before, riding], with the JS stack (local pages only). */
	@JSBody(params = {"t", "s", "grabbed", "riding"},
		script = "var r = (window.__smpScreens = window.__smpScreens || []); if (r.length < 2000) "
			+ "r.push([t, s, grabbed, riding, (new Error().stack || '').split('\\n').slice(2, 14).join(' | ')]);")
	private static native void screenRow(double t, String s, boolean grabbed, boolean riding);

	@JSBody(params = "s", script = "window.__smpCarUsed = s;")
	private static native void used(String s);

	@JSBody(params = {"t", "id", "x", "y", "z", "yaw", "speed", "rx", "ry", "rz", "keys", "input"},
		script = "if (window.__smpCarTrace.length < 200000) { window.__smpCarTrace.push([t, id, x, y, z, yaw, speed, rx, ry, rz, keys, input]); }")
	private static native void row(double t, int id, double x, double y, double z, double yaw, double speed, double rx, double ry, double rz,
		double keys, int input);
}
