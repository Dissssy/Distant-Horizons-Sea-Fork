/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.common.wrappers.worldGeneration;

#if MC_VER <= MC_26_2_0

/** only used for MC 26.3 and newer, see the 26.3 branch of this file */
public final class FastDensityGraph { }
#else

import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;

/** Exact, faster copy of MC 26.3's density sampler for single-point sampling; unknown sampler classes fall back to Minecraft. */
public final class FastDensityGraph
{
	//=======//
	// nodes //
	//=======//

	public abstract static class Node
	{
		public int id;
		boolean registered;
		/** the Minecraft sampler this node was built from (used for diagnostics) */
		Object source;
		public abstract float eval(Ev ev, int x, int y, int z);
		public abstract List<Node> children();
	}

	/** per-thread evaluation state (only the cache) */
	public static final class Ev
	{
		final float[] cacheVal;
		final long[] cacheKey;
		final boolean[] cacheHas;
		/** per interpolated node: direct-mapped cache of cell-corner values (key, value) */
		final long[][] cornerKey;
		final float[][] cornerVal;
		public long cornerHits, cornerMisses;
		/** per spline node: scratch for its coordinate values */
		final float[][] splineScratch;
		/** Minecraft sampler context for opaque nodes (one per thread, like Minecraft's own) */
		SamplerContext vanillaContext;
		/** above zero inside an interpolated node's input, where Minecraft uses sampleVolume (some mods round differently there) */
		int volumeDepth;
		final boolean[] cacheVolume;
		DensityBuffer pointBuffer;
		Ev(int caches, int interps, int[] splineCoordCounts)
		{
			this.splineScratch = new float[splineCoordCounts.length][];
			for (int i = 0; i < splineCoordCounts.length; i++) this.splineScratch[i] = new float[splineCoordCounts[i]];
			this.cacheVal = new float[caches]; this.cacheKey = new long[caches]; this.cacheHas = new boolean[caches]; this.cacheVolume = new boolean[caches];
			this.cornerKey = new long[interps][CORNER_CACHE]; this.cornerVal = new float[interps][CORNER_CACHE];
			for (long[] k : this.cornerKey) Arrays.fill(k, Long.MIN_VALUE);
		}
	}
	static final int CORNER_CACHE = 4096; // power of two
	
	static long posKey(int x, int y, int z) { return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (long) (y & 0xFFF); }

	public static final class Const extends Node
	{ public final float v; Const(float v) { this.v = v; } public float eval(Ev e, int x, int y, int z) { return this.v; } public List<Node> children() { return List.of(); } }

	public enum BinOp { ADD, SUB, MUL, DIV, MIN, MAX }
	public static final class Bin extends Node
	{
		public final BinOp op; public final Node a, b; public final float bound; // bound: rightMin for MIN, rightMax for MAX
		Bin(BinOp op, Node a, Node b, float bound) { this.op = op; this.a = a; this.b = b; this.bound = bound; }
		public float eval(Ev e, int x, int y, int z)
		{
			float l = this.a.eval(e, x, y, z);
			switch (this.op)
			{
				case ADD: return l + this.b.eval(e, x, y, z);
				case SUB: return l - this.b.eval(e, x, y, z);
				case MUL: return l == 0.0f ? 0.0f : l * this.b.eval(e, x, y, z);
				case DIV: return l == 0.0f ? 0.0f : l / this.b.eval(e, x, y, z);
				case MIN: return l <= this.bound ? l : Math.min(l, this.b.eval(e, x, y, z));
				default:  return l >= this.bound ? l : Math.max(l, this.b.eval(e, x, y, z));
			}
		}
		public List<Node> children() { return List.of(this.a, this.b); }
	}

	public enum ConstOp { ADD, MUL, SUB_FROM, DIV_FROM, MIN, MAX }
	/** ADD: a+c, MUL: a*c, SUB_FROM: c-a, DIV_FROM: c/a, MIN: min(a,c), MAX: max(a,c) */
	public static final class ConstBin extends Node
	{
		public final ConstOp op; public final Node a; public final float c;
		ConstBin(ConstOp op, Node a, float c) { this.op = op; this.a = a; this.c = c; }
		public float eval(Ev e, int x, int y, int z)
		{
			float v = this.a.eval(e, x, y, z);
			switch (this.op)
			{
				case ADD: return v + this.c;
				case MUL: return v * this.c;
				case SUB_FROM: return this.c - v;
				case DIV_FROM: return this.c / v;
				case MIN: return Math.min(v, this.c);
				default: return Math.max(v, this.c);
			}
		}
		public List<Node> children() { return List.of(this.a); }
	}

	public enum UnOp { ABS, SQUARE, CUBE, SQRT, LEAKY, RECIPROCAL, NEGATE, SQUEEZE, LOG, SIGN }
	public static final class Un extends Node
	{
		public final UnOp op; public final Node a; public final float factor;
		Un(UnOp op, Node a, float factor) { this.op = op; this.a = a; this.factor = factor; }
		public float eval(Ev e, int x, int y, int z)
		{
			float v = this.a.eval(e, x, y, z);
			switch (this.op)
			{
				case ABS: return Math.abs(v);
				case SQUARE: return v * v;
				case CUBE: return v * v * v;
				case SQRT: return (float) Math.sqrt(v);
				case LEAKY: return v > 0.0f ? v : v * this.factor;
				case RECIPROCAL: return 1.0f / v;
				case NEGATE: return -v;
				case SQUEEZE: { float c = clampF(v, -1.0f, 1.0f); return c / 2.0f - c * c * c / 24.0f; }
				case LOG: return (float) Math.log(v);
				default: return Math.signum(v);
			}
		}
		public List<Node> children() { return List.of(this.a); }
	}

	public static final class Clamp extends Node
	{
		public final Node a; public final float min, max;
		Clamp(Node a, float min, float max) { this.a = a; this.min = min; this.max = max; }
		public float eval(Ev e, int x, int y, int z) { return clampF(this.a.eval(e, x, y, z), this.min, this.max); }
		public List<Node> children() { return List.of(this.a); }
	}

	/** first/second may be null, in which case the constants are used */
	public static final class Lerp extends Node
	{
		public final Node alpha, first, second; public final float cFirst, cSecond;
		Lerp(Node alpha, Node first, float cFirst, Node second, float cSecond) { this.alpha = alpha; this.first = first; this.cFirst = cFirst; this.second = second; this.cSecond = cSecond; }
		public float eval(Ev e, int x, int y, int z)
		{
			float t = this.alpha.eval(e, x, y, z);
			if (t == 0.0f) return this.first != null ? this.first.eval(e, x, y, z) : this.cFirst;
			if (t == 1.0f) return this.second != null ? this.second.eval(e, x, y, z) : this.cSecond;
			float a = this.first != null ? this.first.eval(e, x, y, z) : this.cFirst;
			float b = this.second != null ? this.second.eval(e, x, y, z) : this.cSecond;
			return a + t * (b - a);
		}
		public List<Node> children()
		{
			List<Node> l = new ArrayList<>(); l.add(this.alpha);
			if (this.first != null) l.add(this.first);
			if (this.second != null) l.add(this.second);
			return l;
		}
	}

	public static final class Gradient extends Node
	{
		public final int axis, from, min, max; public final float fromValue, factor;
		Gradient(int axis, int from, int min, int max, float fromValue, float factor) { this.axis = axis; this.from = from; this.min = min; this.max = max; this.fromValue = fromValue; this.factor = factor; }
		public float eval(Ev e, int x, int y, int z)
		{
			int c = this.axis == 0 ? x : this.axis == 1 ? y : z;
			int d = Math.min(Math.max(c, this.min), this.max) - this.from;
			return this.fromValue + (float) d * this.factor;
		}
		public List<Node> children() { return List.of(); }
	}

	/** inRange/outRange may be null, in which case the constants are used */
	public static final class RangeChoice extends Node
	{
		public final Node input, inRange, outRange; public final float min, max, cIn, cOut;
		RangeChoice(Node input, float min, float max, Node inRange, float cIn, Node outRange, float cOut) { this.input = input; this.min = min; this.max = max; this.inRange = inRange; this.cIn = cIn; this.outRange = outRange; this.cOut = cOut; }
		public float eval(Ev e, int x, int y, int z)
		{
			float v = this.input.eval(e, x, y, z);
			if (v >= this.min && v < this.max) return this.inRange != null ? this.inRange.eval(e, x, y, z) : this.cIn;
			return this.outRange != null ? this.outRange.eval(e, x, y, z) : this.cOut;
		}
		public List<Node> children()
		{
			List<Node> l = new ArrayList<>(); l.add(this.input);
			if (this.inRange != null) l.add(this.inRange);
			if (this.outRange != null) l.add(this.outRange);
			return l;
		}
	}

	/** picks samplers[i] for the first threshold the input is below, otherwise the last sampler */
	public static final class IntervalSelect extends Node
	{
		public final Node input; public final float[] thresholds; public final Node[] samplers;
		IntervalSelect(Node input, float[] thresholds, Node[] samplers) { this.input = input; this.thresholds = thresholds; this.samplers = samplers; }
		public float eval(Ev e, int x, int y, int z)
		{
			float v = this.input.eval(e, x, y, z);
			for (int i = 0; i < this.thresholds.length; i++)
			{
				if (v < this.thresholds[i]) return this.samplers[i].eval(e, x, y, z);
			}
			return this.samplers[this.samplers.length - 1].eval(e, x, y, z);
		}
		public List<Node> children() { List<Node> l = new ArrayList<>(); l.add(this.input); l.addAll(Arrays.asList(this.samplers)); return l; }
	}

	/** distance from (x, y, z) to a fixed point; metric: 0 euclidean, 1 euclidean squared, 2 manhattan, 3 chebyshev */
	public static final class DistanceToPoint extends Node
	{
		public final int px, py, pz, metric;
		DistanceToPoint(int px, int py, int pz, int metric) { this.px = px; this.py = py; this.pz = pz; this.metric = metric; }
		public float eval(Ev e, int x, int y, int z)
		{
			float dx = (float) (this.px - x), dy = (float) (this.py - y), dz = (float) (this.pz - z);
			switch (this.metric)
			{
				case 0: return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
				case 1: return dx * dx + dy * dy + dz * dz;
				case 2: return Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
				default: return Math.max(Math.max(Math.abs(dx), Math.abs(dy)), Math.abs(dz));
			}
		}
		public List<Node> children() { return List.of(); }
	}
	
	/** vanilla's end_islands: (islandHeight(x / 8, z / 8) - 8) / 128, islands from 2D simplex noise */
	public static final class EndIslands extends Node
	{
		final byte[] perms; final double ox, oy; public int memoSlot;
		static final double SQRT_3 = Math.sqrt(3.0), F2 = 0.5 * (SQRT_3 - 1.0), G2 = (3.0 - SQRT_3) / 6.0;
		EndIslands(byte[] perms, double ox, double oy) { this.perms = perms; this.ox = ox; this.oy = oy; }
		public float eval(Ev e, int x, int y, int z)
		{
			int cx = x / 8, cz = z / 8;
			long key = posKey(cx, 0, cz);
			int h = (int) ((key * 0x9E3779B97F4A7C15L) >>> (64 - 12)) & (CORNER_CACHE - 1);
			long[] keys = e.cornerKey[this.memoSlot];
			if (keys[h] == key) return e.cornerVal[this.memoSlot][h];
			float v = (this.heightValue(cx, cz) - 8.0f) / 128.0f;
			keys[h] = key; e.cornerVal[this.memoSlot][h] = v;
			return v;
		}
		float heightValue(int x, int z)
		{
			int hx = x / 2, hz = z / 2, rx = x % 2, rz = z % 2;
			float best = -100.0f;
			for (int i = -12; i <= 12; i++)
			{
				for (int j = -12; j <= 12; j++)
				{
					long px = hx + i, pz = hz + j;
					if (px * px + pz * pz > 4096L && this.simplex((double) px, (double) pz) < -0.9f)
					{
						float m = (Math.abs((float) px) * 3439.0f + Math.abs((float) pz) * 147.0f) % 13.0f + 9.0f;
						float dx = (float) (rx - i * 2), dz = (float) (rz - j * 2);
						float v = 100.0f - (float) Math.sqrt(dx * dx + dz * dz) * m;
						v = clampF(v, -100.0f, 80.0f);
						best = Math.max(best, v);
					}
				}
			}
			return best;
		}
		int p(int i) { return this.perms[i & 255] & 255; }
		static double corner(int g, double x, double y, double z, double max)
		{
			double t = max - x * x - y * y - z * z;
			if (t < 0.0) return 0.0;
			t *= t;
			return t * t * ((double) Perlin.GX[g] * x + (double) Perlin.GY[g] * y + (double) Perlin.GZ[g] * z);
		}
		float simplex(double x, double y)
		{
			double px = x + this.ox, py = y + this.oy;
			double s = (px + py) * F2;
			int i = (int) Math.floor(px + s), j = (int) Math.floor(py + s);
			double t = (double) (i + j) * G2;
			double x0 = px - ((double) i - t), y0 = py - ((double) j - t);
			int i1, j1;
			if (x0 > y0) { i1 = 1; j1 = 0; } else { i1 = 0; j1 = 1; }
			double x1 = x0 - (double) i1 + G2, y1 = y0 - (double) j1 + G2;
			double x2 = x0 - 1.0 + 2.0 * G2, y2 = y0 - 1.0 + 2.0 * G2;
			int ii = i & 255, jj = j & 255;
			int g0 = this.p(ii + this.p(jj)) % 12;
			int g1 = this.p(ii + i1 + this.p(jj + j1)) % 12;
			int g2 = this.p(ii + 1 + this.p(jj + 1)) % 12;
			double n0 = corner(g0, x0, y0, 0.0, 0.5), n1 = corner(g1, x1, y1, 0.0, 0.5), n2 = corner(g2, x2, y2, 0.0, 0.5);
			return (float) (70.0 * (n0 + n1 + n2));
		}
		public List<Node> children() { return List.of(); }
	}
	
	/** evaluates the input with some coordinates fixed (vanilla's slice samplers); Integer.MIN_VALUE = not fixed */
	public static final class Slice extends Node
	{
		public final Node input; public final int fx, fy, fz;
		Slice(Node input, int fx, int fy, int fz) { this.input = input; this.fx = fx; this.fy = fy; this.fz = fz; }
		public float eval(Ev e, int x, int y, int z)
		{
			return this.input.eval(e,
				this.fx == Integer.MIN_VALUE ? x : this.fx,
				this.fy == Integer.MIN_VALUE ? y : this.fy,
				this.fz == Integer.MIN_VALUE ? z : this.fz);
		}
		public List<Node> children() { return List.of(this.input); }
	}
	
	/** a sampler we don't copy (ie a mod's density function): evaluated by Minecraft */
	public static final class Opaque extends Node
	{
		public final DensitySampler sampler; public final String className;
		Opaque(DensitySampler sampler) { this.sampler = sampler; this.className = sampler.getClass().getName(); }
		public float eval(Ev e, int x, int y, int z)
		{
			if (e.volumeDepth == 0) return this.sampler.sampleValue(e.vanillaContext, x, y, z);
			// the same path Minecraft takes inside an interpolated node: a (one block) volume
			if (e.pointBuffer == null) e.pointBuffer = DensityBuffer.createUnpooled(1);
			this.sampler.sampleVolume(e.vanillaContext, e.pointBuffer, new DensityVolume(1, 1, 1, x, y, z, 1, 1, 1));
			return e.pointBuffer.get(0);
		}
		public List<Node> children() { return List.of(); }
	}
	
	/** noise.get(x*xz + shiftX, y*ys + shiftY, z*xz + shiftZ); shift nodes may be null (= no shift) */
	public static final class NoiseSample extends Node
	{
		public final NoiseNode noise; public final double xz, ys; public final Node shiftX, shiftY, shiftZ;
		NoiseSample(NoiseNode noise, double xz, double ys, Node sx, Node sy, Node sz) { this.noise = noise; this.xz = xz; this.ys = ys; this.shiftX = sx; this.shiftY = sy; this.shiftZ = sz; }
		public float eval(Ev e, int x, int y, int z)
		{
			double dx = (double) x * this.xz;
			if (this.shiftX != null) dx += (double) this.shiftX.eval(e, x, y, z);
			double dy = (double) y * this.ys;
			if (this.shiftY != null) dy += (double) this.shiftY.eval(e, x, y, z);
			double dz = (double) z * this.xz;
			if (this.shiftZ != null) dz += (double) this.shiftZ.eval(e, x, y, z);
			return this.noise.get(dx, dy, dz);
		}
		public List<Node> children()
		{
			List<Node> l = new ArrayList<>();
			if (this.shiftX != null) l.add(this.shiftX);
			if (this.shiftY != null) l.add(this.shiftY);
			if (this.shiftZ != null) l.add(this.shiftZ);
			return l;
		}
	}

	/** vanilla's shift_b: noise.get(z*0.25, x*0.25, 0) * 4 */
	public static final class ShiftB extends Node
	{
		public final NoiseNode noise;
		ShiftB(NoiseNode noise) { this.noise = noise; }
		public float eval(Ev e, int x, int y, int z)
		{
			return this.noise.get((double) z * 0.25, (double) x * 0.25, 0.0) * 4.0f;
		}
		public List<Node> children() { return List.of(); }
	}

	public static final class Cache extends Node
	{
		public final Node input; public int slot;
		/** true when the subtree never reads Y: then one value serves the whole column (like DH's own cache) */
		public boolean columnCache;
		Cache(Node input) { this.input = input; }
		public float eval(Ev e, int x, int y, int z)
		{
			long key = posKey(x, this.columnCache ? 0 : y, z);
			boolean volume = e.volumeDepth > 0;
			if (e.cacheHas[this.slot] && e.cacheKey[this.slot] == key && e.cacheVolume[this.slot] == volume) return e.cacheVal[this.slot];
			float v = this.input.eval(e, x, y, z);
			e.cacheHas[this.slot] = true; e.cacheKey[this.slot] = key; e.cacheVal[this.slot] = v; e.cacheVolume[this.slot] = volume;
			return v;
		}
		public List<Node> children() { return List.of(this.input); }
	}

	/** trilinear interpolation between the corners of a cellXz x cellY x cellXz cell (vanilla's "interpolated") */
	public static final class Interpolated extends Node
	{
		public final Node input; public final int cellXz, cellY; public int interpSlot;
		Interpolated(Node input, int cellXz, int cellY) { this.input = input; this.cellXz = cellXz; this.cellY = cellY; }
		/** the input at a cell corner, remembered per thread: marching steps, binary search steps and neighbouring columns share corners */
		float corner(Ev e, int x, int y, int z)
		{
			long key = posKey(x, y, z);
			int h = (int) ((key * 0x9E3779B97F4A7C15L) >>> (64 - 12)) & (CORNER_CACHE - 1);
			long[] keys = e.cornerKey[this.interpSlot];
			if (keys[h] == key) { e.cornerHits++; return e.cornerVal[this.interpSlot][h]; }
			e.cornerMisses++;
			e.volumeDepth++;
			float v;
			try { v = this.input.eval(e, x, y, z); }
			finally { e.volumeDepth--; }
			keys[h] = key; e.cornerVal[this.interpSlot][h] = v;
			return v;
		}
		public float eval(Ev e, int x, int y, int z)
		{
			int mx = Math.floorMod(x, this.cellXz), my = Math.floorMod(y, this.cellY), mz = Math.floorMod(z, this.cellXz);
			if (mx == 0 && my == 0 && mz == 0) return this.corner(e, x, y, z);
			int x0 = x - mx, y0 = y - my, z0 = z - mz;
			float c000 = this.corner(e, x0, y0, z0);
			float c100 = this.corner(e, x0 + this.cellXz, y0, z0);
			float c010 = this.corner(e, x0, y0 + this.cellY, z0);
			float c110 = this.corner(e, x0 + this.cellXz, y0 + this.cellY, z0);
			float c001 = this.corner(e, x0, y0, z0 + this.cellXz);
			float c101 = this.corner(e, x0 + this.cellXz, y0, z0 + this.cellXz);
			float c011 = this.corner(e, x0, y0 + this.cellY, z0 + this.cellXz);
			float c111 = this.corner(e, x0 + this.cellXz, y0 + this.cellY, z0 + this.cellXz);
			float tx = (float) mx / (float) this.cellXz, ty = (float) my / (float) this.cellY, tz = (float) mz / (float) this.cellXz;
			return lerp3(tx, ty, tz, c000, c100, c010, c110, c001, c101, c011, c111);
		}
		public List<Node> children() { return List.of(this.input); }
	}

	public static final class Spline extends Node
	{
		public final SplineNode root; public final Node[] coords; public int splineSlot;
		Spline(SplineNode root, Node[] coords) { this.root = root; this.coords = coords; }
		public float eval(Ev e, int x, int y, int z)
		{
			float[] cached = e.splineScratch[this.splineSlot]; // safe to reuse: a spline can't (indirectly) contain itself
			Arrays.fill(cached, Float.NaN);
			return this.root.sample(this, cached, e, x, y, z);
		}
		float coord(int i, float[] cached, Ev e, int x, int y, int z)
		{
			float v = cached[i];
			if (!Float.isNaN(v)) return v;
			v = this.coords[i].eval(e, x, y, z);
			cached[i] = v;
			return v;
		}
		public List<Node> children() { return Arrays.asList(this.coords); }
	}

	/** a spline point: either constant (coordIndex < 0) or a multipoint over coordinate coordIndex */
	public static final class SplineNode
	{
		public int id;
		public float constant;
		public int coordIndex = -1;
		public float[] locations, derivatives;
		public SplineNode[] values;

		float sample(Spline s, float[] cached, Ev e, int x, int y, int z)
		{
			if (this.coordIndex < 0) return this.constant;
			float c = s.coord(this.coordIndex, cached, e, x, y, z);
			int start = findIntervalStart(this.locations, c);
			int last = this.locations.length - 1;
			if (start < 0) return linearExtend(c, this.locations, this.values[0].sample(s, cached, e, x, y, z), this.derivatives, 0);
			if (start == last) return linearExtend(c, this.locations, this.values[last].sample(s, cached, e, x, y, z), this.derivatives, last);
			float loc0 = this.locations[start], loc1 = this.locations[start + 1];
			float t = (c - loc0) / (loc1 - loc0);
			float d0 = this.derivatives[start], d1 = this.derivatives[start + 1];
			float v0 = this.values[start].sample(s, cached, e, x, y, z);
			float v1 = this.values[start + 1].sample(s, cached, e, x, y, z);
			float a = d0 * (loc1 - loc0) - (v1 - v0);
			float b = -d1 * (loc1 - loc0) + (v1 - v0);
			return lerpF(t, v0, v1) + t * (1.0f - t) * lerpF(t, a, b);
		}

		static float linearExtend(float c, float[] locs, float value, float[] ders, int i)
		{
			float d = ders[i];
			return d == 0.0f ? value : value + d * (c - locs[i]);
		}

		/** Mth.binarySearch(0, len, i -> c < locs[i]) - 1 */
		static int findIntervalStart(float[] locs, float c)
		{
			int from = 0, len = locs.length;
			while (len > 0)
			{
				int half = len / 2, mid = from + half;
				if (c < locs[mid]) { len = half; }
				else { from = mid + 1; len -= half + 1; }
			}
			return from - 1;
		}
	}

	//========//
	// noises //
	//========//

	public abstract static class NoiseNode
	{
		public int id;
		public abstract float get(double x, double y, double z);
	}

	public static final class Stack extends NoiseNode
	{
		public final NoiseNode[] noises; public final double[] freqs; public final float[] amps;
		Stack(NoiseNode[] n, double[] f, float[] a) { this.noises = n; this.freqs = f; this.amps = a; }
		public float get(double x, double y, double z)
		{
			float sum = 0.0f;
			for (int i = 0; i < this.noises.length; i++)
			{
				double f = this.freqs[i];
				sum = sum + this.amps[i] * this.noises[i].get(x * f, y * f, z * f);
			}
			return sum;
		}
	}

	public static final class Perlin extends NoiseNode
	{
		public int leafIndex;
		public final byte[] perms; public final double ox, oy, oz;
		/** NaN for plain Perlin; the smear scale for SmearedPerlinNoise */
		public final double fudgeYScale;
		Perlin(byte[] perms, double ox, double oy, double oz, double fudge) { this.perms = perms; this.ox = ox; this.oy = oy; this.oz = oz; this.fudgeYScale = fudge; }

		int p(int i) { return this.perms[i & 255] & 255; }

		public float get(double x, double y, double z)
		{
			double px = wrap(x) + this.ox, py = wrap(y) + this.oy, pz = wrap(z) + this.oz;
			int ix = (int) Math.floor(px), iy = (int) Math.floor(py), iz = (int) Math.floor(pz);
			float fx = (float) (px - ix);
			float fz = (float) (pz - iz);
			if (Double.isNaN(this.fudgeYScale))
			{
				float fy = (float) (py - iy);
				return sampleAndLerp(ix, iy, iz, fx, fy, fz, fy);
			}
			double fyD = py - iy;
			double v = (y >= 0.0 && y < fyD) ? y : fyD;
			double fudge = (double) (int) Math.floor(v / this.fudgeYScale + 1.0000000116860974E-7) * this.fudgeYScale;
			return sampleAndLerp(ix, iy, iz, fx, (float) (fyD - fudge), fz, (float) fyD);
		}

		float sampleAndLerp(int x, int y, int z, float fx, float fy, float fz, float fyLerp)
		{
			int a = p(x), b = p(x + 1);
			int aa = p(a + y), ab = p(a + y + 1), ba = p(b + y), bb = p(b + y + 1);
			float d000 = gradDot(p(aa + z), fx, fy, fz);
			float d100 = gradDot(p(ba + z), fx - 1.0f, fy, fz);
			float d010 = gradDot(p(ab + z), fx, fy - 1.0f, fz);
			float d110 = gradDot(p(bb + z), fx - 1.0f, fy - 1.0f, fz);
			float d001 = gradDot(p(aa + z + 1), fx, fy, fz - 1.0f);
			float d101 = gradDot(p(ba + z + 1), fx - 1.0f, fy, fz - 1.0f);
			float d011 = gradDot(p(ab + z + 1), fx, fy - 1.0f, fz - 1.0f);
			float d111 = gradDot(p(bb + z + 1), fx - 1.0f, fy - 1.0f, fz - 1.0f);
			return lerp3(smoothstep(fx), smoothstep(fyLerp), smoothstep(fz), d000, d100, d010, d110, d001, d101, d011, d111);
		}

		static final int[] GX = {1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0};
		static final int[] GY = {1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1};
		static final int[] GZ = {0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1};
		static float gradDot(int h, float x, float y, float z) { h &= 15; return (float) GX[h] * x + (float) GY[h] * y + (float) GZ[h] * z; }
		static final double HALF_ROUND_OFF = Math.nextDown(1.6777216E7);
		static double wrap(double v)
		{
			if (v >= -HALF_ROUND_OFF && v < HALF_ROUND_OFF) return v;
			return v - Math.floor(v / 3.3554432E7 + 0.5) * 3.3554432E7;
		}
	}

	//=========//
	// helpers //
	//=========//

	static float clampF(float v, float min, float max) { return v < min ? min : Math.min(v, max); }
	static float lerpF(float t, float a, float b) { return a + t * (b - a); }
	static float lerp2(float a1, float a2, float x00, float x10, float x01, float x11) { return lerpF(a2, lerpF(a1, x00, x10), lerpF(a1, x01, x11)); }
	static float lerp3(float a1, float a2, float a3, float x000, float x100, float x010, float x110, float x001, float x101, float x011, float x111)
	{ return lerpF(a3, lerp2(a1, a2, x000, x100, x010, x110), lerp2(a1, a2, x001, x101, x011, x111)); }
	static float smoothstep(float t) { return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f); }

	//=========//
	// builder //
	//=========//

	public final Node root;
	public final List<Node> nodes = new ArrayList<>();          // post-order (children first)
	public final List<NoiseNode> noises = new ArrayList<>();    // post-order
	public final List<Perlin> leaves = new ArrayList<>();
	public final List<SplineNode> splineNodes = new ArrayList<>();
	public final int cacheCount;
	public final Map<String, Integer> classCounts = new TreeMap<>();

	private final Map<Object, Node> nodeMemo = new IdentityHashMap<>();
	private final Map<Object, NoiseNode> noiseMemo = new IdentityHashMap<>();
	private int caches = 0;

	public int interpCount;
	public int columnCaches;
	/** sampler classes evaluated by Minecraft's own sampler, and how often */
	public final Map<String, Integer> opaqueClasses = new TreeMap<>();
	private java.util.function.Supplier<SamplerContext> contextFactory = () -> SamplerContext.builder().enableCaches().build();
	
	/** @param contextFactory makes the per-thread Minecraft sampler context used by opaque nodes */
	public FastDensityGraph(Object vanillaSampler, java.util.function.Supplier<SamplerContext> contextFactory)
	{
		this(vanillaSampler);
		this.contextFactory = contextFactory;
	}
	private int[] splineCoordCounts = new int[0];
	
	public FastDensityGraph(Object vanillaSampler)
	{
		this.root = this.node(vanillaSampler);
		this.cacheCount = this.caches;
		Map<Node, Boolean> memo = new IdentityHashMap<>();
		for (Node n : this.nodes)
		{
			if (n instanceof Interpolated in) in.interpSlot = this.interpCount++;
			if (n instanceof EndIslands en) en.memoSlot = this.interpCount++;
			if (n instanceof Spline sp) { sp.splineSlot = this.splineCoordCounts.length; this.splineCoordCounts = Arrays.copyOf(this.splineCoordCounts, sp.splineSlot + 1); this.splineCoordCounts[sp.splineSlot] = sp.coords.length; }
			if (n instanceof Cache c) { c.columnCache = !usesY(c.input, memo); if (c.columnCache) this.columnCaches++; }
		}
	}
	
	public Ev newEv()
	{
		Ev e = new Ev(this.cacheCount, this.interpCount, this.splineCoordCounts);
		if (!this.opaqueClasses.isEmpty()) e.vanillaContext = this.contextFactory.get();
		return e;
	}
	
	/** true if the node's value can change with Y */
	static boolean usesY(Node n, Map<Node, Boolean> memo)
	{
		Boolean m = memo.get(n);
		if (m != null) return m;
		boolean r;
		if (n instanceof Slice sl && sl.fy != Integer.MIN_VALUE) r = false;
		else if (n instanceof Opaque) r = true; // can't know: assume it reads Y
		else if (n instanceof Gradient g) r = g.axis == 1;
		else if (n instanceof DistanceToPoint) r = true;
		else if (n instanceof NoiseSample s) r = s.ys != 0.0 || s.shiftY != null || anyUsesY(s.children(), memo);
		else if (n instanceof Spline s) r = anyUsesY(Arrays.asList(s.coords), memo);
		else r = anyUsesY(n.children(), memo);
		memo.put(n, r);
		return r;
	}
	static boolean anyUsesY(List<Node> ns, Map<Node, Boolean> memo) { for (Node c : ns) if (usesY(c, memo)) return true; return false; }

	private Node node(Object s)
	{
		Node memo = this.nodeMemo.get(s);
		if (memo != null) return memo;
		Node n;
		try
		{
			n = this.build(s);
		}
		catch (UnsupportedOperationException e)
		{
			if (!(s instanceof DensitySampler)) throw e;
			n = new Opaque((DensitySampler) s);
			this.opaqueClasses.merge(s.getClass().getName(), 1, Integer::sum);
		}
		this.nodeMemo.put(s, n);
		if (n.source == null) n.source = s;
		if (!n.registered) // pass-through samplers (context bound, blend) return an already registered child
		{
			n.registered = true;
			n.id = this.nodes.size();
			this.nodes.add(n);
		}
		return n;
	}

	private Node build(Object s)
	{
		String cn = s.getClass().getName();
		String k = cn.substring(cn.lastIndexOf('.') + 1);
		this.classCounts.merge(k, 1, Integer::sum);
		switch (k)
		{
			case "ConstantFunction$Sampler": return new Const(f(s, "value"));
			case "ContextBoundSampler": return this.node(o(s, "fallbackSampler"));
			case "BlendDensityFunction$Sampler": return this.node(o(s, "input"));
			case "CachingDensitySampler": { Cache c = new Cache(this.node(o(s, "input"))); c.slot = this.caches++; return c; }
			// DH's own cache node (RoughSurfaceDensitySampler's compile path): a plain cache too
			case "RoughSurfaceDensitySampler$DhCachedDensitySampler": { Cache c = new Cache(this.node(o(s, "densitySampler"))); c.slot = this.caches++; return c; }
			case "BinaryFunction$AddSampler": return new Bin(BinOp.ADD, this.node(o(s, "left")), this.node(o(s, "right")), 0);
			case "BinaryFunction$SubSampler": return new Bin(BinOp.SUB, this.node(o(s, "left")), this.node(o(s, "right")), 0);
			case "BinaryFunction$MulSampler": return new Bin(BinOp.MUL, this.node(o(s, "left")), this.node(o(s, "right")), 0);
			case "BinaryFunction$DivSampler": return new Bin(BinOp.DIV, this.node(o(s, "left")), this.node(o(s, "right")), 0);
			case "BinaryFunction$MinSampler": return new Bin(BinOp.MIN, this.node(o(s, "left")), this.node(o(s, "right")), f(s, "rightMinValue"));
			case "BinaryFunction$MaxSampler": return new Bin(BinOp.MAX, this.node(o(s, "left")), this.node(o(s, "right")), f(s, "rightMaxValue"));
			case "BinaryFunction$ConstAddSampler": return new ConstBin(ConstOp.ADD, this.node(o(s, "left")), f(s, "right"));
			case "BinaryFunction$ConstMulSampler": return new ConstBin(ConstOp.MUL, this.node(o(s, "left")), f(s, "right"));
			case "BinaryFunction$ConstMinSampler": return new ConstBin(ConstOp.MIN, this.node(o(s, "left")), f(s, "right"));
			case "BinaryFunction$ConstMaxSampler": return new ConstBin(ConstOp.MAX, this.node(o(s, "left")), f(s, "right"));
			case "BinaryFunction$ConstSubSampler": return new ConstBin(ConstOp.SUB_FROM, this.node(o(s, "right")), f(s, "left"));
			case "BinaryFunction$ConstDivSampler": return new ConstBin(ConstOp.DIV_FROM, this.node(o(s, "right")), f(s, "left"));
			case "UnaryFunction$AbsSampler": return new Un(UnOp.ABS, this.node(o(s, "input")), 0);
			case "UnaryFunction$SquareSampler": return new Un(UnOp.SQUARE, this.node(o(s, "input")), 0);
			case "UnaryFunction$CubeSampler": return new Un(UnOp.CUBE, this.node(o(s, "input")), 0);
			case "UnaryFunction$SqrtSampler": return new Un(UnOp.SQRT, this.node(o(s, "input")), 0);
			case "UnaryFunction$LeakyReLUSampler": return new Un(UnOp.LEAKY, this.node(o(s, "input")), f(s, "negativeFactor"));
			case "UnaryFunction$ReciprocalSampler": return new Un(UnOp.RECIPROCAL, this.node(o(s, "input")), 0);
			case "UnaryFunction$NegateSampler": return new Un(UnOp.NEGATE, this.node(o(s, "input")), 0);
			case "UnaryFunction$SqueezeSampler": return new Un(UnOp.SQUEEZE, this.node(o(s, "input")), 0);
			case "UnaryFunction$LogSampler": return new Un(UnOp.LOG, this.node(o(s, "input")), 0);
			case "UnaryFunction$SignSampler": return new Un(UnOp.SIGN, this.node(o(s, "input")), 0);
			case "ClampFunction$Sampler": return new Clamp(this.node(o(s, "input")), f(s, "min"), f(s, "max"));
			case "LerpFunction$Sampler": return new Lerp(this.node(o(s, "alpha")), this.node(o(s, "first")), 0, this.node(o(s, "second")), 0);
			case "LerpFunction$ConstFirstSampler": return new Lerp(this.node(o(s, "alpha")), null, f(s, "first"), this.node(o(s, "second")), 0);
			case "LerpFunction$ConstSecondSampler": return new Lerp(this.node(o(s, "alpha")), this.node(o(s, "first")), 0, null, f(s, "second"));
			case "GradientFunction$ClampedSampler":
				return new Gradient(axisIndex(o(s, "axis")), i(s, "fromCoordinate"), i(s, "minCoordinate"), i(s, "maxCoordinate"), f(s, "fromValue"), f(s, "coordinateFactor"));
			case "RangeChoiceFunction$Sampler":
				return new RangeChoice(this.node(o(s, "input")), f(s, "minInclusive"), f(s, "maxExclusive"), this.node(o(s, "whenInRange")), 0, this.node(o(s, "whenOutOfRange")), 0);
			case "RangeChoiceFunction$ConstSampler":
				return new RangeChoice(this.node(o(s, "input")), f(s, "minInclusive"), f(s, "maxExclusive"), null, f(s, "whenInRange"), null, f(s, "whenOutOfRange"));
			case "IntervalSelectFunction$Sampler":
			{
				Object[] ss = (Object[]) o(s, "samplers");
				Node[] nn = new Node[ss.length];
				for (int j = 0; j < ss.length; j++) nn[j] = this.node(ss[j]);
				return new IntervalSelect(this.node(o(s, "input")), ((float[]) o(s, "thresholds")).clone(), nn);
			}
			case "IntervalSelectFunction$SingleThresholdSampler":
				return new IntervalSelect(this.node(o(s, "input")), new float[]{f(s, "threshold")}, new Node[]{this.node(o(s, "ifBelow")), this.node(o(s, "ifAbove"))});
			case "SliceFunction$YSampler": return new Slice(this.node(o(s, "input")), Integer.MIN_VALUE, i(s, "y"), Integer.MIN_VALUE);
			case "SliceFunction$XSampler": return new Slice(this.node(o(s, "input")), i(s, "x"), Integer.MIN_VALUE, Integer.MIN_VALUE);
			case "SliceFunction$ZSampler": return new Slice(this.node(o(s, "input")), Integer.MIN_VALUE, Integer.MIN_VALUE, i(s, "z"));
			case "SliceFunction$XzSampler": return new Slice(this.node(o(s, "input")), i(s, "x"), Integer.MIN_VALUE, i(s, "z"));
			case "EndIslandFunction$Sampler":
			{
				Object sn = o(s, "islandNoise");
				return new EndIslands(((byte[]) o(sn, "perms")).clone(), d(sn, "offsetX"), d(sn, "offsetY"));
			}
			case "DistanceToPointFunction$Sampler":
			{
				String metric = String.valueOf(o(s, "metric")).toUpperCase(Locale.ROOT);
				int m;
				switch (metric)
				{
					case "EUCLIDEAN": m = 0; break;
					case "EUCLIDEAN_SQUARED": m = 1; break;
					case "MANHATTAN": m = 2; break;
					case "CHEBYSHEV": m = 3; break;
					default: throw new UnsupportedOperationException("unsupported distance metric: " + metric);
				}
				return new DistanceToPoint(i(s, "x"), i(s, "y"), i(s, "z"), m);
			}
			case "NoiseFunction$Sampler": return new NoiseSample(this.noise(o(s, "noise")), d(s, "xzScale"), d(s, "yScale"), null, null, null);
			case "NoiseFunction$ShiftedXzSampler":
				return new NoiseSample(this.noise(o(s, "noise")), d(s, "xzScale"), d(s, "yScale"), this.node(o(s, "shiftX")), null, this.node(o(s, "shiftZ")));
			case "NoiseFunction$ShiftedXyzSampler":
				return new NoiseSample(this.noise(o(s, "noise")), d(s, "xzScale"), d(s, "yScale"), this.node(o(s, "shiftX")), this.node(o(s, "shiftY")), this.node(o(s, "shiftZ")));
			case "ShiftNoiseFunction$ShiftB$1": return new ShiftB(this.noise(o(s, "val$noise")));
			case "InterpolatedFunction$Sampler": return new Interpolated(this.node(o(s, "input")), i(s, "cellSizeXz"), i(s, "cellSizeY"));
			case "SplineFunction$Sampler": return this.spline(s);
			default: throw new UnsupportedOperationException("unsupported density sampler: " + cn);
		}
	}

	private Node spline(Object s)
	{
		Object fn = o(s, "sampler"); // CubicSpline$1 (asSampler of a multipoint), or a constant
		List<Node> coords = new ArrayList<>();
		Map<Object, Integer> coordIndex = new IdentityHashMap<>();
		SplineNode root;
		if (fn.getClass().getName().endsWith("CubicSpline$1")) root = this.splineNode(o(fn, "val$multipoint"), coords, coordIndex);
		else throw new UnsupportedOperationException("unsupported spline sampler: " + fn.getClass().getName());
		return new Spline(root, coords.toArray(new Node[0]));
	}

	private SplineNode splineNode(Object sp, List<Node> coords, Map<Object, Integer> coordIndex)
	{
		SplineNode n = new SplineNode();
		String k = sp.getClass().getName();
		if (k.endsWith("CubicSpline$Constant"))
		{
			n.constant = f(sp, "value");
		}
		else if (k.endsWith("CubicSpline$Multipoint"))
		{
			Object coord = o(sp, "coordinate"); // SplineFunction$SamplerCoordinate(sampler, index)
			Object sampler = o(coord, "sampler");
			Integer idx = coordIndex.get(sampler);
			if (idx == null) { idx = coords.size(); coords.add(this.node(sampler)); coordIndex.put(sampler, idx); }
			n.coordIndex = idx;
			n.locations = ((float[]) o(sp, "locations")).clone();
			n.derivatives = ((float[]) o(sp, "derivatives")).clone();
			List<?> vals = (List<?>) o(sp, "values");
			n.values = new SplineNode[vals.size()];
			for (int j = 0; j < vals.size(); j++) n.values[j] = this.splineNode(vals.get(j), coords, coordIndex);
		}
		else throw new UnsupportedOperationException("unsupported spline: " + k);
		n.id = this.splineNodes.size();
		this.splineNodes.add(n);
		return n;
	}

	private NoiseNode noise(Object nz)
	{
		NoiseNode memo = this.noiseMemo.get(nz);
		if (memo != null) return memo;
		String cn = nz.getClass().getName();
		String k = cn.substring(cn.lastIndexOf('.') + 1);
		NoiseNode n;
		if (k.equals("PerlinNoise") || k.equals("SmearedPerlinNoise"))
		{
			Perlin p = new Perlin(((byte[]) o(nz, "perms")).clone(), d(nz, "offsetX"), d(nz, "offsetY"), d(nz, "offsetZ"),
				k.equals("SmearedPerlinNoise") ? d(nz, "fudgeYScale") : Double.NaN);
			p.leafIndex = this.leaves.size();
			this.leaves.add(p);
			n = p;
		}
		else if (k.equals("NoiseStack") || k.startsWith("NoiseStack$"))
		{
			Object[] layers = (Object[]) o(nz, "layers");
			NoiseNode[] ns = new NoiseNode[layers.length];
			double[] fs = new double[layers.length];
			float[] as = new float[layers.length];
			for (int j = 0; j < layers.length; j++)
			{
				ns[j] = this.noise(o(layers[j], "noise"));
				fs[j] = d(layers[j], "frequency");
				as[j] = f(layers[j], "amplitude");
			}
			n = new Stack(ns, fs, as);
		}
		else throw new UnsupportedOperationException("unsupported noise: " + cn);
		this.noiseMemo.put(nz, n);
		n.id = this.noises.size();
		this.noises.add(n);
		return n;
	}

	//=============//
	// diagnostics //
	//=============//
	
	/** describes the deepest nodes that differ from their Minecraft sampler at a point and its cell corners */
	public String diagnose(SamplerContext context, int x, int y, int z)
	{
		Ev ev = this.newEv();
		int x0 = Math.floorDiv(x, 4) * 4, y0 = Math.floorDiv(y, 8) * 8, z0 = Math.floorDiv(z, 4) * 4;
		int[][] points = new int[9][];
		points[0] = new int[]{x, y, z};
		for (int i = 0; i < 8; i++) points[i + 1] = new int[]{x0 + (i & 1) * 4, y0 + ((i >> 1) & 1) * 8, z0 + ((i >> 2) & 1) * 4};
		
		StringBuilder sb = new StringBuilder();
		int reported = 0;
		for (int[] p : points)
		{
			Set<Node> bad = Collections.newSetFromMap(new IdentityHashMap<>());
			Map<Node, float[]> values = new IdentityHashMap<>();
			for (Node n : this.nodes)
			{
				if (!(n.source instanceof DensitySampler) || n instanceof Opaque) continue;
				float mine, theirs;
				try
				{
					mine = n.eval(ev, p[0], p[1], p[2]);
					theirs = ((DensitySampler) n.source).sampleValue(context, p[0], p[1], p[2]);
				}
				catch (Throwable t) { continue; }
				if (Float.floatToIntBits(mine) != Float.floatToIntBits(theirs)) { bad.add(n); values.put(n, new float[]{mine, theirs}); }
			}
			for (Node n : bad)
			{
				boolean childBad = false;
				for (Node c : (n instanceof Spline ? Arrays.asList(((Spline) n).coords) : n.children())) if (bad.contains(c)) childBad = true;
				if (childBad || reported >= 12) continue;
				reported++;
				float[] v = values.get(n);
				sb.append("\n  at [").append(p[0]).append(", ").append(p[1]).append(", ").append(p[2]).append("] ")
					.append(describe(n)).append(" gave [").append(v[0]).append("] instead of [").append(v[1]).append("] (source ").append(n.source.getClass().getName()).append(")");
			}
		}
		return reported == 0 ? " (no single node differs: the difference comes from caching or evaluation order)" : sb.toString();
	}
	
	private static String describe(Node n)
	{
		StringBuilder sb = new StringBuilder(n.getClass().getSimpleName()).append('{');
		for (Field f : n.getClass().getDeclaredFields())
		{
			if (Modifier.isStatic(f.getModifiers())) continue;
			Class<?> t = f.getType();
			if (!(t.isPrimitive() || t.isEnum() || t == float[].class)) continue;
			try
			{
				f.setAccessible(true);
				Object v = f.get(n);
				sb.append(f.getName()).append('=').append(v instanceof float[] ? Arrays.toString((float[]) v) : String.valueOf(v)).append(' ');
			}
			catch (Exception ignored) { }
		}
		return sb.append('}').toString();
	}
	
	//============//
	// reflection //
	//============//

	private static Field field(Class<?> c, String name)
	{
		for (Class<?> k = c; k != null; k = k.getSuperclass())
		{
			try { Field fl = k.getDeclaredField(name); fl.setAccessible(true); return fl; }
			catch (NoSuchFieldException ignored) { }
		}
		StringBuilder sb = new StringBuilder();
		for (Class<?> k = c; k != null; k = k.getSuperclass()) for (Field fl : k.getDeclaredFields()) if (!Modifier.isStatic(fl.getModifiers())) sb.append(fl.getName()).append(' ');
		throw new UnsupportedOperationException("field '" + name + "' not found on " + c.getName() + " (has: " + sb + ")");
	}
	static Object o(Object obj, String name) { try { return field(obj.getClass(), name).get(obj); } catch (IllegalAccessException e) { throw new RuntimeException(e); } }
	static float f(Object obj, String name) { return ((Number) o(obj, name)).floatValue(); }
	static double d(Object obj, String name) { return ((Number) o(obj, name)).doubleValue(); }
	static int i(Object obj, String name) { return ((Number) o(obj, name)).intValue(); }
	static int axisIndex(Object axis) { String s = String.valueOf(axis).toLowerCase(Locale.ROOT); return s.equals("x") ? 0 : s.equals("y") ? 1 : 2; }

	@SuppressWarnings("unused")
	private static int len(Object arr) { return Array.getLength(arr); }
}
#endif
