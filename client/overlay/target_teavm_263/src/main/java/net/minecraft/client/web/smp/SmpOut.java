// SMP: where all game sound goes out (smp overlay, not upstream).

package net.minecraft.client.web.smp;

import org.teavm.jso.JSBody;
import org.teavm.jso.webaudio.AudioContext;
import org.teavm.jso.webaudio.AudioNode;

/**
 * One output for the game, the guns and the cars, with one limiter (client/smp-limiter.js) at its end, as the original
 * game's sound library has one. Until the limiter is loaded, and in a browser without AudioWorklet, sound goes out as before.
 * Voice has its own output and limiter (client/smp-voice.js).
 *
 * On the page: window.__smpOut.context(), the shared AudioContext (the browser's own sample rate); .input(ctx), what to
 * connect to instead of ctx.destination. Nobody may close or suspend the shared one: whoever plays next resumes it.
 */
public final class SmpOut {
	private SmpOut() {
	}

	/** The shared AudioContext; made here if there is none yet. */
	public static AudioContext context() {
		install();
		return shared();
	}

	/** What a sound connects to instead of the context's destination. */
	public static AudioNode input(final AudioContext ctx) {
		install();
		return in(ctx);
	}

	@JSBody(params = "ctx", script = "return window.__smpOut.input(ctx);")
	private static native AudioNode in(AudioContext ctx);

	@JSBody(script = "return window.__smpOut.context();")
	private static native AudioContext shared();

	/** At boot, before the first sound of a car or gun. The guns' effects make their context at the first key: the same one. */
	@JSBody(script = "if (window.__smpOut) { return; } var ctx = null;"
		+ " window.__smpOut = Object.freeze({"
		+ "  context: function () { if (!ctx) { ctx = window.__smpFxCtx || new (window.AudioContext || window.webkitAudioContext)();"
		+ "   window.__smpFxCtx = ctx; } return ctx; },"
		+ "  input: function (c) { if (c.__smpIn) { return c.__smpIn; } var g = c.__smpIn = c.createGain(); g.connect(c.destination);"
		+ "   if (!c.audioWorklet || !window.AudioWorkletNode) { return g; }"
		+ "   c.audioWorklet.addModule('smp-limiter.js').then(function () {"
		+ "    var n = new AudioWorkletNode(c, 'smp-limiter', { numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [2],"
		+ "     channelCount: 2, channelCountMode: 'explicit', channelInterpretation: 'speakers' });"
		+ "    n.onprocessorerror = function () { console.warn('[smp] sound limiter stopped'); g.disconnect(); g.connect(c.destination); };"
		+ "    n.connect(c.destination); g.disconnect(); g.connect(n); c.__smpLimiter = n;"
		+ "   }).catch(function (e) { console.warn('[smp] no sound limiter: ' + e); }); return g; } });")
	static native void install();
}
