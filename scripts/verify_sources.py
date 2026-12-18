"""Check the complete generated Android source tree for build and rollback."""
from hashlib import sha256
from pathlib import Path
import sys


def verify_sources(root: Path, expected: str):
    digest = sha256()
    files = (p for p in root.rglob("*") if p.is_file())
    for path in sorted(files, key=lambda p: p.as_posix()):
        name = path.relative_to(root).as_posix()
        checksum = sha256(path.read_bytes()).hexdigest()
        digest.update(f"{checksum}  ./{name}\n".encode("utf-8"))
    actual = digest.hexdigest()
    print(f"{root} SHA-256 {actual}")
    if actual != expected:
        raise SystemExit(f"Generated Android sources differ from baseline {expected}")


if __name__ == "__main__":
    verify_sources(Path(sys.argv[1]), sys.argv[2])
