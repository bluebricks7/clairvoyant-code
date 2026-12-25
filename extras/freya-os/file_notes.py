#!/usr/bin/env python3
"""Moves notes from the glasses tray into the Hermes inbox (~/work/inbox), as the hermes user.

The tray is written by another user, so nothing in it is trusted: links are never followed,
every field is checked, and photos are decoded and re-saved small, without location data.
"""
import json, os, re, stat, sys
from io import BytesIO
from pathlib import Path

ID = re.compile(r"\d{4}-\d{2}-\d{2}-glasses-\d{6}-[0-9a-f]{4}")
AREAS = {"day", "career", "voice", "ventures", "agents", "home", "life"}
MAX_PHOTO = 150_000


def read(path, limit):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as f:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_size > limit:
            raise ValueError("not a normal file, or too big")
        return f.read(limit + 1)


def shrink(data):
    from PIL import Image, ImageOps
    Image.MAX_IMAGE_PIXELS = 50_000_000
    img = ImageOps.exif_transpose(Image.open(BytesIO(data), formats=("JPEG", "PNG", "WEBP"))).convert("RGB")
    for edge, quality in ((1280, 78), (1100, 70), (900, 65), (700, 60), (500, 50)):
        small = img.copy()
        small.thumbnail((edge, edge))
        out = BytesIO()
        small.save(out, "JPEG", quality=quality, optimize=True)
        if out.tell() <= MAX_PHOTO:
            return out.getvalue()
    raise ValueError("photo could not be made small enough")


def line(value, limit):
    return re.sub(r"\s+", " ", re.sub(r"[\x00-\x1f\x7f\u2028\u2029]", " ", str(value))).strip()[:limit]


def put(path, data):
    tmp = path.with_name("." + path.name + ".tmp")
    tmp.write_bytes(data)
    tmp.replace(path)


def file_note(note_path, inbox):
    note = json.loads(read(note_path, 50_000))
    nid = note.get("id", "")
    if not ID.fullmatch(nid) or note_path.name != nid + ".json":
        raise ValueError("bad id")
    title, body = line(note.get("title", ""), 160), line(note.get("body", ""), 4000)
    if not title or not body:
        raise ValueError("empty note")
    fields = [("id", nid), ("action", "add-note"), ("from", "glasses"), ("asked-by-freya", "yes"), ("title", title),
              ("area", note.get("area") if note.get("area") in AREAS else "life"), ("date", nid[:10])]
    photo = note.get("photo")
    source = None
    if photo:
        if not re.fullmatch(re.escape(nid) + r"\.(jpg|png|webp|gif|heic)", str(photo)):
            raise ValueError("bad photo name")
        source = note_path.with_name(photo)
        try:
            put(inbox / f"{nid}.jpg", shrink(read(source, 26_000_000)))
            fields.append(("photo", f"{nid}.jpg"))
        except Exception as err:  # keep the words even if the picture is unusable
            print(f"{nid}: photo skipped ({err})")
            body += " (The photo could not be kept.)"
    fields.append(("body", body))
    put(inbox / f"{nid}.md", ("\n".join(f"{k}: {v}" for k, v in fields) + "\n").encode())
    note_path.unlink()
    if source:
        source.unlink(missing_ok=True)
    print(f"{nid}: filed")


def main(tray, work):
    inbox = work / "inbox"
    inbox.mkdir(parents=True, exist_ok=True)
    for path in sorted(tray.glob("*-glasses-*.json")):
        try:
            file_note(path, inbox)
        except Exception as err:
            print(f"{path.name}: rejected ({err})", file=sys.stderr)
            path.rename(path.with_suffix(".rejected"))
    applied = work / "os" / "inbox-applied.md"
    if applied.is_file():
        done = set(ID.findall(applied.read_text(errors="replace")))
        for path in list(inbox.glob("*-glasses-*.md")) + list(inbox.glob("*-glasses-*.jpg")):
            if path.stem in done:
                path.unlink(missing_ok=True)


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
