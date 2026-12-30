#!/usr/bin/env python3
"""The click-through of the iPhone app on simulators (iosApp/CairnUITests), for Codemagic's "iOS app (unsigned)".

    ios_clicks.py "smallest"                 ios_clicks.py "smallest and largest"

Builds the app and the walk once, then for each size: a new simulator, made-up photos and a video from ios_clicks_media,
the walk, and in CM_BUILD_DIR
    clicks-<size>.zip      the pictures, named by area and number
    clicks-faults.txt      what was found on every size, a line each: FAULT (wrong), NOTE (worth a look), XCODE (what
                           only Xcode saw: a crash, a part at its limit), CUT and NOT RUN (the time was up), DONE
    clicks-<size>.log      what xcodebuild said, for a walk that did not run
The simulators are deleted afterwards. Nothing is downloaded or sent. Ends with 1 if anything was wrong.

Limits: SIZE_LIMIT for one size, TOTAL_LIMIT for all of it with the build. A walk at its limit leaves the rest out and
ends by itself; one that hangs is stopped, and what it had written is kept.
"""
import datetime
import json
import os
import pathlib
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
APP_ID = "com.cairnlabs.app.dev"
BUILD_LIMIT = 8 * 60
SIZE_LIMIT = 20 * 60
TOTAL_LIMIT = 45 * 60
AREA_LIMIT = 7 * 60  # one test; Xcode stops it there and goes on with the next

# By screen, the first one this Mac's newest iOS 26 can make. The walk itself knows no model.
SIZES = {
    "smallest": ["iPhone SE (3rd generation)", "iPhone 13 mini", "iPhone 12 mini", "iPhone 17e", "iPhone 16e"],
    "largest": ["iPhone 17 Pro Max", "iPhone 16 Pro Max", "iPhone 16 Plus", "iPhone Air"],
}
PLACEHOLDER = re.compile(rb"2001:01:01 10:00:00")


def say(text):
    print(text, flush=True)


def simctl(*args, limit=180, check=True):
    done = subprocess.run(["xcrun", "simctl", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=limit)
    if done.returncode and check:
        raise RuntimeError(f"simctl {args[0]}: {done.stdout.strip()[-400:]}")
    return done.stdout


def run(command, log, limit, env=None):
    """Runs [command] into the file [log]. At the limit it is asked to stop, which lets Xcode finish its result, then made to."""
    with open(log, "wb") as out:
        process = subprocess.Popen(command, stdout=out, stderr=subprocess.STDOUT, env=env, start_new_session=True)
        try:
            return process.wait(timeout=limit), False
        except subprocess.TimeoutExpired:
            for sign, wait in ((signal.SIGINT, 45), (signal.SIGKILL, 10)):
                try:
                    os.killpg(process.pid, sign)
                except ProcessLookupError:
                    pass
                try:
                    process.wait(timeout=wait)
                    break
                except subprocess.TimeoutExpired:
                    continue
            return process.returncode, True


def build(out, simulator):
    """One build for all sizes, on top of the simulator build this workflow has made already."""
    log = out / "build-clicks.log"
    code, cut = run(
        ["xcodebuild", "build-for-testing", "-project", str(ROOT / "iosApp/Cairn.xcodeproj"), "-scheme", "CairnClicks",
         "-configuration", "Debug", "-destination", f"id={simulator}", "-derivedDataPath", str(out / "dd-sim")], log, BUILD_LIMIT)
    if code or cut:
        lines = log.read_text(errors="replace").splitlines()
        wrong = [line for line in lines if "error:" in line]
        raise RuntimeError("the click-through does not build:\n" + "\n".join(wrong[:60] or lines[-40:]))
    products = out / "dd-sim/Build/Products"
    runs = sorted(products.glob("CairnClicks*.xctestrun")) or sorted(products.glob("*.xctestrun"))
    apps = [p for p in sorted((products / "Debug-iphonesimulator").glob("*.app")) if not p.name.endswith("-Runner.app")]
    if not runs or not apps:
        raise RuntimeError("the build left no .xctestrun or no app")
    return runs[-1], apps[0]


def choose(size, types, runtimes):
    """(device type, runtime) for a size: the newest iOS 26 there is, and the first model of the list it takes."""
    ios = [r for r in runtimes if r.get("isAvailable", True) and re.search(r"SimRuntime\.iOS-26-", r["identifier"])]
    ios.sort(key=lambda r: [int(n) for n in re.findall(r"\d+", r["identifier"].rsplit("iOS-", 1)[1])], reverse=True)
    if not ios:
        raise RuntimeError("no iOS 26 simulator runtime")
    named = {t["name"]: t["identifier"] for t in types}
    found = []
    for runtime in ios:
        takes = {t["identifier"] for t in runtime.get("supportedDeviceTypes", [])}
        found += [(name, named[name], runtime["identifier"]) for name in SIZES[size]
                  if name in named and (not takes or named[name] in takes)]
    if not found:
        raise RuntimeError(f"no simulator of the size \"{size}\"")
    return found


def make_device(size):
    types = json.loads(simctl("list", "devicetypes", "-j"))["devicetypes"]
    runtimes = json.loads(simctl("list", "runtimes", "-j"))["runtimes"]
    trouble = ""
    for name, kind, runtime in choose(size, types, runtimes):
        try:
            made = simctl("create", f"Clicks {size}", kind, runtime).strip().splitlines()[-1]
            return name, runtime.rsplit(".", 1)[1], made
        except RuntimeError as error:
            trouble = str(error)
    raise RuntimeError(trouble)


def media(folder, now=None):
    """The made-up photos with dates of this week, two of them a year ago to the day (Memories), and the video."""
    now = now or datetime.datetime.now()
    try:
        year_ago = now.replace(year=now.year - 1)
    except ValueError:  # 29 February
        year_ago = now - datetime.timedelta(days=365)
    files = []
    for source in sorted((HERE / "ios_clicks_media").iterdir()):
        target = pathlib.Path(folder) / source.name
        if source.suffix == ".jpg":
            number = int(source.stem.split("-")[1])
            day = year_ago if number <= 2 else now - datetime.timedelta(days=number - 2)
            # The copy (photo-6-again) has the date of its original, so the two stay the same file.
            stamp = day.replace(hour=10, minute=number, second=0).strftime("%Y:%m:%d %H:%M:%S").encode()
            target.write_bytes(PLACEHOLDER.sub(stamp, source.read_bytes()))
        elif source.suffix == ".mp4":
            shutil.copyfile(source, target)
        else:
            continue
        files.append(str(target))
    return files


def prepare(device, app, folder):
    simctl("boot", device)
    simctl("bootstatus", device, "-b", limit=300)
    for domain, key, kind, value in (
        # The cats stand still: a page that always moves makes each tap wait, and no two pictures alike.
        ("com.apple.Accessibility", "ReduceMotionEnabled", "-bool", "true"),
        # iOS's own first lesson over the keyboard.
        ("com.apple.keyboard.preferences", "DidShowContinuousPathIntroduction", "-bool", "true"),
    ):
        simctl("spawn", device, "defaults", "write", domain, key, kind, value, check=False)
    simctl("install", device, str(app))
    simctl("privacy", device, "grant", "microphone", APP_ID, check=False)
    simctl("ui", device, "appearance", "light", check=False)
    files = media(folder)
    simctl("addmedia", device, *files)


def exported(result, folder, pictures):
    """Pictures from Xcode's result, for what the walk could not write itself. Only the walk's own, by their names."""
    if not result.exists():
        return 0
    done = subprocess.run(["xcrun", "xcresulttool", "export", "attachments", "--path", str(result), "--output-path", str(folder)],
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=240)
    manifest = pathlib.Path(folder) / "manifest.json"
    if done.returncode or not manifest.exists():
        say(f"xcresulttool gave no attachments: {done.stdout.strip()[-300:]}")
        return 0
    added = 0
    for test in json.loads(manifest.read_text()):
        for one in test.get("attachments", []):
            # "shot-photos-01-photos_0_<UUID>.jpg", or the name without the tail.
            name = re.match(r"(shot-[A-Za-z0-9-]+?)(?:_\d+_[0-9A-Fa-f-]{36})?(?:\.\w+)?$", one.get("suggestedHumanReadableName", ""))
            source = pathlib.Path(folder) / one.get("exportedFileName", "")
            if name and source.is_file() and not (pictures / f"{name.group(1)}.jpg").exists():
                shutil.copyfile(source, pictures / f"{name.group(1)}.jpg")
                added += 1
    return added


def from_log(log, known):
    """Failures only Xcode knows of: a crash, a part stopped at its limit, a tap that failed by itself."""
    if not log.exists():
        return []
    found = []
    for line in log.read_text(errors="replace").splitlines():
        text = None
        match = re.search(r"error: -\[CairnUITests\.ClickThrough (\w+)\] : (.*)", line)
        if match:
            text = f"{match.group(1)}: {match.group(2).strip()}"
            if any(part in text for part in known):
                continue
            text = re.sub(r"^(\w+): failed - ", r"\1: ", text)
        elif re.search(r"exceeded execution time allowance|Restarting after unexpected exit|Test crashed|Testing failed:|xcodebuild: error:", line):
            text = line.strip()
        if text and text not in found:
            found.append(text)
    return [f"XCODE    {text}" for text in found[:60]]


def one_size(out, size, tests, app, limit):
    """The walk on one size. The lines for clicks-faults.txt, and whether all was well."""
    pictures = out / f"clicks-{size}"
    shutil.rmtree(pictures, ignore_errors=True)
    pictures.mkdir()
    result = out / f"clicks-{size}.xcresult"
    shutil.rmtree(result, ignore_errors=True)
    log = out / f"clicks-{size}.log"
    began = time.time()
    device, cut, code = None, False, 1
    lines = []
    name = version = "?"
    try:
        name, version, device = make_device(size)
        say(f"{size}: {name}, {version}")
        with tempfile.TemporaryDirectory() as folder:
            prepare(device, app, folder)
        left = max(120, limit - (time.time() - began))
        env = dict(os.environ)
        # xcodebuild hands these to the walk without "TEST_RUNNER_".
        env["TEST_RUNNER_CLICKS_OUT"] = str(pictures)
        env["TEST_RUNNER_CLICKS_UNTIL"] = str(int(time.time() + left - 60))
        code, cut = run(
            ["xcodebuild", "test-without-building", "-xctestrun", str(tests), "-destination", f"id={device}",
             "-resultBundlePath", str(result), "-parallel-testing-enabled", "NO", "-test-timeouts-enabled", "YES",
             "-default-test-execution-time-allowance", str(AREA_LIMIT), "-maximum-test-execution-time-allowance", str(AREA_LIMIT)],
            log, left, env)
    except (RuntimeError, subprocess.TimeoutExpired, OSError, ValueError) as error:
        lines.append(f"XCODE    {error}")
    finally:
        if device:
            for command in ("shutdown", "delete"):
                try:
                    simctl(command, device, check=False)
                except (subprocess.TimeoutExpired, OSError):
                    pass
    try:
        with tempfile.TemporaryDirectory() as folder:
            exported(result, folder, pictures)
    except (subprocess.TimeoutExpired, OSError, ValueError) as error:
        lines.append(f"NOTE     the pictures in Xcode's result could not be read: {error}")
    written = pictures / "faults.txt"
    own = written.read_text(errors="replace").splitlines() if written.exists() else []
    known = [line.split(" ", 1)[1].strip() for line in own if line.startswith("FAULT")]
    lines = own + from_log(log, known) + lines
    if cut:
        lines.append(f"CUT      stopped after {int(limit / 60)} minutes")
    shots = sorted(pictures.glob("*.jpg"))
    faults = sum(1 for line in lines if line.startswith(("FAULT", "XCODE", "CUT", "NOT RUN")))
    if not any(line.startswith("DONE") for line in lines):
        faults += 1
        lines.append(f"XCODE    no part of the walk ended; see clicks-{size}.log")
    with zipfile.ZipFile(out / f"clicks-{size}.zip", "w", zipfile.ZIP_STORED) as bundle:
        for shot in shots:
            bundle.write(shot, shot.name.removeprefix("shot-"))
        for tree in sorted(pictures.glob("tree-*.txt")):
            bundle.write(tree, tree.name)
    minutes = (time.time() - began) / 60
    head = f"== {size}: {name}, {version}, {len(shots)} pictures, {faults} faults, {minutes:.1f} minutes =="
    return [head, *lines, ""], faults == 0 and code == 0


def main(wanted):
    sizes = [size for size in SIZES if size in wanted]
    if not sizes:
        sys.exit(f"no size in \"{wanted}\": say {' or '.join(SIZES)}")
    out = pathlib.Path(os.environ["CM_BUILD_DIR"])
    began = time.time()
    told = out / "clicks-faults.txt"
    try:
        tests, app = build(out, os.environ["SIM_ID"])
    except (RuntimeError, OSError) as error:
        told.write_text(f"{error}\n")
        say(str(error))
        return 1
    say(f"built in {(time.time() - began) / 60:.1f} minutes")
    try:
        # The simulator of the step before: its memory is needed.
        simctl("shutdown", "all", check=False)
    except subprocess.TimeoutExpired:
        pass
    # The keyboard on the screen, as an owner sees it, not the Mac's.
    subprocess.run(["defaults", "write", "com.apple.iphonesimulator", "ConnectHardwareKeyboard", "-bool", "false"], timeout=30)
    text, good = [], True
    for size in sizes:
        left = TOTAL_LIMIT - (time.time() - began)
        if left < 5 * 60:
            text += [f"== {size}: not run, the time was up ==", ""]
            good = False
        else:
            lines, fine = one_size(out, size, tests, app, min(SIZE_LIMIT, left))
            text += lines
            good = good and fine
        told.write_text("\n".join(text))
    say("\n".join(text))
    return 0 if good else 1


if __name__ == "__main__":
    sys.exit(main(" ".join(sys.argv[1:])))
