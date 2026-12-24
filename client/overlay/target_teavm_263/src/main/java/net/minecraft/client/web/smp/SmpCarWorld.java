// SMP cars (docs/CARS-PLAN.md § Driving client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.net.CarBlocks;
import fun.cuzzilla.smp.cars.physics.Surfaces;
import fun.cuzzilla.smp.cars.physics.World;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * This client's blocks as the physics core reads them. It must answer exactly as the server's adapter does (smp-polish
 * CarNet.PaperWorld), question by question, or the driver's simulation and the server's re-simulation part ways:
 *
 * <ul>
 * <li>shape: nothing outside the world's height; UNKNOWN in a chunk that isn't loaded; nothing for air and for a block
 * whose collision shape is empty; else the collision shape's boxes in the game's own order (VoxelShape.toAabbs), at
 * most MAX_BOXES.</li>
 * <li>surface: {@link CarBlocks#surface} of the block's id; GROUND where nothing is loaded.</li>
 * <li>fluid: lava; water for water, a bubble column, kelp, seagrass and anything waterlogged.</li>
 * <li>fluidHeight: by the block's "level" where it has one (what Bukkit calls Levelled), else 1; 0 where not loaded.</li>
 * </ul>
 *
 * What a block state answers never changes, so it is worked out once per state (shapes that depend on the place, like
 * bamboo's offset or a moving shulker lid, are asked every time).
 */
final class SmpCarWorld implements World {
	/** One block state's answers. */
	private static final class Info {
		double[] boxes;                 // null = ask the level every time
		int count;
		int surface, fluid;
		double fluidHeight;
	}

	private static final IdentityHashMap<BlockState, Info> INFO = new IdentityHashMap<>();
	private ClientLevel level;
	private int minY, maxY;
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	// the chunk asked last (a car asks about the same few chunks thousands of times a frame); dropped every frame
	private LevelChunk lastChunk;
	private int lastCx = Integer.MIN_VALUE, lastCz;
	static long asked;                  // for the debug overlay and the tests
	/** Questions this frame about a place whose chunk isn't here (the car's world ends there for now). */
	static int unloaded;

	/** Every frame: the level the player is in now. */
	void level(final ClientLevel l) {
		level = l;
		unloaded = 0;
		lastChunk = null;
		lastCx = Integer.MIN_VALUE;
		if (l != null) {
			minY = l.getMinY();
			maxY = l.getMaxY();
		}
	}

	private BlockState at(final int x, final int y, final int z) {
		int cx = x >> 4, cz = z >> 4;
		if (cx != lastCx || cz != lastCz) {
			lastChunk = level == null ? null : level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
			lastCx = cx;
			lastCz = cz;
		}
		if (lastChunk == null) {
			unloaded++;
			return null;
		}
		return lastChunk.getBlockState(pos.set(x, y, z));
	}

	private Info info(final BlockState s) {
		Info i = INFO.get(s);
		if (i == null) {
			i = describe(s);
			INFO.put(s, i);
		}
		return i;
	}

	private static Info describe(final BlockState s) {
		Info i = new Info();
		Block b = s.getBlock();
		i.surface = CarBlocks.surface(BuiltInRegistries.BLOCK.getKey(b).getPath());
		if (b == Blocks.LAVA) {
			i.fluid = FLUID_LAVA;
		} else if (b == Blocks.WATER || b == Blocks.BUBBLE_COLUMN || b == Blocks.KELP || b == Blocks.KELP_PLANT || b == Blocks.SEAGRASS
			|| b == Blocks.TALL_SEAGRASS || s.hasProperty(BlockStateProperties.WATERLOGGED) && s.getValue(BlockStateProperties.WATERLOGGED)) {
			i.fluid = FLUID_WATER;
		} else {
			i.fluid = FLUID_NONE;
		}
		i.fluidHeight = 1.0;
		for (Property<?> p : s.getProperties()) {
			if (p instanceof IntegerProperty ip && p.getName().equals("level")) {
				i.fluidHeight = CarBlocks.fluidHeight(s.getValue(ip));
			}
		}
		if (s.isAir()) {
			i.boxes = new double[0];
		} else if (!s.hasOffsetFunction() && !b.hasDynamicShape()) {
			i.boxes = new double[6 * MAX_BOXES];
			// (a static shape doesn't look at the level or the place)
			i.count = boxes(s.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO), i.boxes);
		}
		return i;
	}

	private static int boxes(final VoxelShape shape, final double[] out) {
		if (shape.isEmpty()) {
			return 0;
		}
		List<AABB> list = shape.toAabbs();
		int n = 0;
		for (AABB bb : list) {
			if (n == MAX_BOXES) {
				break;
			}
			int o = n++ * 6;
			out[o] = bb.minX;
			out[o + 1] = bb.minY;
			out[o + 2] = bb.minZ;
			out[o + 3] = bb.maxX;
			out[o + 4] = bb.maxY;
			out[o + 5] = bb.maxZ;
		}
		return n;
	}

	@Override
	public int shape(final int x, final int y, final int z, final double[] out) {
		int n = blockShape(x, y, z, out);
		if (level == null || y < minY || y > maxY) {
			return n;
		}
		// past the world border: its wall, as the server's PaperWorld adds it (cars.physics.Border; vanilla syncs the border)
		net.minecraft.world.level.border.WorldBorder wb = level.getWorldBorder();
		return fun.cuzzilla.smp.cars.physics.Border.clip(wb.getMinX(), wb.getMinZ(), wb.getMaxX(), wb.getMaxZ(), x, z, n, out);
	}

	private int blockShape(final int x, final int y, final int z, final double[] out) {
		asked++;
		if (y < minY || y > maxY) {
			return 0;
		}
		BlockState s = at(x, y, z);
		if (s == null) {
			return UNKNOWN;
		}
		Info i = info(s);
		if (i.boxes == null) {              // its shape depends on where it is: the level's own answer (in the cell's own measure)
			return boxes(s.getCollisionShape(level, pos.set(x, y, z)), out);
		}
		if (i.count > 0) {
			System.arraycopy(i.boxes, 0, out, 0, i.count * 6);
		}
		return i.count;
	}

	@Override
	public int surface(final int x, final int y, final int z) {
		BlockState s = at(x, y, z);
		return s == null ? Surfaces.GROUND : info(s).surface;
	}

	@Override
	public int fluid(final int x, final int y, final int z) {
		BlockState s = at(x, y, z);
		return s == null ? FLUID_NONE : info(s).fluid;
	}

	@Override
	public double fluidHeight(final int x, final int y, final int z) {
		BlockState s = at(x, y, z);
		return s == null ? 0 : info(s).fluidHeight;
	}

	/**
	 * Tests (the world-adapter parity check): the answers for the block states numbered from..to-1 as text, the same
	 * words as the server's "car-blocks" hook, one line each; a shape that depends on the place is taken at x, y, z.
	 * Empty past the last state.
	 */
	static String describeText(final int from, final int to, final int x, final int y, final int z) {
		StringBuilder sb = new StringBuilder();
		BlockPos at = new BlockPos(x, y, z);
		double[] placed = new double[6 * MAX_BOXES];
		for (int id = from; id < to && id < Block.BLOCK_STATE_REGISTRY.size(); id++) {
			BlockState s = Block.BLOCK_STATE_REGISTRY.byId(id);
			if (s == null) {
				continue;
			}
			Info i = describe(s);
			double[] boxes = i.boxes;
			int count = i.count;
			if (boxes == null) {
				boxes = placed;
				count = boxes(s.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, at), placed);
			}
			sb.append(net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(s)).append('|').append(i.surface).append(' ')
				.append(i.fluid).append(' ').append(Double.doubleToLongBits(i.fluidHeight)).append(' ').append(count);
			for (int k = 0; k < count * 6; k++) {
				sb.append(' ').append(Double.doubleToLongBits(boxes[k]));
			}
			sb.append('\n');
		}
		return sb.toString();
	}
}
