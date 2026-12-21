package net.minecraft.client.web.smp;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;
import org.teavm.jso.webaudio.AudioBuffer;

/**
 * Sounds that come from a resource pack (the gun pack, smpguns:*). Upstream webcraft only plays VANILLA sounds: it
 * looks each one up by hash in Mojang's asset index and fetches it from the site, so a pack's sounds were silent (every
 * gunshot, reload click and hitmarker; owner 2026-12-14). Here a sound that isn't in the index is read from the
 * resource packs and decoded in the browser. Decoding at 48 kHz also takes TaCZ's 192 kHz shots down to a sane size.
 * Hook: SoundBufferLibrary.getCompleteBuffer (client/apply_smp.py EDITS).
 */
public final class SmpAudio {
	/**
	 * Decoded buffers kept (LRU by bytes, like upstream's 32 MB cache for vanilla sounds). Counted by size, not number:
	 * the pack's 966 sounds decode to 285 MB at 48 kHz (a reload or an inspect is up to 8 s, 3 MB), and the old cap of
	 * 160 buffers could hold 167 MB, too much next to the game on a phone. 48 MB keeps every sound of a few guns warm
	 * (one gun's whole set is ~5-12 MB); a sound pushed out is decoded again the next time it plays.
	 */
	static final long BUDGET = 48L << 20;
	private static long held;
	private static final Map<String, AudioBuffer> DECODED = new LinkedHashMap<>(64, 0.75f, true);

	static long bytes(final AudioBuffer b) {
		return (long) b.getLength() * b.getNumberOfChannels() * 4L;
	}

	private static void keep(final String key, final AudioBuffer b) {
		AudioBuffer old = DECODED.put(key, b);
		held += bytes(b) - (old == null ? 0 : bytes(old));
		java.util.Iterator<Map.Entry<String, AudioBuffer>> it = DECODED.entrySet().iterator();
		while (held > BUDGET && DECODED.size() > 1 && it.hasNext()) {
			Map.Entry<String, AudioBuffer> e = it.next();
			if (e.getKey().equals(key)) {
				continue;
			}
			held -= bytes(e.getValue());
			it.remove();
		}
	}
	private static final Map<String, java.util.List<Consumer<AudioBuffer>>> PENDING = new java.util.HashMap<>();

	private SmpAudio() {
	}

	@JSFunctor
	interface Decoded extends JSObject {
		void done(AudioBuffer buffer);
	}

	/** True when this is a pack sound and it is being loaded here (done gets the buffer, or null on failure). */
	public static boolean load(final ResourceProvider resources, final Identifier location, final Consumer<AudioBuffer> done) {
		if (resources == null) {
			return false;
		}
		String key = location.toString();
		AudioBuffer hit = DECODED.get(key);
		if (hit != null) {
			done.accept(hit);
			return true;
		}
		java.util.List<Consumer<AudioBuffer>> waiting = PENDING.get(key);
		if (waiting != null) {
			waiting.add(done);
			return true;
		}
		byte[] bytes;
		try {
			Optional<Resource> r = resources.getResource(location);
			if (r.isEmpty()) {
				return false;
			}
			try (InputStream in = r.get().open()) {
				bytes = in.readAllBytes();
			}
		} catch (Throwable t) {
			System.out.println("[smp] pack sound " + key + ": " + t);
			return false;
		}
		waiting = new java.util.ArrayList<>();
		waiting.add(done);
		PENDING.put(key, waiting);
		Int8Array data = new Int8Array(bytes.length);
		data.set(bytes);
		decode(data, buffer -> {
			java.util.List<Consumer<AudioBuffer>> all = PENDING.remove(key);
			if (buffer != null) {
				keep(key, buffer);
			} else {
				System.out.println("[smp] pack sound failed to decode: " + key);
			}
			if (all != null) {
				for (Consumer<AudioBuffer> c : all) {
					c.accept(buffer);
				}
			}
		});
		return true;
	}

	/** After a resource reload: the packs may have changed. */
	public static void forget() {
		DECODED.clear();
		held = 0;
	}

	@JSBody(params = {"data", "cb"}, script = "try {"
		+ " var C = window.__smpDecodeCtx || (window.__smpDecodeCtx = new (window.OfflineAudioContext || window.webkitOfflineAudioContext)(2, 1, 48000));"
		+ " var buf = data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength);"
		+ " C.decodeAudioData(buf, function (b) { cb(b); }, function () { cb(null); });"
		+ "} catch (e) { cb(null); }")
	private static native void decode(Int8Array data, Decoded cb);
}
