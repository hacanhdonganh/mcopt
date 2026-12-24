package mcopt.metal.own;

import mcopt.metal.cpu.RawMem;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * -Dmcopt.own.frag.cullKeep=true: the unit cull's lists drawn again in the next frames, without a cull, for as long as they hold every
 * unit those frames can show. The lists name records; what a frame draws of them comes from its own matrices, so a unit too many only
 * costs its vertices and the picture is the same.
 *
 * <p>A cull holds for a later frame when the section table is unchanged, the camera is in the same section, the fog is the same, the
 * camera moved at most {@link #reach} blocks (the cull's facing, fog and distance tests allow that much more) and the frame's whole
 * view pyramid lies inside the culled planes. A still camera culls once, with the frustum as it is. A turning one culls with the planes
 * it turns towards opened by the next few frames' turn: how many is where the cull saved and the vertices added balance.
 *
 * <p>-Dmcopt.own.frag.freeze=true: once nothing about the view or the sections has changed for {@link #wait} frames, {@link #WARM_FRAMES}
 * frames are drawn with the unit occlusion (uocc), whose last tests then ran against the whole view's depth, and from then on only the
 * units those tests found visible are drawn, with no cull, test or pass split, until anything changes. The same camera sees the same
 * samples of the same terrain, so a unit hidden then is hidden now: the picture is the same.
 *
 * <p>-Dmcopt.own.frag.uoccHoldUs=N: frames drawn with the unit occlusion hold as well: for N microseconds after one with its pyramid
 * and tests, the frames draw what it drew (both phases' units), with no cull, split, pyramid or test. That frame's tests then allow
 * for the movement expected until the next one ({@link #slack}). Not exact: a unit that comes into view in between is missing until
 * then, so N stays below a display refresh; at frame times above N every frame tests, as with 0.
 */
final class OwnCullKeep {
	static final boolean ON = Boolean.getBoolean("mcopt.own.frag.cullKeep");
	/** The turn (radians) times frames squared a cull is opened for: a cull's cost over the vertex cost of a radian of view. */
	private static final float BALANCE = Integer.getInteger("mcopt.own.frag.cullKeepK", 120) * 1e-3f;
	private static final int MAX_FRAMES = 32, STILL_FRAMES = 30;
	static final boolean FREEZE = ON && Boolean.getBoolean("mcopt.own.frag.freeze");
	/** With two sets of marks (OwnFrag PIPE): a set's first frame draws and tests all, its second tests against all of it. */
	private static final int WARM_FRAMES = 4, WAIT_MIN = 16, WAIT_MAX = 256;
	private static final float MAX_TURN = 0.35f, MAX_REACH = 1f;
	/** Inside the cull's own half block of slack at any render distance: a ray's and the eye's rounding. */
	private static final float RAY_EPS = 1e-4f, EYE_EPS = 0.05f;

	static final long HOLD_NS = ON ? Long.getLong("mcopt.own.frag.uoccHoldUs", 0) * 1000 : 0;
	/** How near (blocks) an occluder's edge is taken to be for {@link #slack}, and the most pixels of it. */
	private static final float NEAR = 2, MAX_SLACK = 32;
	/** The last cull's time, this frame's, the frames' usual length; how far (blocks) the eye may get from where it culled. */
	private long cullNs, frameNs;
	private float frameAvg = 1e9f, shift;
	/** The last cull's tests allowed for the frames after it. */
	private boolean holdable;
	/** How far (radians) the last cull's view was opened past each side of the screen: x -1, x 1, y -1, y 1. */
	final float[] open = new float[4];

	/** The section table's state: counted up at every change of a slot (OwnTerrain.setSlot). */
	int version;
	/** The latest upload time any slot was given, OwnTerrain's milliseconds (its fade ends fadeMs later: the lean class then takes it). */
	int lastUpload = Integer.MIN_VALUE / 2;

	/** The last cull: what it was made for. */
	private boolean valid;
	private final float[] culled = new float[16];
	private double cullX, cullY, cullZ;
	private int cullSectionX, cullSectionY, cullSectionZ, cullVersion, cullDistance, cullListCap, cullNowMs, cullFadeMs;
	private float cullFogStart, cullFogEnd;
	private boolean cullFog, opened;
	private Object cullConfig;
	/** How far (blocks) the camera may move from where it culled. */
	private float reach;

	/** This frame's view pyramid relative to the camera: planes, eye, corner rays; and the last frame's planes, eye and camera. */
	private final float[] planes = new float[16], lastPlanes = new float[16], rays = new float[12], eye = new float[3], lastEye = new float[3];
	private double lastX, lastY, lastZ;
	private boolean haveLast, usable;
	/** The frames' usual motion: past each plane (radians), of the camera and of the eye (blocks); this frame's; frames without any. */
	private final float[] turn = new float[4], turnNow = new float[4];
	private float move, moveNow, sway, swayNow;
	private int still;
	/** Frames between changes of the section table, usually. */
	private float versionGap = MAX_FRAMES;
	private int versionFrames, versionSeen;
	private final Matrix4f inverse = new Matrix4f();
	private final Vector4f point = new Vector4f();

	/** Frames in a row with the same matrix, camera, sections, fog and size, all fades over. */
	private int same;
	private final Matrix4f lastClip = new Matrix4f();
	private float lastFogStart, lastFogEnd;
	private int lastDistance, lastListCap, lastVersion, lastWidth, lastHeight;
	/** The freeze: frames into it (up to WARM_FRAMES warm ones, then frozen ones), how long the view must be the same before it. */
	private int freeze, wait = WAIT_MIN;
	/** The lists in use are the frozen ones. */
	private boolean frozen;

	/** This frame against the last one, for {@link #freeze}; before {@link #frame}. */
	void compare(Matrix4f clip, double x, double y, double z, int distance, int listCap, int nowMs, int fadeMs, float fogStart, float fogEnd, int width, int height) {
		boolean equal = this.haveLast && x == this.lastX && y == this.lastY && z == this.lastZ && clip.equals(this.lastClip) && this.version == this.lastVersion
			&& distance == this.lastDistance && listCap == this.lastListCap && fogStart == this.lastFogStart && fogEnd == this.lastFogEnd
			&& width == this.lastWidth && height == this.lastHeight && nowMs - this.lastUpload >= fadeMs;
		this.same = equal ? this.same + 1 : 0;
		this.lastClip.set(clip);
		this.lastVersion = this.version;
		this.lastDistance = distance;
		this.lastListCap = listCap;
		this.lastFogStart = fogStart;
		this.lastFogEnd = fogEnd;
		this.lastWidth = width;
		this.lastHeight = height;
	}

	/** Still in the frames whose tests make the frozen lists: whether the test runs isn't known yet in the first. */
	boolean warming() {
		return this.freeze == 0;
	}

	/** This frame: 0 as ever, 1 drawn with the unit occlusion, 2 frozen (its lists made by this frame's cull), 3 frozen (drawn again). able: uocc can be used. */
	int freeze(boolean able) {
		if (!able || this.same < this.wait || this.freeze > WARM_FRAMES && !this.frozen) {
			if (this.freeze > 0) {
				// (a short one cost more than it saved: the next waits longer)
				this.wait = this.freeze < WARM_FRAMES + 64 ? Math.min(WAIT_MAX, this.wait * 2) : Math.max(WAIT_MIN, this.wait / 2);
				this.freeze = 0;
			}
			return 0;
		}
		this.freeze = Math.min(this.freeze + 1, 1 << 20);
		if (this.freeze <= WARM_FRAMES) return 1;
		if (this.freeze > WARM_FRAMES + 1) return 3;
		this.valid = false;
		this.frozen = true;
		return 2;
	}

	/** This frame's camera and motion; f: its CullFrame (planes in place), clip: its matrix (camera-relative), x, y, z: the camera. */
	void frame(long f, Matrix4f clip, double x, double y, double z) {
		long now = HOLD_NS > 0 ? System.nanoTime() : 0;
		this.frameAvg += (Math.min(now - this.frameNs, 100_000_000L) - this.frameAvg) / 8;
		this.frameNs = now;
		for (int i = 0; i < 16; i++) this.planes[i] = RawMem.getFloat(f + i * 4L);
		this.inverse.set(clip).invert();
		// the eye: where the side planes meet, clip (0, 0, z, 0)
		this.point.set(0, 0, 1, 0).mul(this.inverse);
		this.usable = Math.abs(this.point.w) > 1e-12f;
		for (int i = 0; i < 3 && this.usable; i++) this.eye[i] = this.point.get(i) / this.point.w;
		for (int c = 0; c < 4 && this.usable; c++) {
			this.point.set((c & 1) == 0 ? -1 : 1, (c & 2) == 0 ? -1 : 1, 0.5f, 1).mul(this.inverse);
			float dx = this.point.x / this.point.w - this.eye[0], dy = this.point.y / this.point.w - this.eye[1], dz = this.point.z / this.point.w - this.eye[2];
			float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
			this.usable = this.point.w > 0 && length > 1e-6f && length < 1e9f;
			this.rays[c * 3] = dx / length;
			this.rays[c * 3 + 1] = dy / length;
			this.rays[c * 3 + 2] = dz / length;
		}
		float moved = 0;
		if (this.usable && this.haveLast) {
			for (int p = 0; p < 4; p++) moved = Math.max(moved, this.turnNow[p] = Math.max(0, -this.leastRay(this.lastPlanes, p) - 1e-6f));
			double mx = x - this.lastX, my = y - this.lastY, mz = z - this.lastZ;
			this.moveNow = (float) Math.sqrt(mx * mx + my * my + mz * mz);
			float ex = this.eye[0] - this.lastEye[0], ey = this.eye[1] - this.lastEye[1], ez = this.eye[2] - this.lastEye[2];
			this.swayNow = (float) Math.sqrt(ex * ex + ey * ey + ez * ez);
			if (this.swayNow < 1e-4f) this.swayNow = 0;
		} else {
			java.util.Arrays.fill(this.turnNow, 0);
			this.moveNow = this.swayNow = 0;
		}
		this.still = moved > 0 || this.moveNow > 0 || this.swayNow > 0 ? 0 : Math.min(this.still + 1, 1 << 20);
		if (this.still >= STILL_FRAMES) {
			java.util.Arrays.fill(this.turn, 0);
			this.move = this.sway = 0;
		} else {
			for (int p = 0; p < 4; p++) this.turn[p] += (this.turnNow[p] - this.turn[p]) / 8;
			this.move += (this.moveNow - this.move) / 8;
			this.sway += (this.swayNow - this.sway) / 8;
		}
		this.versionFrames++;
		if (this.version != this.versionSeen) {
			this.versionGap += (Math.min(this.versionFrames, 2 * MAX_FRAMES) - this.versionGap) / 4;
			this.versionSeen = this.version;
			this.versionFrames = 0;
		} else if (this.versionFrames > this.versionGap) {
			this.versionGap = Math.min(this.versionFrames, 2 * MAX_FRAMES);
		}
		System.arraycopy(this.planes, 0, this.lastPlanes, 0, 16);
		System.arraycopy(this.eye, 0, this.lastEye, 0, 3);
		this.lastX = x;
		this.lastY = y;
		this.lastZ = z;
		this.haveLast = this.usable;
	}

	/** The side of the screen ({@link #open}) the plane with this normal is: the one whose two corner rays lie in it. */
	private int side(float nx, float ny, float nz) {
		int side = 0;
		float least = Float.MAX_VALUE;
		for (int s = 0; s < 4; s++) {
			float off = 0;
			for (int c = 0; c < 4; c++) {
				if ((c >> (s >> 1) & 1) == (s & 1)) off += Math.abs(nx * this.rays[c * 3] + ny * this.rays[c * 3 + 1] + nz * this.rays[c * 3 + 2]);
			}
			if (off < least) {
				least = off;
				side = s;
			}
		}
		return side;
	}

	/** The least of a plane's normal along the frame's corner rays: below 0, how far (radians, small) the view reaches past it. */
	private float leastRay(float[] p, int plane) {
		float least = 1;
		for (int c = 0; c < 12; c += 3) {
			least = Math.min(least, p[plane * 4] * this.rays[c] + p[plane * 4 + 1] * this.rays[c + 1] + p[plane * 4 + 2] * this.rays[c + 2]);
		}
		return least;
	}

	/** Whether the last cull's lists hold every unit of this frame (after {@link #frame}). */
	boolean holds(Object config, long f, double x, double y, double z, int distance, int listCap, int nowMs, int fadeMs, boolean fog, float fogStart, float fogEnd) {
		if (!this.valid || !this.usable || config != this.cullConfig || this.version != this.cullVersion || listCap != this.cullListCap
			|| distance != this.cullDistance || fadeMs != this.cullFadeMs || fog != this.cullFog || fogStart != this.cullFogStart || fogEnd != this.cullFogEnd
			|| RawMem.getInt(f + 96) != this.cullSectionX || RawMem.getInt(f + 100) != this.cullSectionY || RawMem.getInt(f + 104) != this.cullSectionZ) return false;
		if (this.opened && this.still == STILL_FRAMES) return false;  // (stopped: once more with the frustum as it is)
		if (this.cullNowMs - this.lastUpload < fadeMs && nowMs - this.lastUpload >= fadeMs) return false;  // (the last fade is over)
		float sx = (float) (x - this.cullX), sy = (float) (y - this.cullY), sz = (float) (z - this.cullZ);
		if (sx * sx + sy * sy + sz * sz > this.reach * this.reach) return false;
		sx += this.eye[0];
		sy += this.eye[1];
		sz += this.eye[2];
		float[] c = this.culled;
		for (int p = 0; p < 4; p++) {
			if (c[p * 4] * sx + c[p * 4 + 1] * sy + c[p * 4 + 2] * sz + c[p * 4 + 3] < -EYE_EPS || this.leastRay(c, p) < -RAY_EPS) return false;
		}
		return true;
	}

	/** Whether the last cull, one with the unit occlusion, is recent enough for this frame to draw what its frame drew (and {@link #holds}). */
	boolean recent() {
		return this.holdable && this.frameNs - this.cullNs < HOLD_NS;
	}

	/** After {@link #cull} for the unit occlusion: the pixels an edge {@link #NEAR} blocks away shifts by until the next one; 0: none are held. */
	float slack(Matrix4f clip, int height) {
		this.holdable = HOLD_NS > this.frameAvg;
		if (!this.holdable) return 0;
		float focal = (float) Math.sqrt(clip.m01() * clip.m01() + clip.m11() * clip.m11() + clip.m21() * clip.m21()) * height / 2;
		return Math.max(1, Math.min(MAX_SLACK, this.shift * focal / NEAR));
	}

	/** Opens f's planes for the frames to come and remembers this cull (after {@link #frame}). Returns {@link #reach}. */
	float cull(Object config, long f, double x, double y, double z, int distance, int listCap, int nowMs, int fadeMs, boolean fog, float fogStart, float fogEnd,
		boolean uocc) {
		float turning = 0;
		for (int p = 0; p < 4; p++) turning += this.turn[p];
		float frames = this.usable && this.still < STILL_FRAMES
			? Math.min(Math.min(MAX_FRAMES, this.versionGap / 2), (float) Math.sqrt(BALANCE / Math.max(turning, 1e-5f))) : 0;
		// (what the unit occlusion's own frame costs, the vertices of a wider view don't come near: open for all the frames held)
		if (uocc) frames = !this.usable || this.still >= STILL_FRAMES || HOLD_NS <= this.frameAvg ? 0 : Math.min(MAX_FRAMES, HOLD_NS / this.frameAvg + 1);
		this.cullNs = this.frameNs;
		this.shift = 0;
		java.util.Arrays.fill(this.open, 0);
		this.opened = frames >= 1.5f;
		this.reach = 0;
		if (this.opened) {
			this.reach = Math.min(MAX_REACH, this.move * frames + this.moveNow);
			float shift = this.shift = this.reach + Math.min(MAX_REACH, this.sway * frames + this.swayNow);
			float ax = 0, ay = 0, az = 0;
			for (int c = 0; c < 12; c += 3) {
				ax += this.rays[c];
				ay += this.rays[c + 1];
				az += this.rays[c + 2];
			}
			for (int p = 0; p < 16; p += 4) {
				float nx = this.planes[p], ny = this.planes[p + 1], nz = this.planes[p + 2], w = this.planes[p + 3];
				float by = Math.min(MAX_TURN, this.turn[p >> 2] * frames + this.turnNow[p >> 2]);
				if (by > 0) {
					this.open[this.side(nx, ny, nz)] = by;
					// turned about the eye, away from the view's axis: n towards the axis' part across it
					float along = nx * ax + ny * ay + nz * az, tx = ax - nx * along, ty = ay - ny * along, tz = az - nz * along;
					float length = (float) Math.sqrt(tx * tx + ty * ty + tz * tz), cos = (float) Math.cos(by), sin = (float) Math.sin(by) / length;
					float at = nx * this.eye[0] + ny * this.eye[1] + nz * this.eye[2] + w;
					nx = nx * cos + tx * sin;
					ny = ny * cos + ty * sin;
					nz = nz * cos + tz * sin;
					w = at - (nx * this.eye[0] + ny * this.eye[1] + nz * this.eye[2]);
				}
				RawMem.putFloat(f + p * 4L, nx);
				RawMem.putFloat(f + p * 4L + 4, ny);
				RawMem.putFloat(f + p * 4L + 8, nz);
				RawMem.putFloat(f + p * 4L + 12, w + shift);
			}
			RawMem.putFloat(f + 92, this.reach);  // (CullFrame.camOffset.w: the facing tests' extra margin)
		}
		for (int i = 0; i < 16; i++) this.culled[i] = RawMem.getFloat(f + i * 4L);
		this.cullX = x;
		this.cullY = y;
		this.cullZ = z;
		this.cullSectionX = RawMem.getInt(f + 96);
		this.cullSectionY = RawMem.getInt(f + 100);
		this.cullSectionZ = RawMem.getInt(f + 104);
		this.cullVersion = this.version;
		this.cullDistance = distance;
		this.cullListCap = listCap;
		this.cullNowMs = nowMs;
		this.cullFadeMs = fadeMs;
		this.cullFog = fog;
		this.cullFogStart = fogStart;
		this.cullFogEnd = fogEnd;
		this.cullConfig = config;
		this.valid = this.usable;
		this.frozen = false;
		return this.reach;
	}

	/** The lists were filled by something else (a cull with the unit occlusion, another path). */
	void drop() {
		this.valid = false;
		this.frozen = false;
	}
}
