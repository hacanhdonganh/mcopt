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
#include <stdio.h>

#define MOUSE_IDLE 0.3       // seconds without a report until AppKit's events are let in again (the trackpad comes that way only)
#define MOUSE_HOLD 0.008     // an AppKit move after a pause waits this long: the device's own reports, if it has any, replace it
#define MOUSE_WINDOW 0.05    // calibration: motion is compared over windows of this length
#define MOUSE_WINDOWS 24     // ... this many with enough motion

static os_unfair_lock mouseLock = OS_UNFAIR_LOCK_INIT;
static double mouseX, mouseY;        // reports since the last frame, device counts, y down
static long mouseReports;
static dispatch_queue_t mouseQueue;

static void mouseBind(GCMouse *mouse) {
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
void mc_mouse_frame(int turning, double appX, double appY, double scale, double *out) {
	static int started;
	static __unsafe_unretained NSWindow *window;
	static double found, lastReport, held[2], heldAt;
	static double sx, sy, gx, gy, windowAt, sg, gg, ss;
	static int windows;
	static long inWindow, reports;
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
	double now = CACurrentMediaTime(), k = scale > 0 ? scale : found;
	if (n) lastReport = now;
	if (!turning) {
		if (quiet) {
			window.acceptsMouseMovedEvents = YES;
			quiet = 0;
		}
		held[0] = held[1] = heldAt = 0;
		windowAt = 0;
		return;
	}
	if (k <= 0) {
		if (windowAt == 0) {
			windowAt = now;
			sx = sy = gx = gy = 0;
			inWindow = 0;
			return;
		}
		sx += appX; sy += appY; gx += x; gy += y;
		inWindow += n;
		if (now - windowAt < MOUSE_WINDOW) return;
		windowAt = now;
		if (hypot(gx, gy) >= 40) {
			sg += sx * gx + sy * gy;
			gg += gx * gx + gy * gy;
			ss += sx * sx + sy * sy;
			windows++;
			reports += inWindow;
		}
		sx = sy = gx = gy = 0;
		inWindow = 0;
		if (windows >= MOUSE_WINDOWS) {
			double fit = sg / sqrt(gg * ss + 1e-9);
			printf("mcopt mouse: raw input %s, %.0f reports a second, %.4f units a count (fit %.3f)\n", fit > 0.9 ? "on" : "not matched yet",
				reports / (windows * MOUSE_WINDOW), sg / gg, fit);
			fflush(stdout);
			if (fit > 0.9) found = sg / gg;
			sg = gg = ss = 0;
			windows = 0;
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
