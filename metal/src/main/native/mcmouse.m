// The mouse straight from the device while it turns the camera (mcopt.mouse.raw; called once a frame by RawMouse).
// AppKit hands the app one event for every report of the mouse, up to 8000 a second, and each is fetched and dispatched on the
// render thread. GameController delivers the same reports on a queue of its own, so here that queue adds them up, a frame takes
// the sum, and the window stops asking for mouse-moved events while they come in that way. Needs no permission.
// Idea: HedgehogWSI (MIT, github.com/masterhej/HedgehogWSI), its GCMouse mode; none of its code is used.
#import <AppKit/AppKit.h>
#import <GameController/GameController.h>
#import <QuartzCore/CABase.h>
#include <os/lock.h>
#include <math.h>

#define MOUSE_IDLE 0.3       // seconds without a report until AppKit's events are let in again (the trackpad comes that way only)
#define MOUSE_HOLD 0.008     // an AppKit move after a pause waits this long: the device's own reports, if it has any, replace it
// Finding the scale: the two motions are compared stroke by stroke, from rest to rest, because the events come later than the
// reports and a cut in mid-motion would set them against each other. A stroke that doesn't end is cut after MOUSE_STROKE.
#define MOUSE_REST 0.04      // seconds without either: the stroke is over
#define MOUSE_STROKE 1.0
#define MOUSE_COUNTS 200     // a stroke shorter than this many counts is not used
#define MOUSE_STROKES 7
#define MOUSE_TRAVEL 6000    // counts: the strokes used, together
// Each stroke gives a scale and the middle one is taken, if most strokes agree with it; a stroke that lost events on either side
// is outvoted instead of shifting the result (one session turned 5% too fast that way). If they don't agree, the next ones are tried.
#define MOUSE_AGREE 0.015
#define MOUSE_AGREEING 5
#define MOUSE_ONE 0.02       // this close to 1 it is 1: macOS passes the counts on unchanged, the rest is the measurement's error
#define MOUSE_TRIAL 10

static os_unfair_lock mouseLock = OS_UNFAIR_LOCK_INIT;
static double mouseX, mouseY;        // reports since the last frame, device counts, y down
static long mouseReports;
static dispatch_queue_t mouseQueue;

static void mouseBind(GCMouse *mouse) {
	// A trackpad is a GCMouse too, with units of its own: its moves keep coming from AppKit.
	if ([mouse.vendorName rangeOfString:@"Trackpad" options:NSCaseInsensitiveSearch].location != NSNotFound) return;
	mouse.handlerQueue = mouseQueue;
	mouse.mouseInput.mouseMovedHandler = ^(GCMouseInput *input, float dx, float dy) {
		os_unfair_lock_lock(&mouseLock);
		mouseX += dx;
		mouseY -= dy;
		mouseReports++;
		os_unfair_lock_unlock(&mouseLock);
	};
}

static void mouseStart(void) {
	mouseQueue = dispatch_queue_create("mcopt.mouse", dispatch_queue_attr_make_with_qos_class(DISPATCH_QUEUE_SERIAL, QOS_CLASS_USER_INTERACTIVE, 0));
	[[NSNotificationCenter defaultCenter] addObserverForName:GCMouseDidConnectNotification object:nil queue:nil usingBlock:^(NSNotification *n) {
		mouseBind(n.object);
	}];
	for (GCMouse *mouse in GCMouse.mice) mouseBind(mouse);
}

static int quiet;  // the device's reports turn the camera: the window gets no mouse-moved events

// Main thread, right before a frame polls its events. With a button down macOS sends drags instead of moves, whether the window
// wants moves or not; all of them are dropped at once, a fraction of what fetching each one costs.
void mc_mouse_drop(void) {
	if (!quiet) return;
	@autoreleasepool {
		[NSApp discardEventsMatchingMask:NSEventMaskMouseMoved | NSEventMaskLeftMouseDragged | NSEventMaskRightMouseDragged | NSEventMaskOtherMouseDragged beforeEvent:nil];
	}
}

// Main thread, once a frame before the camera turns. turning: the game has the mouse. appX/appY: AppKit's motion since the last
// call. out: the motion to turn by, in AppKit's units. scale: AppKit units per device count, or 0 to find it from the first
// movements, during which AppKit's motion is what turns the camera, so the sensitivity is the same before and after.
// out[2]: 0, or something to log with out[3..5]: 1 or 2 = scale found or not (reports a second, scale measured, strokes that agree); 3 = the first
// MOUSE_TRIAL seconds of motion by it (most reports in a second, seconds, moves that still came from AppKit).
void mc_mouse_frame(int turning, double appX, double appY, double scale, double *out) {
	static int started;
	static __unsafe_unretained NSWindow *window;
	static double found, lastReport, held[2], heldAt;
	static double sx, sy, gx, gy, strokeAt, movedAt, travel, seconds, scales[MOUSE_STROKES];
	static int strokes;
	static long inStroke, reports, inSecond, most, leaked;
	static double secondAt, moved, lastFrame;
	if (!started) {
		if (!turning) return;
		started = 1;
		@autoreleasepool { mouseStart(); }
	}
	os_unfair_lock_lock(&mouseLock);
	double x = mouseX, y = mouseY;
	long n = mouseReports;
	mouseX = mouseY = 0;
	mouseReports = 0;
	os_unfair_lock_unlock(&mouseLock);
	out[0] = appX;
	out[1] = appY;
	out[2] = 0;
	double now = CACurrentMediaTime(), k = scale > 0 ? scale : found;
	if (n) lastReport = now;
	if (!turning) {
		if (quiet) {
			window.acceptsMouseMovedEvents = YES;
			quiet = 0;
		}
		held[0] = held[1] = heldAt = 0;
		sx = sy = gx = gy = strokeAt = 0;
		inStroke = 0;
		return;
	}
	if (k <= 0) {
		if (appX != 0 || appY != 0 || n) {
			if (strokeAt == 0) strokeAt = now;
			movedAt = now;
			sx += appX; sy += appY; gx += x; gy += y;
			inStroke += n;
		}
		if (strokeAt == 0 || (now - movedAt < MOUSE_REST && now - strokeAt < MOUSE_STROKE)) return;
		double length = hypot(gx, gy);
		if (length >= MOUSE_COUNTS) {
			scales[strokes++ % MOUSE_STROKES] = (sx * gx + sy * gy) / (length * length);
			travel += length;
			reports += inStroke;
			seconds += movedAt - strokeAt;
		}
		sx = sy = gx = gy = strokeAt = 0;
		inStroke = 0;
		if (strokes >= MOUSE_STROKES && travel >= MOUSE_TRAVEL) {
			double middle = 0;
			int agreeing = 0;
			for (int i = 0; i < MOUSE_STROKES; i++) {
				int below = 0;
				for (int j = 0; j < MOUSE_STROKES; j++) below += scales[j] < scales[i] || (scales[j] == scales[i] && j < i);
				if (below == MOUSE_STROKES / 2) middle = scales[i];
			}
			for (int i = 0; i < MOUSE_STROKES; i++) agreeing += fabs(scales[i] - middle) <= MOUSE_AGREE * middle;
			int good = middle > 0 && agreeing >= MOUSE_AGREEING;
			out[2] = good ? 1 : 2;
			out[3] = reports / seconds;
			out[4] = middle;
			out[5] = agreeing;
			if (good) found = fabs(middle - 1) <= MOUSE_ONE ? 1 : middle;
			travel = seconds = 0;
			strokes = 0;
			reports = 0;
		}
		return;
	}
	int fresh = now - lastReport < MOUSE_IDLE;
	if (fresh != quiet) {
		@autoreleasepool {
			if (fresh) window = NSApp.keyWindow;
			window.acceptsMouseMovedEvents = !fresh;
		}
		quiet = fresh && window;
	}
	if (fresh) {
		held[0] = held[1] = heldAt = 0;
		out[0] = x * k;
		out[1] = y * k;
		if (moved < MOUSE_TRIAL) {
			inSecond += n;
			leaked += appX != 0 || appY != 0;
			if (n && now - lastFrame < 0.1) moved += now - lastFrame;
			lastFrame = now;
			if (now - secondAt >= 1) {
				if (now - secondAt < 1.1 && inSecond > most) most = inSecond;
				secondAt = now;
				inSecond = 0;
			}
			if (moved >= MOUSE_TRIAL) {
				out[2] = 3;
				out[3] = most;
				out[4] = moved;
				out[5] = leaked;
			}
		}
		return;
	}
	// Quiet so far: a trackpad's move, or a mouse's whose own report is about to arrive.
	out[0] = out[1] = 0;
	if (appX != 0 || appY != 0) {
		held[0] += appX;
		held[1] += appY;
		if (heldAt == 0) heldAt = now;
	}
	if (heldAt > 0 && now - heldAt >= MOUSE_HOLD) {
		out[0] = held[0];
		out[1] = held[1];
		held[0] = held[1] = 0;
		if (appX == 0 && appY == 0 && now - heldAt > MOUSE_IDLE) heldAt = 0;
	}
}
