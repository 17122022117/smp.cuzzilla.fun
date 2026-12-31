// smp.cuzzilla.fun: the limiter at the end of all game sound (an AudioWorklet; overlay SmpOut puts it in, post_stage.py ships it).
// Several loud sounds at once add up to more than a loudspeaker can take, and the browser cuts the rest off (it crackles).
// The original game asks its sound library for a limiter; this one has that library's values: 1 ms look-ahead, 2 ms hold, 200 ms
// to let go. Below the limit every sample comes out exactly as it went in, 1 ms later.
class SmpLimiter extends AudioWorkletProcessor {
	constructor() {
		super();
		const L = this.L = Math.max(1, Math.round(sampleRate * 0.001));
		this.W = L + Math.round(sampleRate * 0.002) + 1;           // a peak holds the gain down from the moment it is seen until 2 ms after it left
		this.back = 1 - Math.exp(-1 / (sampleRate * 0.2));
		this.TOP = 0.985;
		let size = 1;
		while (size < this.W + 2) { size *= 2; }
		this.mask = size - 1;
		this.l = new Float32Array(size); this.r = new Float32Array(size);     // the sound on its way
		this.at = new Float64Array(size); this.low = new Float64Array(size);  // smallest gain of the last W samples: a queue
		this.head = 0; this.tail = 0;
		this.env = 1; this.ramp = new Float64Array(L).fill(1); this.sum = L; this.ones = L;
		this.n = 0;
	}
	process(inputs, outputs) {
		const input = inputs[0], out = outputs[0], ol = out[0], or = out[1] || out[0], size = ol.length;
		const il = input[0], ir = input[1] || il, TOP = this.TOP, L = this.L, mask = this.mask;
		let n = this.n;
		for (let i = 0; i < size; i++, n++) {
			const a = il ? il[i] : 0, b = ir ? ir[i] : 0, at = n % (mask + 1), go = (n + mask + 1 - L) % (mask + 1);
			this.l[at] = a; this.r[at] = b;
			const p = Math.max(Math.abs(a), Math.abs(b));
			if (p > TOP) {                                        // (nothing to remember for a sample that needs no gain)
				const want = TOP / p;
				while (this.tail > this.head && this.low[(this.tail - 1) & mask] >= want) { this.tail--; }
				this.at[this.tail & mask] = n; this.low[this.tail & mask] = want; this.tail++;
			}
			while (this.tail > this.head && this.at[this.head & mask] <= n - this.W) { this.head++; }
			const need = this.tail > this.head ? this.low[this.head & mask] : 1;
			let env = this.env + (1 - this.env) * this.back;
			if (env > 0.99999) { env = 1; }
			if (need < env) { env = need; }
			this.env = env;
			const k = n % L;                                      // the mean of the last L: down in a straight line of 1 ms
			this.sum += env - this.ramp[k]; this.ramp[k] = env;
			this.ones = env === 1 ? this.ones + 1 : 0;
			if (this.ones >= L) { this.sum = L; ol[i] = this.l[go]; or[i] = this.r[go]; }
			else { const g = this.sum / L; ol[i] = this.l[go] * g; or[i] = this.r[go] * g; }
		}
		this.n = n;
		return true;
	}
}
registerProcessor("smp-limiter", SmpLimiter);
