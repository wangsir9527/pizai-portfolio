"""Reproduce B resource evidence; reads APKs locally and never uses a device."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import zipfile

from PIL import Image


ROOT = Path(__file__).resolve().parents[2]
ART = Path(__file__).resolve().parent
RUNTIME = ROOT / "app/src/main/res/drawable-nodpi"
BASE = "e89504c709d7dc367baac20f10adb3fd92fcbcef"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def inspect(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    image = Image.open(io.BytesIO(data)).convert("RGBA")
    alpha = image.getchannel("A")
    return dict(size=list(image.size), png_depth=data[24], png_type=data[25],
                rgba_sha256=sha(image.tobytes()), bounds=list(alpha.getbbox()),
                alpha_extrema=list(alpha.getextrema()),
                corner_alpha=[alpha.getpixel(p) for p in [(0, 0), (image.width - 1, 0),
                              (0, image.height - 1), (image.width - 1, image.height - 1)]])


def apk_pngs(path):
    with zipfile.ZipFile(path) as archive:
        return {Path(n).name: archive.read(n) for n in archive.namelist()
                if n.startswith("res/drawable") and Path(n).name.startswith("pet_")
                and n.endswith(".png")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--edge", required=True, type=Path)
    args = parser.parse_args()
    candidate, edge = apk_pngs(args.apk), apk_pngs(args.edge)
    old_paths = subprocess.check_output(["git", "ls-tree", "-r", "--name-only", BASE,
                                        "app/src/main/res/drawable-nodpi"], cwd=ROOT).decode().splitlines()
    old_paths = {Path(p).name: p for p in old_paths if Path(p).name.startswith("pet_") and p.endswith(".png")}
    new = {p.name for p in (ART / "frames").glob("*.png")}
    runtime = {p.name for p in RUNTIME.glob("pet_*.png")}
    expected_new = {f"pet_ambient_{n}.png" for n in ["idle_closed", "idle_tail", "stand_left", "stand_right"]}
    expected_new |= {f"pet_ambient_walk_{d}_0{i}.png" for d in ["left", "right"] for i in range(1, 5)}
    assert new == expected_new and len(old_paths) == 60
    assert runtime == candidate.keys() == old_paths.keys() | new
    assert edge.keys() == old_paths.keys()
    print("B resource validation; pixel hash = SHA256 row-major unpremultiplied RGBA8 decoded pixels")
    print(f"baseline={BASE} old=60 (55 square incl. dock/effect; 5 bubble 512x256) new=12 total=72")
    print(f"candidate_apk_sha256={sha(args.apk.read_bytes())}")
    print(f"edge_apk_sha256={sha(args.edge.read_bytes())}")
    byte_changes = 0
    for name in sorted(runtime):
        data = (RUNTIME / name).read_bytes()
        info = inspect(data)
        assert info["png_depth"] == 8 and info["png_type"] == 6, name
        assert info["size"] == [512, 256 if name.startswith("pet_bubble_") else 512], name
        assert info["corner_alpha"] == [0, 0, 0, 0] and info["alpha_extrema"] == [0, 255], name
        role = next(k for k in ["ambient", "action", "base", "bubble", "dock", "effect", "emotion"]
                    if name.startswith(f"pet_{k}_"))
        l, t, r, b = info["bounds"]
        if role in ["ambient", "action", "base", "emotion"]:
            assert l >= 52 and t >= 8 and r <= 461 and b <= 482, name
            if name != "pet_action_jump_03.png":
                assert min(l, t, 512 - r, 512 - b) >= 28, name
        if role == "effect":
            assert min(l, t, 512 - r, 512 - b) >= 28, name
        if role == "bubble":
            assert min(l, t, 512 - r, 256 - b) >= 20, name
        info.update(name=name, role=role, runtime_sha256=sha(data),
                    apk_sha256=sha(candidate[name]), apk_rgba_sha256=inspect(candidate[name])["rgba_sha256"])
        assert info["rgba_sha256"] == info["apk_rgba_sha256"], name
        byte_changes += data != candidate[name]
        if name in new:
            source = (ART / "frames" / name).read_bytes()
            master = (ART / "masters" / name.removeprefix("pet_ambient_")).read_bytes()
            info.update(source_sha256=sha(source), source_rgba_sha256=inspect(source)["rgba_sha256"],
                        master_sha256=sha(master), master_size=inspect(master)["size"])
            assert source == data and info["source_rgba_sha256"] == info["rgba_sha256"] and 478 <= b <= 482, name
        else:
            baseline = subprocess.check_output(["git", "show", f"{BASE}:{old_paths[name]}"], cwd=ROOT)
            info.update(baseline_sha256=sha(baseline), baseline_rgba_sha256=inspect(baseline)["rgba_sha256"],
                        edge_sha256=sha(edge[name]),
                        edge_rgba_sha256=inspect(edge[name])["rgba_sha256"])
            assert baseline == data and info["rgba_sha256"] == info["edge_rgba_sha256"], name
        print(json.dumps(info, ensure_ascii=False, sort_keys=True))
    catalog = (ROOT / "app/src/main/java/com/jev/probe/pet/overlay/PetAmbientCatalog.kt").read_text()
    aliases = dict(re.findall(r"val (\w+) = R.drawable.(\w+)", catalog))
    expected_frames = {
        "STAND": ["pet_emotion_idle"],
        "TURN_LEFT": ["pet_emotion_idle", "pet_ambient_stand_left"],
        "TURN_RIGHT": ["pet_emotion_idle", "pet_ambient_stand_right"],
        "WALK_LEFT": [f"pet_ambient_walk_left_0{i}" for i in range(1, 5)],
        "WALK_RIGHT": [f"pet_ambient_walk_right_0{i}" for i in range(1, 5)],
        "BLINK": ["pet_emotion_idle", "pet_ambient_idle_closed", "pet_emotion_idle"],
        "TAIL": ["pet_emotion_idle", "pet_ambient_idle_tail", "pet_emotion_idle"],
    }
    for side in ["left", "right"]:
        assert len({sha((RUNTIME / f"pet_ambient_walk_{side}_0{i}.png").read_bytes())
                    for i in range(1, 5)}) == 4, side
    for pose, loop, durations in [("STAND", False, [2500]), ("TURN_LEFT", False, [120, 120]),
                                 ("TURN_RIGHT", False, [120, 120]), ("WALK_LEFT", True, [150] * 4),
                                 ("WALK_RIGHT", True, [150] * 4), ("BLINK", False, [120] * 3),
                                 ("TAIL", False, [120, 240, 120])]:
        match = re.search(rf"AmbientPose\.{pose} -> spec\((true|false),(.*?)(?=\n        AmbientPose|\n    }})", catalog, re.S)
        assert match and (match[1] == "true") == loop, pose
        frames = [(aliases.get(name, name), duration) for name, duration in
                  re.findall(r"(?:R.drawable.)?(\w+) to (\d+)L", match[2])]
        assert [int(t) for _, t in frames] == durations, pose
        assert [name for name, _ in frames] == expected_frames[pose], pose
        assert all(f"{name}.png" in runtime for name, _ in frames), pose
        print(f"catalog {pose} loop={loop} frames={frames} duration_ms={sum(durations)}")
    print(f"PASS 72/72 source/runtime/APK pixels; old60 unchanged vs git baseline and edge pixels; apk_byte_changes={byte_changes}")
    print("Envelope uses exclusive right/bottom; dock uses grip anchor/full canvas, bubble uses 20px margin; old jump03 top8 intentional.")
    print("Device rendering/permissions/OEM behavior not verified by this resource inspection.")


if __name__ == "__main__":
    main()
