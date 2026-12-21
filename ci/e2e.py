#!/usr/bin/env python3
"""Drives WiseTV mobile on a phone emulator the way a person would: by tapping and swiping.

Usage: e2e.py <results-dir> <apk>
Finds things on screen with uiautomator, taps them through adb, waits for the app's own log
lines (tag "WiseTV"), takes screenshots, and records pass/fail checks in <results-dir>/report.txt.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request

OUT = sys.argv[1]
APK = sys.argv[2]
PKG = "com.wisetv.mobile"
SERVER = "http://10.0.2.2:8080"
BACK, HOME = 4, 3

os.makedirs(OUT, exist_ok=True)
checks = []
shots = 0


def sh(cmd, timeout=90):
    try:
        return subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=timeout, errors="replace").stdout
    except subprocess.TimeoutExpired:
        return ""


def say(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def key(code, pause=0.8):
    sh(f"adb shell input keyevent {code}")
    time.sleep(pause)


def shot(name):
    global shots
    shots += 1
    path = os.path.join(OUT, f"{shots:02d}-{name}.png")
    subprocess.run(f"adb exec-out screencap -p > '{path}'", shell=True, timeout=60)
    say(f"screenshot {os.path.basename(path)}")


def app_log():
    return [l for l in sh("adb logcat -d -v time -s WiseTV:I").splitlines() if "WiseTV" in l]


def mark():
    return len(app_log())


def last_log(pattern, since=0):
    rx = re.compile(pattern)
    hits = [l for l in app_log()[since:] if rx.search(l)]
    return hits[-1] if hits else None


def wait_log(pattern, timeout=40, since=0):
    end = time.time() + timeout
    rx = re.compile(pattern)
    while time.time() < end:
        for line in app_log()[since:]:
            if rx.search(line):
                return line
        time.sleep(1)
    return None


def check(name, ok, detail=""):
    checks.append((name, bool(ok), detail))
    say(f"{'PASS' if ok else 'FAIL'}: {name} {detail}")


def step(title):
    say(f"--- {title}")


def crashed():
    out = sh("adb logcat -d -b crash")
    if PKG in out:
        return out
    # "isn't responding" pop-ups are switched off (see run()), so look for WiseTV's own in the log.
    return sh(f"adb logcat -d -b system | grep 'ANR in {PKG}'")


# ---------------------------------------------------------------- finding things on screen

NODE = re.compile(r'<node [^>]*?>')
ATTR = re.compile(r'(\w[\w-]*)="([^"]*)"')


def nodes():
    """The current screen's accessibility nodes: dicts with text, desc and centre."""
    for _ in range(4):
        sh("adb shell rm -f /sdcard/ui.xml")
        sh("adb shell uiautomator dump --compressed /sdcard/ui.xml", timeout=40)
        xml = sh("adb shell cat /sdcard/ui.xml")
        if "<hierarchy" in xml:
            out = []
            for m in NODE.finditer(xml):
                a = dict(ATTR.findall(m.group(0)))
                b = re.findall(r"\d+", a.get("bounds", ""))
                if len(b) != 4:
                    continue
                x1, y1, x2, y2 = map(int, b)
                out.append({"text": a.get("text", ""), "desc": a.get("content-desc", ""), "x": (x1 + x2) // 2, "y": (y1 + y2) // 2,
                            "x1": x1, "y1": y1, "x2": x2, "y2": y2})
            return out
        time.sleep(1.5)
    return []


def find(text=None, desc=None, exact=True, timeout=15, where=None):
    end = time.time() + timeout
    while time.time() < end:
        for n in nodes():
            for want, got in ((text, n["text"]), (desc, n["desc"])):
                if want is None or not got:
                    continue
                if (got == want) if exact else (want.lower() in got.lower()):
                    if where is None or where(n):
                        return n
        time.sleep(1)
    return None


def scroll_to(text=None, desc=None, exact=True, tries=6):
    """Scrolls the screen up until the text is visible."""
    w, h = screen_size()
    for _ in range(tries):
        n = find(text, desc, exact, 2)
        if n and n["y"] < h * 0.78:
            return n
        sh(f"adb shell input swipe {w // 2} {int(h * 0.7)} {w // 2} {int(h * 0.35)} 400")
        time.sleep(1)
    return find(text, desc, exact, 2)


def tap(text=None, desc=None, exact=True, timeout=15, where=None, long=False, scroll=False):
    n = scroll_to(text, desc, exact) if scroll else find(text, desc, exact, timeout, where)
    if not n:
        say(f"not found on screen: {text or desc}")
        return False
    if long:
        sh(f"adb shell input swipe {n['x']} {n['y']} {n['x']} {n['y']} 900")
    else:
        sh(f"adb shell input tap {n['x']} {n['y']}")
    time.sleep(1.2)
    return True


def type_into(label, value):
    if not tap(label, exact=True):
        return False
    sh(f"adb shell input text '{value.replace(' ', '%s')}'")
    time.sleep(0.6)
    return True


def server_log():
    try:
        return open(os.path.join(OUT, "server-log.txt")).read()
    except OSError:
        return ""


def screen_size():
    m = re.search(r"(\d+)x(\d+)", sh("adb shell wm size"))
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)


# ---------------------------------------------------------------- the test

def provider(**how):
    """How the pretend provider answers catch-up requests from now on (nothing given: as usual)."""
    urllib.request.urlopen("http://127.0.0.1:8080/test/catchup?" + urllib.parse.urlencode(how), timeout=10).read()


def catch_up_trouble(ahead, ahead_again):
    """Jumping in a past program (one is playing) when the provider is slow, refuses or goes quiet.
    `ahead` shows the controls and skips 10 seconds ahead, `ahead_again` does it with the controls still up."""
    jump, plays = r"catchup jump to=(\d+)s minute=(\d+)", r"player state=READY live=false"
    minute = lambda line: int(re.search(jump, line).group(2)) if line else -1
    time.sleep(55)  # some way into the stream
    provider(delay=7)
    m = mark()
    ahead()
    time.sleep(1.5)
    ahead_again()
    wait_log(plays, 40, m)
    jumps = [minute(l) for l in app_log()[m:] if re.search(jump, l)]
    check("skipping ahead again while a jump loads moves on one more minute", len(jumps) == 2 and jumps[1] == jumps[0] + 1, f"(minutes {jumps})")
    shot("catchup-jumped-twice")
    for how, what, secs in ((dict(stall=2), "the provider goes quiet on is asked for again, and plays", 45),
                            (dict(refuse=6), "the provider refuses for a moment plays", 40)):
        time.sleep(6)  # the controls hide again
        provider(**how)
        m = mark()
        ahead()
        began = time.time()
        check(f"a jump {what}", wait_log(jump, 10, m) and wait_log(plays, secs, m), f"({time.time() - began:.0f} s)")
    provider()
    time.sleep(2)


def run():
    step("install and first launch")
    say(sh(f"adb install -r '{APK}'", timeout=180).strip())
    sh(f"adb shell setprop debug.wisetv.plex_tv {SERVER}")
    sh(f"adb shell setprop debug.wisetv.update_url {SERVER}/update/latest.json")
    sh(f"adb shell appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    sh(f"adb shell pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    sh("adb shell settings put system accelerometer_rotation 1")
    # Android's one-time "Viewing full screen" tip would swallow the next tap or Back press.
    sh("adb shell settings put secure immersive_mode_confirmations confirmed")
    # On a slow test machine the emulator's own home screen can stop responding: its pop-up would cover
    # WiseTV and take every tap. Show none, and close one that's already up by restarting the home screen.
    sh("adb shell settings put global hide_error_dialogs 1")
    sh("adb shell am force-stop com.google.android.apps.nexuslauncher")
    time.sleep(5)
    sh("adb logcat -c")
    sh(f"adb shell am start -n {PKG}/.ui.MainActivity")
    check("app starts on the add-playlist screen", wait_log(r"screen AddPlaylist", 60))
    time.sleep(3)
    shot("welcome")

    step("free channel presets are offered")
    tap("Free channels")
    time.sleep(1)
    check("the free playlists from WiseTV for Windows are listed", find("Samsung TV Plus", timeout=5) and find("Roku Channel", timeout=5))
    shot("free-channels")

    step("add an Xtream playlist")
    tap("Xtream Codes")
    type_into("Playlist name (optional)", "Test TV")
    type_into("Server address", SERVER)
    type_into("Username", "u")
    type_into("Password", "p")
    key(BACK)  # hide the keyboard
    shot("xtream-form")
    m = mark()
    tap("Add playlist")
    check("channels, movies and series load", wait_log(r"sync done", 120, m))
    check("group picker opens", wait_log(r"screen ManageGroups", 30, m))
    time.sleep(2)
    shot("choose-groups")
    m = mark()
    tap("Done")
    check("Live TV opens", wait_log(r"screen Main\(section=LIVE\)", 30, m))
    line = wait_log(r"epg done", 90, m)
    n = int(re.search(r"programmes=(\d+)", line).group(1)) if line else 0
    check("TV guide loads", n > 300, f"({n} programmes)")
    time.sleep(4)
    shot("guide")

    step("tap a channel: it plays at the top")
    w, h = screen_size()
    m = mark()
    # The guide's channel column is on the left; channel 1 shows its number under the logo.
    tap("1", where=lambda nd: nd["x"] < w * 0.25)
    check("channel plays in the mini player", wait_log(r"tune channel=News One", 20, m) and wait_log(r"player state=READY", 45, m))
    time.sleep(4)
    shot("mini-player")

    step("full screen")
    m = mark()
    tap(desc="Full screen")
    check("full-screen player opens", wait_log(r"screen Player", 20, m))
    time.sleep(2)
    tap("Got it", timeout=2)
    time.sleep(1)
    shot("player-controls")
    time.sleep(5)
    shot("player-clean")
    w2, h2 = screen_size()
    landscape = "landscape" if "SurfaceOrientation: 1" in sh("adb shell dumpsys input | grep SurfaceOrientation") or \
        "mCurrentRotation=ROTATION_90" in sh("adb shell dumpsys window displays | grep mCurrentRotation") else "portrait"
    say(f"orientation: {landscape}")

    dims = sh("adb shell dumpsys window displays | grep -m1 'cur='")
    say(dims.strip())
    mm = re.search(r"cur=(\d+)x(\d+)", dims)
    cw, ch = (int(mm.group(1)), int(mm.group(2))) if mm else (2400, 1080)

    step("timeshift: pause live TV, rewind, back to live")
    check("live TV plays through the timeshift buffer on the phone",
          any(re.search(r"timeshift start id=\d+ channel=News One HD store=the phone", l) for l in app_log()))
    # A screen dump takes longer than the controls stay up while playing, so taps go by position:
    # one tap on the picture shows the controls; Play/Pause is in the middle of the screen.
    def show_controls():
        sh(f"adb shell input tap {int(cw * 0.82)} {int(ch * 0.45)}")
        time.sleep(0.5)
    m = mark()
    show_controls()
    sh(f"adb shell input tap {cw // 2} {ch // 2}")
    line = wait_log(r"timeshift pause behind=\d+s", 10, m)
    check("pause", line)
    before = int(re.search(r"behind=(\d+)s", line).group(1)) if line else 0
    # Paused, the controls stay up: find the timeshift buttons now.
    back10 = find(desc="Back 10 seconds", timeout=8)
    live_btn = find(text="LIVE", exact=False, timeout=3)
    time.sleep(10)
    shot("timeshift-paused")
    m = mark()
    sh(f"adb shell input tap {cw // 2} {ch // 2}")   # Play (the controls are still up)
    line = wait_log(r"timeshift resume behind=\d+s", 10, m)
    behind = int(re.search(r"behind=(\d+)s", line).group(1)) if line else 0
    # The emulator may play a little slower than real time, so compare with where it was paused.
    check("play carries on from where it was paused, behind live", 8 <= behind - before <= 25, f"({before} s → {behind} s behind)")
    time.sleep(5)                                    # the controls hide again
    m = mark()
    if back10:
        show_controls()
        sh(f"adb shell input tap {back10['x']} {back10['y']}")
    line = wait_log(r"timeshift seek by=-10s behind=\d+s", 10, m)
    behind2 = int(re.search(r"behind=(\d+)s", line).group(1)) if line else 0
    check("rewind 10 seconds, and the time behind live held steady meanwhile", behind2 == behind + 10, f"({behind} s → {behind2} s behind)")
    m2 = mark()
    if live_btn:
        sh(f"adb shell input tap {live_btn['x']} {live_btn['y']}")   # still up after the rewind
    check("back to live", wait_log(r"timeshift live", 10, m2))
    shot("timeshift-bar")
    check("no playback error while rewinding and going back to live", not last_log(r"player error", m))
    time.sleep(6)   # the controls hide again, so the swipe below lands on the picture and not on the timeshift bar

    step("swipe up: next channel (HLS)")
    m = mark()
    sh(f"adb shell input swipe {cw // 2} {int(ch * 0.75)} {cw // 2} {int(ch * 0.25)} 250")
    check("swiping changes channel", wait_log(r"tune channel=World Report", 20, m))
    check("HLS channel plays", wait_log(r"player state=READY", 60, m))
    time.sleep(3)
    shot("player-hls-channel")

    step("controls: channel list and options")
    # Paused, the controls stay up: while playing they hide before a screen dump is done, and a tap
    # by name then misses. So: pause, find each control, and tap it where the dump found it.
    sh("adb shell input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(1)
    chan = find("Channels", timeout=3)
    if not chan:
        sh(f"adb shell input tap {int(cw * 0.82)} {int(ch * 0.45)}")
        time.sleep(0.5)
        chan = find("Channels", timeout=4)
    shot("player-controls-2")
    if chan:
        sh(f"adb shell input tap {chan['x']} {chan['y']}")
        time.sleep(1.5)
        shot("channel-panel")
        # Close the panel only if it opened: Back with no panel open leaves the player.
        if find("News One HD", exact=False, timeout=3):
            key(BACK)
            time.sleep(1)
    opened = False
    for _ in range(3):
        n = find(desc="Options", timeout=3)
        if not n:
            sh(f"adb shell input tap {int(cw * 0.82)} {int(ch * 0.45)}")
            time.sleep(0.5)
            n = find(desc="Options", timeout=4)
        if n:
            sh(f"adb shell input tap {n['x']} {n['y']}")
        if find("Audio", timeout=4) or find("Picture size", timeout=1):
            opened = True
            break
    check("player options open", opened)
    shot("player-options")
    if opened:
        m = mark()
        if tap("Stream info", timeout=4, scroll=True):
            check("Stream info opens, with the audio decoder's name", wait_log(r"stream info shown audio=\S*aac", 8, m), last_log(r"stream info shown", m) or "")
            time.sleep(2)
            check("Stream info shows the video decoder", find("Decoder", timeout=4) is not None)
            shot("stream-info")
        else:
            check("Stream info is in the player options", False)
        key(BACK)
    sh("adb shell input keyevent KEYCODE_MEDIA_PLAY")
    time.sleep(1)
    check("video decoder is logged", any("video decoder" in l for l in app_log()))

    step("background audio")
    m = mark()
    key(HOME, pause=3)
    check("the picture stops in the background", wait_log(r"video off \(background audio\)", 10, m))
    time.sleep(4)
    check("the sound keeps playing", not last_log(r"player state=(IDLE|ENDED)", m))
    sessions = sh("adb shell dumpsys media_session")
    check("a media session is published for the notification", PKG in sessions, "")
    sh("adb shell cmd statusbar expand-notifications")
    time.sleep(2)
    shot("notification")
    sh("adb shell cmd statusbar collapse")
    m = mark()
    sh(f"adb shell am start -n {PKG}/.ui.MainActivity")
    check("the picture comes back", wait_log(r"video on", 15, m))
    time.sleep(2)
    m = mark()
    key(BACK)
    check("Back returns to Live TV", wait_log(r"screen Main\(section=LIVE\)", 20, m))
    time.sleep(2)
    shot("live-after-player")

    step("list view and favorites")
    tap(desc="Show as a list")
    time.sleep(2)
    shot("channel-list")
    m = mark()
    if tap("Sports Arena", exact=False, long=True, timeout=8) or tap("Goal TV", exact=False, long=True, timeout=5):
        time.sleep(1.5)
        shot("channel-sheet")
        tap("Add to favorites")
        check("a channel can be added to favorites", wait_log(r"favorite .* -> true", 10, m))
    else:
        check("a channel can be added to favorites", False, "(no channel row found)")
    step("catch-up")
    m = mark()
    # The list row reads "1  News One HD" (exact, so the now-playing bar doesn't match).
    if tap("1  News One HD", long=True, timeout=8):
        time.sleep(1.5)
        shot("channel-sheet-catchup")
        tap("Watch from the start", timeout=5, scroll=True)
        check("'Watch from the start' plays the program on now from its start",
              wait_log(r"catchup channel=News One HD start=\S+ minutes=\d+ style=path", 20, m) and wait_log(r"player state=READY live=false", 45, m))
        check("the address uses the server's time zone", re.search(r"catchup stream=1 start=\S+ minutes=\d+ ok=True", server_log()) is not None)
        time.sleep(3)
        shot("catchup-playing")
        # Paused, the controls stay up: find the button that goes to live TV.
        sh("adb shell input keyevent KEYCODE_MEDIA_PAUSE")
        time.sleep(1)
        to_live = find(text="LIVE", exact=False, timeout=3)
        if not to_live:
            sh(f"adb shell input tap {int(cw * 0.82)} {int(ch * 0.45)}")
            time.sleep(0.5)
            to_live = find(text="LIVE", exact=False, timeout=5)
        shot("catchup-live-button")
        m = mark()
        if to_live:
            sh(f"adb shell input tap {to_live['x']} {to_live['y']}")
        check("LIVE goes from catch-up to the channel itself", wait_log(r"catchup to live TV", 10, m) and wait_log(r"tune channel=News One HD", 10, m)
              and wait_log(r"player state=READY live=true", 45, m))
        time.sleep(3)
        check("and it keeps playing", not last_log(r"player (error|state=IDLE live=true)", m))
        key(BACK)
        time.sleep(2)
    else:
        check("'Watch from the start' plays the program on now from its start", False, "(no channel row found)")
    # A provider whose list is hours behind: the rest is filled in.
    provider(marks=5, rows=2)
    m = mark()
    if tap("4  Capital News", long=True, timeout=8, scroll=True) and tap("Catch-up", exact=False, timeout=5, scroll=True):
        line = wait_log(r"catchup programs channel=Capital News marked=\d+ offered=\d+ from guide=\d+", 20, m)
        marked, offered, guide = (int(n) for n in re.findall(r"=(\d+)", line)) if line else (0, 0, 0)
        check("programs the provider hasn't marked yet are in the list", marked > 50 and guide >= 1 and offered >= marked + guide + 3,
              f"({marked} marked, {offered} in the list, {guide} of them from the TV guide)")
        time.sleep(2)
        shot("catchup-list-filled")
        key(BACK)
        time.sleep(1.5)
    else:
        check("programs the provider hasn't marked yet are in the list", False, "(couldn't open it)")
    provider()
    m = mark()
    # (The small player on top says "1  News One HD" too, now that the channel is playing: the row is below it.)
    if tap("1  News One HD", long=True, timeout=8, where=lambda nd: nd["y"] > screen_size()[1] * 0.36) and tap("Catch-up", exact=False, timeout=5, scroll=True):
        line = wait_log(r"catchup list channel=News One HD programs=\d+", 20, m)
        n = int(re.search(r"programs=(\d+)", line).group(1)) if line else 0
        check("catch-up list shows the past days' programs", n > 50, f"({n})")
        time.sleep(2)
        shot("catchup-list")
        # Fling well down the list (days back), past programs the provider lists twice, and back up.
        pid = sh(f"adb shell pidof {PKG}").strip()
        w, h = screen_size()
        for _ in range(8):
            sh(f"adb shell input swipe {w // 2} {int(h * 0.8)} {w // 2} {int(h * 0.2)} 150")
            time.sleep(0.4)
        time.sleep(1)
        shot("catchup-list-scrolled")
        check("scrolling the catch-up list down days of programs keeps WiseTV running",
              pid and sh(f"adb shell pidof {PKG}").strip() == pid, f"(pid {pid})")
        for _ in range(10):
            sh(f"adb shell input swipe {w // 2} {int(h * 0.2)} {w // 2} {int(h * 0.8)} 150")
            time.sleep(0.3)
        time.sleep(1)
        rows = [nd for nd in nodes() if nd.get("text", "").endswith(" min")]
        if len(rows) > 3:
            m = mark()
            sh(f"adb shell input tap {rows[3]['x']} {rows[3]['y']}")
            check("an older program plays", wait_log(r"play catchup channel=News One HD", 20, m) and wait_log(r"player state=READY live=false", 45, m))
            time.sleep(3)
            # The provider's catch-up stream can't be jumped in: skipping ahead asks for the program from
            # a later minute. Paused, the controls stay up long enough to find the button.
            sh("adb shell input keyevent KEYCODE_MEDIA_PAUSE")
            time.sleep(1)
            fwd = find(desc="Forward 10 seconds", timeout=3)
            if not fwd:
                sh(f"adb shell input tap {int(cw * 0.82)} {int(ch * 0.45)}")
                time.sleep(0.5)
                fwd = find(desc="Forward 10 seconds", timeout=5)
            before = len(re.findall(r"catchup stream=1 .* ok=True", server_log()))
            m = mark()
            if fwd:
                sh(f"adb shell input tap {fwd['x']} {fwd['y']}")
            check("skipping ahead in catch-up asks for the program from the next minute",
                  wait_log(r"catchup jump to=\d+s minute=1\b", 10, m) and wait_log(r"player state=READY live=false", 30, m))
            check("and the provider has it", len(re.findall(r"catchup stream=1 .* ok=True", server_log())) > before)
            check("no playback error while jumping in catch-up", not last_log(r"player error", m))
            time.sleep(2)
            shot("catchup-jumped")
            if fwd:
                catch_up_trouble(lambda: (show_controls(), sh(f"adb shell input tap {fwd['x']} {fwd['y']}")),
                                 lambda: sh(f"adb shell input tap {fwd['x']} {fwd['y']}"))
            key(BACK)
            time.sleep(1.5)
        key(BACK)
        time.sleep(1.5)
    else:
        check("catch-up list shows the past days' programs", False, "(couldn't open it)")

    tap(desc="Show the guide")
    time.sleep(1)

    step("movies")
    m = mark()
    tap("Movies", where=lambda nd: nd["y"] > h * 0.85)
    check("Movies opens", wait_log(r"screen Main\(section=MOVIES\)", 20, m))
    time.sleep(3)
    shot("movies")
    m = mark()
    tap("Test Movie 1 (2001)", timeout=10)
    check("movie page opens", wait_log(r"screen MovieDetail", 15, m))
    time.sleep(2)
    shot("movie-detail")
    m = mark()
    tap("Play")
    check("movie plays", wait_log(r"play kind=movie", 15, m) and wait_log(r"player state=READY live=false", 45, m))
    time.sleep(4)
    shot("movie-playing")
    m = mark()
    key(BACK)
    time.sleep(1)
    key(BACK)
    check("back to Movies with the now-playing bar", wait_log(r"screen Main\(section=MOVIES\)", 15, m))
    time.sleep(2)
    shot("now-playing-bar")

    step("series")
    m = mark()
    tap("Series", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(3)
    tap("Test Series 1", timeout=10)
    check("series page opens", wait_log(r"screen SeriesDetail", 15, m))
    time.sleep(3)
    shot("series-detail")
    key(BACK)

    step("search")
    m = mark()
    tap("Search", where=lambda nd: nd["y"] > h * 0.85)
    check("Search opens", wait_log(r"screen Main\(section=SEARCH\)", 15, m))
    tap("Channels, programs, movies, series", exact=False)
    sh("adb shell input text 'test'")
    time.sleep(3)
    key(BACK)
    shot("search-results")
    check("search finds movies and series", find("Test Movie", exact=False, timeout=8) is not None)

    step("Plex")
    tap("Settings", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(2)
    shot("settings")
    m = mark()
    if tap("Link your Plex account", scroll=True):
        time.sleep(2)
        shot("plex-link")
        check("Plex links with a code", wait_log(r"plex linked", 30, m))
        time.sleep(6)
        shot("plex-linked")
    tap("Movies", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(3)
    tap("Recently added", exact=False, timeout=5)
    time.sleep(2)
    shot("movie-categories")
    check("Plex libraries appear among the movie categories", find("Plex", exact=False, timeout=5) is not None)
    key(BACK)

    step("favorites, in an order of your own")
    tap("Live TV", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(2)
    m = mark()
    # Sports Arena is one already, from an earlier step. Now News One HD, World Report (HLS) and Capital News.
    for number in ("1", "2", "4"):
        tap(number, where=lambda nd: nd["x"] < w * 0.25, long=True)
        tap("Add to favorites")
        time.sleep(1)
    check("three favorites added", len([l for l in app_log()[m:] if re.search(r"favorite .* -> true", l)]) == 3)
    m = mark()
    tap("★ 1", where=lambda nd: nd["x"] < w * 0.25, long=True)
    time.sleep(1)
    shot("favorite-sheet")
    tap("Change the order of favorites")
    check("order of favorites opens", wait_log(r"screen ReorderFavorites", 10, m))
    time.sleep(1.5)
    first, last = find(desc="Move News One HD"), find(desc="Move Capital News", timeout=3)
    m = mark()
    if first and last:
        sh(f"adb shell input swipe {first['x']} {first['y']} {last['x']} {last['y'] + 10} 1500")
    check("dragging a favorite moves it", wait_log(r"favorites reordered: Sports Arena, World Report \(HLS\), Capital News, News One HD", 10, m),
          last_log(r"favorites reordered", m) or "")
    time.sleep(1)
    shot("favorites-order")
    key(BACK)
    time.sleep(1)

    step("back up to a file")
    tap("Settings", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(1)
    for _ in range(4):                 # to the top: the list may still be scrolled from an earlier step
        sh(f"adb shell input swipe {w // 2} {int(h * 0.35)} {w // 2} {int(h * 0.75)} 200")
        time.sleep(0.4)
    # The favorites the backup is checked for below are the ones kept here.
    urllib.request.urlopen(urllib.request.Request(f"{SERVER.replace('10.0.2.2', '127.0.0.1')}/control/no-channels", data=b""), timeout=5)
    m = mark()
    tap("Update playlist and TV guide now", scroll=True)
    check("a provider that suddenly sends no channels doesn't erase the ones there are",
          wait_log(r"sync: the provider sent no channels, keeping the ones from before", 60, m))
    check("and the guide still updates", wait_log(r"epg done", 90, m))
    urllib.request.urlopen(urllib.request.Request(f"{SERVER.replace('10.0.2.2', '127.0.0.1')}/control/channels", data=b""), timeout=5)
    m = mark()
    tap("Back up and restore", scroll=True)
    check("back up and restore opens", wait_log(r"screen Backup", 10, m))
    type_into("Backup password (optional)", "sesame")
    key(BACK)                          # hide the keyboard
    time.sleep(1)
    shot("backup")
    tap("Save a backup")
    time.sleep(3)
    shot("backup-file-picker")
    tap("SAVE", timeout=8) or tap("Save", timeout=5)
    check("the backup is saved with Android's file picker", wait_log(r"backup saved", 20, m))
    time.sleep(1)
    shot("backup-saved")
    saved = sh("adb shell cat '/sdcard/Download/WiseTV-backup-*.json'") or sh("adb shell 'cat /sdcard/Download/WiseTV-backup-*.json'")
    with open(os.path.join(OUT, "backup.json"), "w") as f:
        f.write(saved)
    b = json.loads(saved) if saved.startswith("{") else {"playlists": []}
    check("with the favorites in their order", b["playlists"] and [f["name"] for f in b["playlists"][0]["favorites"]] ==
          ["Sports Arena", "World Report (HLS)", "Capital News", "News One HD"])
    check("and the logins locked, not readable", "logins" in b and '"username"' not in saved and '"password"' not in saved)
    key(BACK)
    time.sleep(1)

    step("update offered")
    m = mark()
    try:
        urllib.request.urlopen(urllib.request.Request(f"{SERVER.replace('10.0.2.2', '127.0.0.1')}/control/update-on", data=b""), timeout=5)
    except Exception as e:  # noqa: BLE001
        say(f"control error: {e}")
    tap("Settings", where=lambda nd: nd["y"] > h * 0.85)
    time.sleep(1)
    tap("WiseTV mobile", exact=False, scroll=True)
    check("a new version is found and downloaded", wait_log(r"update ready 9\.9\.9", 60, m))
    time.sleep(4)
    shot("update-offer")

    step("restore the backup on a new phone (everything erased)")
    sh(f"adb shell pm clear {PKG}")
    sh(f"adb shell pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    m = mark()
    sh(f"adb shell am start -n {PKG}/.ui.MainActivity")
    check("WiseTV starts empty", wait_log(r"screen AddPlaylist", 60, m))
    time.sleep(3)
    tap("Restore a backup", scroll=True)
    check("a backup can be restored without a playlist", wait_log(r"screen Backup", 10, m))
    time.sleep(1)
    tap("Choose a backup file", scroll=True)
    time.sleep(3)
    shot("restore-file-picker")
    if not tap("WiseTV-backup", exact=False, timeout=4):
        tap(desc="Show roots", timeout=4)
        tap("Downloads", timeout=5)
        time.sleep(1.5)
        tap("WiseTV-backup", exact=False, timeout=6)
    check("the backup file opens", wait_log(r"backup opened from=Phone", 15, m))
    time.sleep(1)
    type_into("Password", "wrong")
    tap("Continue")
    check("a wrong password is refused", find("isn't the password", exact=False, timeout=10) is not None)
    shot("restore-password")
    tap("wrong", timeout=3)
    for _ in range(5):
        key(67, pause=0.1)             # delete it
    sh("adb shell input text sesame")
    time.sleep(0.5)
    tap("Continue")
    time.sleep(1)
    check("the right password opens it", find("Restore this backup?", timeout=10) is not None)
    shot("restore-confirm")
    m = mark()
    tap("Restore")
    check("everything is restored", wait_log(r"restore done playlists=1 of 1 favorites=4 gone=0 from=Phone", 120, m), last_log(r"restore ", m) or "")
    time.sleep(2)
    shot("restored")
    m = mark()
    tap("Go to Live TV")
    check("and WiseTV is ready to watch", wait_log(r"screen Main\(section=LIVE\)", 15, m))
    wait_log(r"epg done", 90, m)
    tap("Not now", timeout=10)         # the test's update is offered again
    tap("★ Favorites", timeout=10)
    time.sleep(2)
    shot("restored-favorites")
    stars = sorted((nd["y"], nd["text"]) for nd in nodes() if nd["text"].startswith("★ ") and nd["text"][2:].isdigit())
    check("favorites are back in their order", [t for _, t in stars] == ["★ 5", "★ 2", "★ 4", "★ 1"], f"({stars})")

    check("no crash", not crashed())


if __name__ == "__main__":
    try:
        run()
    except Exception as e:  # noqa: BLE001
        check("test script ran to the end", False, repr(e))
    finally:
        c = crashed()
        if c:
            open(os.path.join(OUT, "crash.txt"), "w").write(c)
        open(os.path.join(OUT, "app-log.txt"), "w").write("\n".join(app_log()))
        sh(f"adb logcat -d -v time > '{os.path.join(OUT, 'logcat.txt')}'")
        passed = sum(1 for _, ok, _ in checks if ok)
        with open(os.path.join(OUT, "report.txt"), "w") as f:
            f.write(f"{passed}/{len(checks)} checks passed\n\n")
            for name, ok, detail in checks:
                f.write(f"{'PASS' if ok else 'FAIL'}  {name} {detail}\n")
        print(open(os.path.join(OUT, "report.txt")).read())
        sys.exit(0 if checks and passed == len(checks) else 1)
