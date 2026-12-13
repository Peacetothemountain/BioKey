#!/usr/bin/env python3
"""
Device gantlet: drives a phone with BioKey installed over adb and checks that a locked app, opened
every way people open apps, comes up under BioKey's lock screen and stays there, without being
sent Home, on every screen size a foldable switches between.

It never authenticates and never changes BioKey's settings: the apps passed with --locked must
already be locked in BioKey.

Foldables (--emulate-foldables, off by default): folding is emulated by resizing the screen
(wm size / wm density) to a foldable's cover and main screens; the phone's own size and density
are restored at the end, whatever happens. ONLY ON A TEST PHONE OR AN EMULATOR: a main-screen
size makes Pixel Launcher (and other Launcher3 home screens) lay the home screen out on its
tablet grid, and it deletes whatever doesn't fit there (a 5x6 phone grid's bottom row, on a 6x5
tablet one) from the phone's own layout. Restoring the size doesn't bring those back.

    python tools/device_gantlet.py --locked com.twitter.android=X --locked com.google.android.apps.messaging=Messages

Latency: BioKey's debug build logs when each launch started, when its cover was first drawn and
when its prompt was asked for (BioKeyLatency in logcat, core/diagnostics/LatencyMarks.kt; a release
build logs nothing). The gantlet reads those lines after every scenario and prints, per engine and
scenario, how many milliseconds the cover and the prompt took: count, median, 90th percentile and
slowest. With --latency-budget it also fails the run when a median is slower than the baseline's
(tools/gantlet-latency-baseline.json) by more than the budget; --record-latency-baseline writes
that file, from a run on the phone or emulator it is meant for.

    python tools/device_gantlet.py --locked com.biokey.gantlet.plain="Gantlet Plain" --record-latency-baseline
    python tools/device_gantlet.py --locked com.biokey.gantlet.plain="Gantlet Plain" --latency-budget

Exit status 0 when every scenario passes (and, with --latency-budget, no median got slower).
"""
import argparse
import datetime
import json
import math
import os
import re
import shlex
import shutil
import statistics
import subprocess
import sys
import time
from xml.etree import ElementTree

BIOKEY = "com.nbdesigns.biokey"
LOCK_SCREEN = "com.android.BioKey.feature.lock.LockScreenActivity"
LOCK_SCREEN_SHORT = "com.nbdesigns.biokey/com.android.BioKey.feature.lock.LockScreenActivity"

# Screens to emulate: (name, size, density). A Galaxy Z Fold7's cover and main screens, turned,
# and a Galaxy Z Flip7's cover screen.
FOLD7_COVER = ("Galaxy Z Fold7 cover screen", "1080x2520", 420)
FOLD7_INNER = ("Galaxy Z Fold7 main screen", "1968x2184", 374)
FOLD7_INNER_LAND = ("Galaxy Z Fold7 main screen, landscape", "2184x1968", 374)
FLIP7_COVER = ("Galaxy Z Flip7 cover screen", "948x1048", 420)

LATENCY_BASELINE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "gantlet-latency-baseline.json")
# How much slower than the baseline's a median may be before the run fails: both 20% and 16 ms (a
# frame at 60 Hz) slower, so a few milliseconds of noise on a fast cover don't fail it.
LATENCY_BUDGET = "20,16"

ADB = None
SERIAL = None
# Apps that reopen themselves by design (the gantlet's "loop" app): they may end up Home, given up on.
MAY_GO_HOME = set()
# The emulator's fingerprint (--fingerprint), to unlock the phone when something locked it.
FINGERPRINT = None


def adb(*args, check=True, timeout=30):
    cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + list(args)
    out = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, encoding="utf-8", errors="replace")
    if check and out.returncode != 0:
        raise RuntimeError(f"{' '.join(args)} failed: {out.stderr.strip()}")
    return out.stdout


def sh(command, check=True, timeout=30):
    return adb("shell", command, check=check, timeout=timeout)


def find_adb():
    for candidate in [shutil.which("adb"),
                      os.path.join(os.environ.get("ANDROID_HOME", ""), "platform-tools", "adb"),
                      os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")]:
        if candidate and os.path.exists(candidate):
            return candidate
    sys.exit("adb not found: put it on PATH or set ANDROID_HOME")


class Display:
    """
    The phone's own size and density overrides, put back at the end. Nothing is ever written to
    the phone unless --emulate-foldables was given (may_emulate) and this run emulated a screen:
    resizing a phone's screen can rearrange its home screen for good.
    """

    def __init__(self, may_emulate):
        self.may_emulate = may_emulate
        # Whether this run has resized the screen since it was last put back.
        self.emulated = False
        out = sh("wm size") + sh("wm density")
        self.size = re.search(r"Override size: (\S+)", out)
        self.density = re.search(r"Override density: (\d+)", out)
        self.physical_size = re.search(r"Physical size: (\S+)", out).group(1)
        self.physical_density = int(re.search(r"Physical density: (\d+)", out).group(1))

    def emulate(self, screen):
        if not self.may_emulate:
            raise RuntimeError("screen sizes are only emulated with --emulate-foldables")
        name, size, density = screen
        # Set first: a size written before a failure is still put back.
        self.emulated = True
        sh(f"wm size {size}")
        sh(f"wm density {density}")
        time.sleep(2.5)  # Everything on screen is laid out again.

    def restore(self):
        if not self.may_emulate or not self.emulated:
            return
        sh(f"wm size {self.size.group(1)}" if self.size else "wm size reset")
        sh(f"wm density {self.density.group(1)}" if self.density else "wm density reset")
        self.emulated = False


class Hinge:
    """An emulator's hinge: folds and unfolds a foldable AVD for real (a posture change, not a resize)."""

    def fold(self):
        adb("emu", "fold")
        time.sleep(3)

    def unfold(self):
        adb("emu", "unfold")
        time.sleep(3)


class Fingerprint:
    """An emulator's fingerprint sensor, with finger 1 enrolled: authenticates whatever prompt is up."""

    def touch(self):
        adb("emu", "finger", "touch", "1")
        time.sleep(0.8)
        adb("emu", "finger", "remove", "1")


def lock_and_unlock_phone(fingerprint):
    """Locks the phone (which ends every session in BioKey) and unlocks it again with the fingerprint."""
    sh("input keyevent KEYCODE_SLEEP")
    time.sleep(2)
    sh("input keyevent KEYCODE_WAKEUP")
    time.sleep(1.5)
    for _ in range(3):
        fingerprint.touch()
        time.sleep(1.5)
        if "isKeyguardShowing=true" not in sh("dumpsys window | grep isKeyguardShowing", check=False):
            return
    raise RuntimeError("Couldn't unlock the phone with the fingerprint")


class ExposureWatcher:
    """
    Watches the screen, on the device itself, for a locked app shown uncovered: the gantlet's target
    apps fill the screen with one loud colour, and BioKey's covers read as black (they are secure).
    Each frame samples a 7x7 grid of pixels; a frame where a large part of them have the colour is
    one where the app showed. Only for apps painted that colour (tools/gantlet-targets).
    """

    FLAG = "/data/local/tmp/biokey_gantlet.watch"
    SCRIPT = (
        "f=/data/local/tmp/biokey_gantlet.raw; "
        "while [ -f {flag} ]; do "
        "{capture} || continue; "
        "set -- $(od -A n -t u4 -N 8 $f); w=$1; h=$2; line=\"F $(date +%s.%N)\"; "
        "for gy in 1 2 3 4 5 6 7; do for gx in 1 2 3 4 5 6 7; do "
        "o=$(( 16 + ((h*gy/8)*w + w*gx/8)*4 )); "
        "line=\"$line $(od -A n -t u1 -j $o -N 3 $f | tr -s ' ' ',')\"; "
        "done; done; echo \"$line\"; done"
    )

    def __init__(self, rgb):
        self.rgb = rgb
        self.proc = None

    @staticmethod
    def _capture_cmd():
        ids = re.findall(r"^Display (\d+)", sh("dumpsys SurfaceFlinger --display-id", check=False), re.M)
        if len(ids) <= 1:
            return "screencap $f 2>/dev/null"
        disp = sh("dumpsys display", check=False)
        active = next(
            (m.group(1) for m in re.finditer(r'uniqueId="local:(\d+)"[^}]*\bstate ON\b', disp) if m.group(1) in ids),
            ids[0],
        )
        return f"(screencap -d {active} $f 2>/dev/null || screencap $f 2>/dev/null)"

    def start(self):
        sh(f"touch {self.FLAG}")
        cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + [
            "shell", self.SCRIPT.format(flag=self.FLAG, capture=self._capture_cmd())]
        self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)

    def stop(self):
        """Stops watching. Returns (frames, frames where the app showed)."""
        sh(f"rm -f {self.FLAG} /data/local/tmp/biokey_gantlet.raw", check=False)
        try:
            out, _ = self.proc.communicate(timeout=15)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            out, _ = self.proc.communicate()
        finally:
            sh("rm -f /data/local/tmp/biokey_gantlet.raw", check=False)
        frames = shown = 0
        for line in out.splitlines():
            if not line.startswith("F "):
                continue
            pixels = [list(map(int, p.strip(",").split(","))) for p in line.split()[2:] if p.strip(",").count(",") == 2]
            if not pixels:
                continue
            frames += 1
            if sum(self._is_app(p) for p in pixels) >= 0.35 * len(pixels):
                shown += 1
        return frames, shown

    def _is_app(self, pixel):
        # The colour, or the colour dimmed (under a dialog's scrim).
        r, g, b = pixel
        tr, tg, tb = self.rgb
        if r < 60:
            return False
        scale = r / tr
        return abs(g - tg * scale) <= 40 and abs(b - tb * scale) <= 40 * max(scale, 0.5)


class LatencyMarks:
    """
    BioKey's latency marks (core/diagnostics/LatencyMarks.kt), from a time on: one logcat line per
    moment on the lock path, "BioKeyLatency: <mark> <pkg> <uptimeMs> [engine]", every time on the
    phone's uptime clock. Read from logcat by time rather than after clearing it, so nothing else
    in the phone's log is lost.
    """

    LINE = re.compile(r"BioKeyLatency\s*:\s*(trigger|cover|prompt) (\S+) (\d+)(?: (\w+))?\s*$")
    # A second sign of the same launch (the tap, then the app's window) comes this soon after the
    # first; a later one is another launch.
    SAME_LAUNCH_MS = 2000

    def read(self, since):
        """The marks logged since [since] (the phone's clock, as device_now gives it): (mark, pkg, uptime ms, engine)."""
        # A time without a decimal point would be read as a number of lines.
        out = sh(f"logcat -d -v epoch -T {since:.3f} -s BioKeyLatency", check=False)
        marks = []
        for line in out.splitlines():
            m = self.LINE.search(line)
            if m:
                marks.append((m.group(1), m.group(2), int(m.group(3)), m.group(4)))
        return marks

    @classmethod
    def launches(cls, marks):
        """
        Each launch in [marks]: its engine, and how many ms after it started its cover was drawn
        and its prompt asked for (None when not seen). The first sign of a launch is when it
        started: a tap is covered before the app has a window, whose event says the same again.
        """
        current = {}
        done = []
        for mark, pkg, at, engine in marks:
            launch = current.get(pkg)
            if mark == "trigger":
                if launch is None or launch["prompt"] is not None or at - launch["start"] > cls.SAME_LAUNCH_MS:
                    if launch is not None:
                        done.append(launch)
                    current[pkg] = {"engine": engine or "?", "start": at, "cover": None, "prompt": None}
            elif launch is not None and at >= launch["start"] and launch[mark] is None:
                launch[mark] = at - launch["start"]
        return done + list(current.values())


def latency_note(launches):
    """A scenario's [launches], for its notes: "covered 41/38 ms and prompt asked for 260/251 ms after the launch"."""
    def ms(mark):
        return "/".join("-" if launch[mark] is None else str(launch[mark]) for launch in launches)
    engines = ", ".join(sorted({launch["engine"] for launch in launches}))
    return f"covered {ms('cover')} ms and prompt asked for {ms('prompt')} ms after the launch ({engines})"


def median(values):
    """The median of [values], in whole ms."""
    return round(statistics.median(values))


def percentile(values, p):
    """The [p]th percentile of [values], by nearest rank (one of them, never between two)."""
    ordered = sorted(values)
    return ordered[max(0, math.ceil(p / 100 * len(ordered)) - 1)]


def latency_table(timings):
    """[timings]: {(engine, scenario, mark): [ms]}. The summary's table, as lines to print."""
    rows = [("engine", "scenario", "until", "count", "median", "p90", "max")]
    for (engine, scenario, mark), values in sorted(timings.items()):
        rows.append((engine, scenario, mark, str(len(values)), str(median(values)),
                     str(percentile(values, 90)), str(max(values))))
    widths = [max(len(row[i]) for row in rows) for i in range(len(rows[0]))]
    lines = []
    for n, row in enumerate(rows):
        lines.append("  ".join(cell.ljust(w) if i < 3 else cell.rjust(w) for i, (cell, w) in enumerate(zip(row, widths))))
        if n == 0:
            lines.append("  ".join("-" * w for w in widths))
    return lines


def latency_medians(timings):
    """{engine: {scenario: {mark: median ms}}}, as the baseline holds them."""
    out = {}
    for (engine, scenario, mark), values in timings.items():
        out.setdefault(engine, {}).setdefault(scenario, {})[mark] = median(values)
    return out


def record_latency_baseline(path, timings, device):
    """
    Writes this run's medians to [path]. Only the engines this run measured are replaced: the
    emulator gantlet runs each engine on its own, one after the other.
    """
    baseline = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            baseline = json.load(f)
    for engine, medians in latency_medians(timings).items():
        baseline[engine] = {"device": device, "recorded": datetime.date.today().isoformat(), "medians_ms": medians}
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(baseline, f, indent=2, sort_keys=True)
        f.write("\n")


def compare_latency(path, timings, device, budget):
    """
    The medians in [timings] slower than [path]'s by more than [budget] ("percent,ms": slower by
    both), as lines to print; and notes on what couldn't be compared.
    """
    percent, floor = (float(x) for x in budget.split(","))
    with open(path, encoding="utf-8") as f:
        baseline = json.load(f)
    slower, notes = [], []
    for engine, medians in sorted(latency_medians(timings).items()):
        recorded = baseline.get(engine)
        if recorded is None:
            notes.append(f"{engine}: no baseline for this engine")
            continue
        if recorded.get("device") != device:
            notes.append(f"{engine}: the baseline was recorded on {recorded.get('device')}, not on {device}")
        for scenario, marks in sorted(medians.items()):
            for mark, median in sorted(marks.items()):
                base = recorded.get("medians_ms", {}).get(scenario, {}).get(mark)
                if base is None:
                    notes.append(f"{engine}, {scenario}, until the {mark}: not in the baseline")
                elif median > base * (1 + percent / 100) and median - base >= floor:
                    slower.append(f"{engine}, {scenario}: until the {mark} {median} ms, {median - base} ms slower "
                                  f"than the baseline's {base} ms")
    return slower, notes


class Events:
    """The window manager's event log, from a mark on."""

    LINE = re.compile(r"^\s*(\d+\.\d+)\s+\d+\s+\d+\s+\w\s+(wm_\w+)\s*:\s*\[(.*)\]")

    def mark(self):
        sh("logcat -b events -c")

    def read(self):
        events = []
        for line in sh("logcat -b events -d -v epoch").splitlines():
            m = self.LINE.match(line)
            if m:
                events.append((float(m.group(1)), m.group(2), m.group(3)))
        return events


def device_now():
    """The phone's clock: event times are its, not this computer's."""
    return float(sh("date +%s.%N").strip())


def keyguard_showing():
    return "isKeyguardShowing=true" in sh("dumpsys window | grep isKeyguardShowing", check=False)


def top_resumed():
    out = sh("dumpsys activity activities")
    m = re.search(r"topResumedActivity=ActivityRecord\{\S+ \S+ (\S+)", out) or \
        re.search(r"ResumedActivity: ActivityRecord\{\S+ \S+ (\S+)", out)
    return m.group(1) if m else ""


def launcher_package():
    out = sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
    return out.strip().splitlines()[-1].split("/")[0]


PACKAGE_RE = re.compile(r"^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$")
COMPONENT_RE = re.compile(r"^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$")


def check_package(pkg):
    if not PACKAGE_RE.match(pkg):
        raise ValueError(f"Invalid Android package name: {pkg!r}")
    return pkg


def launch_component(pkg):
    check_package(pkg)
    out = sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {shlex.quote(pkg)}")
    comp = out.strip().splitlines()[-1]
    if not COMPONENT_RE.match(comp):
        raise RuntimeError(f"Unexpected launcher component for {pkg}: {comp!r}")
    return comp


def home():
    sh("input keyevent KEYCODE_HOME")
    time.sleep(0.8)


def go_home_fully():
    """Out of any lock screen or prompt: Home until the home screen is in front."""
    for _ in range(4):
        # Folding can lock the phone (the "continue apps when folded" setting): with a fingerprint
        # to unlock it, carry on; without one, the scenario stops here.
        if FINGERPRINT is not None and "isKeyguardShowing=true" in sh("dumpsys window | grep isKeyguardShowing", check=False):
            lock_and_unlock_phone(FINGERPRINT)
        home()
        if launcher_package() in top_resumed():
            return
    raise RuntimeError("Couldn't get back to the home screen")


def open_app(pkg):
    sh(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {shlex.quote(launch_component(pkg))}")


def home_spots(labels, wait_reconnect=True):
    """
    Where each of [labels] is on the home screen (or inside a home-screen folder), read once
    before scenarios run so uiautomator never suspends BioKey's accessibility engine mid-test.
    Returns {label: (folder_tap_or_None, icon_tap)}.
    """
    ui_dump = "/data/local/tmp/biokey_gantlet_ui.xml"

    def dump():
        # uiautomator sometimes finds no window to read ("null root node"), mid-animation: again.
        for _ in range(5):
            sh(f"rm -f {ui_dump}", check=False)
            if "dumped to" in sh(f"uiautomator dump {ui_dump}", check=False):
                try:
                    return sh(f"cat {ui_dump}")
                finally:
                    sh(f"rm -f {ui_dump}", check=False)
            time.sleep(1)
        raise RuntimeError("uiautomator couldn't read the home screen")

    def center(bounds):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", bounds))
        return (x1 + x2) // 2, (y1 + y2) // 2

    def find(xml, desc):
        # An icon's name can carry more after a comma ("Messages, 2 notifications").
        m = re.search(r'content-desc="' + re.escape(desc) + r'(?:,[^"]*)?"[^>]*?bounds="([^"]+)"', xml)
        return center(m.group(1)) if m else None

    go_home_fully()
    xml = dump()
    spots = {}
    remaining = []
    for label in labels:
        spot = find(xml, label)
        if spot is not None:
            spots[label] = (None, spot)
        else:
            remaining.append(label)
    if remaining:
        for folder in re.findall(r'content-desc="(Folder: [^"]+)"', xml):
            if not remaining:
                break
            go_home_fully()
            folder_tap = find(dump(), folder)
            if folder_tap is None:
                continue
            sh(f"input tap {folder_tap[0]} {folder_tap[1]}")
            time.sleep(1.0)
            folder_xml = dump()
            for label in list(remaining):
                spot = find(folder_xml, label)
                if spot is not None:
                    spots[label] = (folder_tap, spot)
                    remaining.remove(label)
    go_home_fully()
    if wait_reconnect:
        time.sleep(6)  # BioKey's accessibility engine reconnects.
    return spots


def screen_size():
    out = sh("wm size")
    m = re.search(r"Override size: (\d+)x(\d+)", out) or re.search(r"Physical size: (\d+)x(\d+)", out)
    return int(m.group(1)), int(m.group(2))


def open_app_drawer():
    w, h = screen_size()
    sh(f"input swipe {w // 2} {int(h * 0.92)} {w // 2} {int(h * 0.25)} 300")
    time.sleep(1.5)


def drawer_spots(labels, wait_reconnect=True):
    """
    Where each of [labels] is in the app drawer, read once (uiautomator suspends accessibility
    services while it reads, BioKey's engine included: never during a scenario).
    """
    go_home_fully()
    open_app_drawer()
    ui_dump = "/data/local/tmp/biokey_gantlet_ui.xml"
    sh(f"rm -f {ui_dump}; uiautomator dump {ui_dump}", check=False)
    xml = sh(f"cat {ui_dump}; rm -f {ui_dump}", check=False)
    spots = {}
    # Only icons in the drawer's own list: the home screen is still in the dump, under the drawer,
    # and an app in its dock reads there too, where a tap lands on whatever drawer icon is on top.
    drawer = None
    try:
        root = ElementTree.fromstring(xml[xml.index("<?xml"):] if "<?xml" in xml else xml)
        drawer = next((n for n in root.iter("node") if n.get("resource-id", "").endswith(":id/apps_list_view")), None)
    except (ElementTree.ParseError, ValueError):
        pass
    for label in labels:
        for node in (drawer.iter("node") if drawer is not None else []):
            if label not in (node.get("text"), node.get("content-desc")):
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
            spots[label] = ((x1 + x2) // 2, (y1 + y2) // 2)
            break
    go_home_fully()
    if wait_reconnect:
        time.sleep(6)  # BioKey's accessibility engine reconnects.
    return spots


def app_label(pkg):
    check_package(pkg)
    out = sh(f"dumpsys package {shlex.quote(pkg)}")
    m = re.search(r"nonLocalizedLabel=(.+?)(?:\s+[A-Za-z_]+=|$)", out, re.M)
    label = m.group(1).strip() if m else ""
    return label if label and label != "null" else None


class Result:
    def __init__(self, name):
        self.name = name
        self.problems = []
        self.notes = []
        self.skipped = False

    def skip(self, why):
        self.skipped = True
        self.notes = [f"skipped: {why}"]

    def fail(self, text):
        self.problems.append(text)

    def note(self, text):
        self.notes.append(text)


def check_locked(result, events, pkg, launcher, start, expect_lock=True):
    """The checks every scenario that opens a locked app makes."""
    # wm_set_resumed_activity: [display, package/activity, reason]: what the window manager put in front.
    resumed = [(t, body.split(",")[1]) for t, tag, body in events if tag == "wm_set_resumed_activity"]
    lock_resumes = [t for t, what in resumed if what == LOCK_SCREEN_SHORT]
    app_resumes = [t for t, what in resumed if what.startswith(pkg + "/")]
    lock_finishes = [t for t, tag, body in events if tag == "wm_finish_activity" and LOCK_SCREEN_SHORT in body]
    homes = [t for t, what in resumed if what.startswith(launcher + "/")]
    if not expect_lock:
        return
    if pkg in MAY_GO_HOME:
        # Reopens itself for ever: covered at first, given up on (Home) in the end, never shown.
        if not lock_resumes:
            result.fail("BioKey's lock screen never came up")
        else:
            result.note(f"lock screen up {lock_resumes[0] - start:.2f}s after the launch; "
                        f"in front at the end: {top_resumed() or 'nothing'}")
        return
    if not lock_resumes:
        result.fail("BioKey's lock screen never came up")
        return
    first_lock = lock_resumes[0]
    result.note(f"lock screen up {first_lock - start:.2f}s after the launch")
    if app_resumes:
        result.note(f"app in front {first_lock - app_resumes[0]:.2f}s before its lock screen (under the shield)")
    bounced = [t for t in homes if t > first_lock]
    if bounced:
        result.fail(f"sent Home {bounced[0] - first_lock:.2f}s after the lock screen came up")
    # A lock screen that closes because the app put itself over it is replaced by a new one (the
    # app covered again): only one that closes with none after it closed by itself.
    closed = [t for t in lock_finishes if t > first_lock and not any(l > t for l in lock_resumes)]
    replaced = [t for t in lock_finishes if t > first_lock and any(l > t for l in lock_resumes)]
    if replaced:
        result.note(f"covered again {len(replaced)}x (the app came back over its lock screen)")
    if closed:
        result.fail(f"the lock screen closed by itself {closed[0] - first_lock:.2f}s after coming up")
    top = top_resumed()
    if LOCK_SCREEN_SHORT not in top:
        result.fail(f"in front at the end: {top or 'nothing'}, not the lock screen")


def run_open(result, pkg, launcher, how, settle=4.0):
    events = Events()
    events.mark()
    start = device_now()
    how()
    time.sleep(settle)
    check_locked(result, events.read(), pkg, launcher, start)


def scenarios(pkg, launcher, display, label, hinge=None, fingerprint=None, drawer_spot=None, home_spot=None):
    def tapped_in_app_drawer(warm):
        def run(r):
            if drawer_spot is None:
                r.skip("not found in the app drawer (--drawer, and give its name: --locked package=Name)")
                return
            if hinge is not None:
                hinge.unfold()  # Where the spots were read.
            go_home_fully()
            if warm:
                open_app(pkg)
                time.sleep(3)
                go_home_fully()
            else:
                sh(f"am force-stop {shlex.quote(pkg)}")
            open_app_drawer()
            run_open(r, pkg, launcher, lambda: sh(f"input tap {drawer_spot[0]} {drawer_spot[1]}"))
        return run

    def tapped_three_times_in_drawer(r):
        if drawer_spot is None:
            r.skip("not found in the app drawer (--drawer, and give its name: --locked package=Name)")
            return
        if hinge is not None:
            hinge.unfold()
        for attempt in range(3):
            go_home_fully()
            open_app_drawer()
            sub = Result(f"attempt {attempt + 1}")
            run_open(sub, pkg, launcher, lambda: sh(f"input tap {drawer_spot[0]} {drawer_spot[1]}"), settle=3.0)
            for p in sub.problems:
                r.fail(f"attempt {attempt + 1}: {p}")

    def cold_start(r):
        go_home_fully()
        sh(f"am force-stop {shlex.quote(pkg)}")
        run_open(r, pkg, launcher, lambda: open_app(pkg))

    def warm_start(r):
        go_home_fully()
        open_app(pkg)  # Warms it up (and covers it).
        time.sleep(3)
        go_home_fully()
        run_open(r, pkg, launcher, lambda: open_app(pkg))

    def tapped_on_home_screen(r):
        if not label:
            r.skip("give its icon's name: --locked package=Name")
            return
        if home_spot is None:
            r.skip(f"no '{label}' icon on the home screen or in its folders")
            return
        if hinge is not None:
            hinge.unfold()
        go_home_fully()
        sh(f"am force-stop {shlex.quote(pkg)}")
        folder_tap, icon_tap = home_spot
        if folder_tap is not None:
            sh(f"input tap {folder_tap[0]} {folder_tap[1]}")
            time.sleep(1.0)
        run_open(r, pkg, launcher, lambda: sh(f"input tap {icon_tap[0]} {icon_tap[1]}"))

    def tapped_three_times_in_a_row(r):
        # As in the report: open, back out, open again, three times.
        for attempt in range(3):
            go_home_fully()
            sub = Result(f"attempt {attempt + 1}")
            run_open(sub, pkg, launcher, lambda: open_app(pkg), settle=3.0)
            for p in sub.problems:
                r.fail(f"attempt {attempt + 1}: {p}")

    def back_at_once_after_home(r):
        # Home from the lock screen, then straight back (a quick switch's timing).
        go_home_fully()
        open_app(pkg)
        time.sleep(3)
        home()
        run_open(r, pkg, launcher, lambda: open_app(pkg))

    def opened_on(screen):
        def run(r):
            if not display.may_emulate:
                r.skip("screen sizes are only emulated with --emulate-foldables (see the warning)")
                return
            go_home_fully()
            display.emulate(screen)
            try:
                go_home_fully()
                sh(f"am force-stop {shlex.quote(pkg)}")
                run_open(r, pkg, launcher, lambda: open_app(pkg))
            finally:
                go_home_fully()
                display.restore()
                time.sleep(2)
        run.__name__ = f"cold start on the {screen[0]}"
        return run

    def folded_and_unfolded_under_the_lock_screen(r):
        if not display.may_emulate:
            r.skip("screen sizes are only emulated with --emulate-foldables (see the warning)")
            return
        go_home_fully()
        events = Events()
        events.mark()
        start = device_now()
        open_app(pkg)
        time.sleep(3)
        try:
            for screen in (FOLD7_COVER, FOLD7_INNER, FOLD7_INNER_LAND, FOLD7_INNER, FOLD7_COVER, FLIP7_COVER):
                display.emulate(screen)
                top = top_resumed()
                if LOCK_SCREEN_SHORT not in top:
                    r.fail(f"on the {screen[0]}: {top or 'nothing'} in front, not the lock screen")
        finally:
            display.restore()
            time.sleep(2.5)
        check_locked(r, events.read(), pkg, launcher, start)

    def hinge_cold_start(folded):
        def run(r):
            if hinge is None:
                r.skip("folds for real only on a foldable emulator (--hinge)")
                return
            go_home_fully()
            hinge.fold() if folded else hinge.unfold()
            try:
                go_home_fully()
                sh(f"am force-stop {shlex.quote(pkg)}")
                run_open(r, pkg, launcher, lambda: open_app(pkg))
            finally:
                go_home_fully()
                hinge.unfold()
        return run

    def hinge_under_the_lock_screen(r):
        if hinge is None:
            r.skip("folds for real only on a foldable emulator (--hinge)")
            return
        go_home_fully()
        hinge.unfold()
        events = Events()
        events.mark()
        start = device_now()
        open_app(pkg)
        time.sleep(3)
        try:
            for step, move in (("folded", hinge.fold), ("unfolded", hinge.unfold), ("folded again", hinge.fold),
                               ("unfolded again", hinge.unfold)):
                move()
                top = top_resumed()
                if pkg not in MAY_GO_HOME and LOCK_SCREEN_SHORT not in top:
                    r.fail(f"{step}: {top or 'nothing'} in front, not the lock screen")
        finally:
            hinge.unfold()
        check_locked(r, events.read(), pkg, launcher, start)

    def unlocked_then_folded_stays_open(r):
        """Unlocked with the fingerprint, then folded and unfolded: still open, not asked again."""
        if hinge is None or fingerprint is None:
            r.skip("needs a foldable emulator with a fingerprint (--hinge --fingerprint)")
            return
        if pkg in MAY_GO_HOME:
            r.skip("reopens itself by design")
            return
        go_home_fully()
        hinge.unfold()
        open_app(pkg)
        # An app that opens its main screen over its lock screen is covered again: the prompt to
        # answer is the newest lock screen's, so touch until the app is in front.
        for _ in range(3):
            time.sleep(2.5)
            fingerprint.touch()
            time.sleep(2)
            if top_resumed().startswith(pkg + "/"):
                break
        if not top_resumed().startswith(pkg + "/"):
            r.fail(f"not open after the fingerprint: {top_resumed() or 'nothing'} in front")
            return
        events = Events()
        events.mark()
        locked_by_fold = False
        try:
            for step, move in (("folded", hinge.fold), ("unfolded", hinge.unfold)):
                move()
                if keyguard_showing():
                    # Folding locked the phone (the phone's "continue using apps on fold" setting,
                    # or an emulator that always sleeps on fold): every session ends with it.
                    locked_by_fold = True
                    break
                top = top_resumed()
                if not top.startswith(pkg + "/"):
                    r.fail(f"{step}: {top or 'nothing'} in front, not the unlocked app")
        finally:
            hinge.unfold()
        if locked_by_fold:
            r.note("folding locked the phone: the session must end with it")
            sh("input keyevent KEYCODE_WAKEUP")
            for _ in range(3):
                fingerprint.touch()  # The keyguard first; the app's own prompt, if one comes up, isn't answered.
                time.sleep(2)
                if not keyguard_showing():
                    break
            time.sleep(2)
            top = top_resumed()
            if top.startswith(pkg + "/"):
                r.fail("open again once the phone was unlocked: its session outlived the phone locking on fold")
            elif LOCK_SCREEN_SHORT not in top:
                r.note(f"in front once unlocked: {top or 'nothing'}")
        elif any(tag == "wm_set_resumed_activity" and LOCK_SCREEN_SHORT in body for _, tag, body in events.read()):
            r.fail("asked to unlock again after folding")
        # Locking the phone ends the session: the next open is covered again.
        lock_and_unlock_phone(fingerprint)
        go_home_fully()
        sub = Result("after locking the phone")
        run_open(sub, pkg, launcher, lambda: open_app(pkg))
        for p in sub.problems:
            r.fail(f"after locking the phone: {p}")

    def home_from_the_lock_screen_stays_home(r):
        if pkg in MAY_GO_HOME:
            r.skip("reopens itself by design")
            return
        go_home_fully()
        open_app(pkg)
        time.sleep(3)
        events = Events()
        events.mark()
        go_home_fully()
        time.sleep(3)
        got = events.read()
        if launcher not in top_resumed():
            r.fail(f"not on the home screen after Home: {top_resumed()}")
        if any(tag == "wm_on_resume_called" and LOCK_SCREEN in body for _, tag, body in got):
            r.fail("the lock screen came back by itself after Home")

    def back_from_the_lock_screen(r):
        if pkg in MAY_GO_HOME:
            r.skip("reopens itself by design")
            return
        go_home_fully()
        open_app(pkg)
        time.sleep(3)
        for _ in range(3):
            sh("input keyevent KEYCODE_BACK")
            time.sleep(1)
            if launcher in top_resumed():
                break
        if launcher not in top_resumed():
            r.fail(f"Back didn't leave the lock screen: {top_resumed()} in front")
        elif pkg in top_resumed():
            r.fail("Back left the app open")

    return [
        ("tapped in the app drawer, cold", tapped_in_app_drawer(warm=False)),
        ("tapped in the app drawer, warm", tapped_in_app_drawer(warm=True)),
        ("tapped in the app drawer three times in a row", tapped_three_times_in_drawer),
        ("cold start", cold_start),
        ("warm start", warm_start),
        ("tapped on the home screen (in a folder)", tapped_on_home_screen),
        ("opened three times in a row", tapped_three_times_in_a_row),
        ("Home, then straight back", back_at_once_after_home),
        (f"cold start on the {FOLD7_COVER[0]}", opened_on(FOLD7_COVER)),
        (f"cold start on the {FOLD7_INNER[0]}", opened_on(FOLD7_INNER)),
        (f"cold start on the {FOLD7_INNER_LAND[0]}", opened_on(FOLD7_INNER_LAND)),
        (f"cold start on the {FLIP7_COVER[0]}", opened_on(FLIP7_COVER)),
        ("folded and unfolded under the lock screen", folded_and_unfolded_under_the_lock_screen),
        ("cold start folded (hinge)", hinge_cold_start(folded=True)),
        ("cold start unfolded (hinge)", hinge_cold_start(folded=False)),
        ("folded and unfolded under the lock screen (hinge)", hinge_under_the_lock_screen),
        ("Home from the lock screen stays Home", home_from_the_lock_screen_stays_home),
        ("Back from the lock screen", back_from_the_lock_screen),
        ("unlocked, folded and unfolded: stays open; locking the phone locks it", unlocked_then_folded_stays_open),
    ]


def main():
    global ADB, SERIAL, FINGERPRINT
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--locked", action="append", required=True, help="a package locked in BioKey, optionally with its icon's name: com.twitter.android=X (repeatable)")
    parser.add_argument("--serial", help="adb serial, when more than one device is connected")
    parser.add_argument("--only", help="run only scenarios whose name contains this")
    parser.add_argument("--emulate-foldables", action="store_true",
                        help="resize the screen to foldables' screens. Test phones and emulators only: the home "
                             "screen's launcher can delete icons and folders that don't fit a tablet-sized grid")
    parser.add_argument("--hinge", action="store_true", help="a foldable emulator: fold and unfold it for real")
    parser.add_argument("--fingerprint", action="store_true",
                        help="an emulator with fingerprint 1 enrolled: also unlock apps, and lock the phone")
    parser.add_argument("--watch-exposure", metavar="R,G,B",
                        help="fail a scenario if the screen shows this colour uncovered (tools/gantlet-targets "
                             "apps: 220,0,120)")
    parser.add_argument("--drawer", action="store_true",
                        help="also open the apps by tapping them in the app drawer (as people do; give each "
                             "--locked app its name). Their spots are read once, before the scenarios")
    parser.add_argument("--may-go-home", action="append", default=[],
                        help="a package that reopens itself by design: covered, then given up on (Home)")
    parser.add_argument("--latency-baseline", metavar="FILE", default=LATENCY_BASELINE,
                        help="the latency baseline to compare with or record (default: "
                             "tools/gantlet-latency-baseline.json)")
    parser.add_argument("--latency-budget", metavar="PERCENT,MS", nargs="?", const=LATENCY_BUDGET,
                        help="fail the run if a median latency is slower than the baseline's by more than this "
                             f"percentage and this many ms (default when given alone: {LATENCY_BUDGET})")
    parser.add_argument("--record-latency-baseline", action="store_true",
                        help="write this run's median latencies to the baseline, for the engines it measured "
                             "(only from a run where every scenario passed)")
    args = parser.parse_args()
    ADB = find_adb()
    SERIAL = args.serial
    MAY_GO_HOME.update(check_package(pkg) for pkg in args.may_go_home)
    hinge = Hinge() if args.hinge else None
    fingerprint = FINGERPRINT = Fingerprint() if args.fingerprint else None

    if "Awake" not in sh("dumpsys power | grep mWakefulness=", check=False):
        sys.exit("Wake and unlock the phone first")
    if "isKeyguardShowing=true" in sh("dumpsys window | grep isKeyguardShowing", check=False):
        sys.exit("Unlock the phone first")
    version = re.search(r"versionName=(\S+)", sh(f"dumpsys package {BIOKEY}"))
    launcher = launcher_package()
    device = f"{sh('getprop ro.product.model').strip()}, Android {sh('getprop ro.build.version.release').strip()}"
    print(f"BioKey {version.group(1) if version else '?'} on {device}, home screen {launcher}")

    display = Display(may_emulate=args.emulate_foldables)
    if display.may_emulate:
        print("Emulating foldables' screens: the home screen's layout may lose icons that don't fit them.")
    watcher = ExposureWatcher(tuple(map(int, args.watch_exposure.split(",")))) if args.watch_exposure else None
    specs = []
    for spec in args.locked:
        pkg, _, explicit_label = spec.partition("=")
        check_package(pkg)
        specs.append((pkg, explicit_label or app_label(pkg)))
    labels = [label for _, label in specs if label]
    spots = {}
    home_icon_spots = {}
    ran_uiautomator = False
    if args.drawer and labels:
        if hinge is not None:
            hinge.unfold()
        spots = drawer_spots(labels, wait_reconnect=False)
        ran_uiautomator = True
        print(f"In the app drawer: {', '.join(spots) or 'none of them'}")
    want_home_tap = not args.only or args.only.lower() in "tapped on the home screen (in a folder)"
    if want_home_tap and labels:
        if hinge is not None:
            hinge.unfold()
        home_icon_spots = home_spots(labels, wait_reconnect=False)
        ran_uiautomator = True
    if ran_uiautomator:
        time.sleep(6)  # BioKey's accessibility engine reconnects after uiautomator pre-scans.
    results = []
    latency = LatencyMarks()
    # {(engine, scenario, "cover" or "prompt"): [ms after the launch]}, every app's together.
    timings = {}
    try:
        for pkg, label in specs:
            for name, fn in scenarios(pkg, launcher, display, label, hinge, fingerprint,
                                      spots.get(label), home_icon_spots.get(label)):
                if args.only and args.only.lower() not in name.lower():
                    continue
                result = Result(f"{pkg}: {name}")
                # The unlock scenario shows the app on purpose, once unlocked.
                watching = watcher is not None and not name.startswith("unlocked")
                if watching:
                    watcher.start()
                since = device_now()
                try:
                    fn(result)
                except Exception as e:  # A scenario that can't run is a failure, not a crash of the run.
                    result.fail(f"couldn't run: {e}")
                finally:
                    if watching:
                        frames, shown = watcher.stop()
                        if shown and not result.skipped:
                            result.fail(f"the app showed uncovered in {shown} of {frames} screenshots")
                        elif frames and not result.skipped:
                            result.note(f"never shown uncovered ({frames} screenshots)")
                    try:
                        launches = [] if result.skipped else LatencyMarks.launches(latency.read(since))
                    except Exception as e:  # Timings missing are a note, not a failure of the scenario.
                        launches = []
                        result.note(f"latency marks unread: {e}")
                    for launch in launches:
                        for mark in ("cover", "prompt"):
                            if launch[mark] is not None:
                                timings.setdefault((launch["engine"], name, mark), []).append(launch[mark])
                    if launches:
                        result.note(latency_note(launches))
                results.append(result)
                status = "FAIL" if result.problems else "skip" if result.skipped else "pass"
                print(f"[{status}] {result.name}")
                for p in result.problems:
                    print(f"         ! {p}")
                for n in result.notes:
                    print(f"           {n}")
    finally:
        display.restore()
        try:
            go_home_fully()
        except Exception:
            pass
    failed = [r for r in results if r.problems]
    skipped = [r for r in results if r.skipped and not r.problems]
    print(f"\n{len(results) - len(failed) - len(skipped)} of {len(results)} scenarios passed, "
          f"{len(failed)} failed, {len(skipped)} skipped")

    if timings:
        print("\nLatency, in ms after the launch started (the tap, or the app's window; compatibility mode: the "
              "app's resume), until its cover was drawn and its prompt asked for:")
        for line in latency_table(timings):
            print(f"  {line}")
    else:
        print("\nNo latency marks: BioKey's debug build logs them (a release build never does).")
    too_slow = False
    if args.latency_budget:
        if not timings:
            print("No latencies to compare with the baseline.")
            too_slow = True
        elif not os.path.exists(args.latency_baseline):
            print(f"No latency baseline at {args.latency_baseline}: record one with --record-latency-baseline.")
            too_slow = True
        else:
            slower, notes = compare_latency(args.latency_baseline, timings, device, args.latency_budget)
            for n in notes:
                print(f"  {n}")
            for s in slower:
                print(f"  ! {s}")
            print(f"{len(slower)} median latencies slower than the baseline by more than {args.latency_budget} (%, ms)")
            too_slow = bool(slower)
    if args.record_latency_baseline:
        if failed:
            print("Latency baseline not recorded: the timings of a run with failures aren't the ones to hold to.")
        elif not timings:
            print("Latency baseline not recorded: no latency marks.")
        else:
            record_latency_baseline(args.latency_baseline, timings, device)
            print(f"Latency baseline recorded: {args.latency_baseline}")
    sys.exit(1 if failed or too_slow else 0)


if __name__ == "__main__":
    main()
