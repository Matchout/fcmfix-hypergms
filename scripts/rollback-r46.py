"""Recreate only audited r46/r47 source steps, never historical signing jobs."""
from hashlib import sha256
from pathlib import Path
import os
import subprocess
import textwrap

UPSTREAM = "e5ba88a668b4b4999bbbd39eefd9236749ed2370"
RECIPES = {
    "adcca9be5e5cb57574d457a32d772fa6180ca8e3": (
        "r46", "Check protected r35 files",
        "3d1b1e62285c9f8e3f9365667d850b6cd64070a4373ee181983eeaf5ff2b3ca5",
        "ed3393ee01f1ae8e9132cd8d1631a02a300a30d4bcce6dfed20253a79421436c"),
    "e21bd75881bd6956c2676a3a79bd4e7afe7cecba": (
        "r47", "Check protected performance build files",
        "41e12c8c00d54ad45e971bfaca2ff3c8c0761ee1e06e78e1c60f1e9dad0e2a86",
        "598a5c923886ee75ccaa922218fd7d4d4671d0b48629222ce7a57ed801879df0"),
}


def restore():
    baseline = os.environ["BASELINE_REF"]
    label, check, workflow_sha, source_sha = RECIPES[baseline]
    raw = Path("baseline/.github/workflows/main.yml").read_bytes()
    if sha256(raw).hexdigest() != workflow_sha or os.environ["UPSTREAM_SHA"] != UPSTREAM:
        raise SystemExit("Unexpected rollback recipe or upstream")
    steps = raw.decode().split("\n      - name: ")
    for name in ("Inject HyperGmsEntry source",
                 "Patch version, rewrite layouts, inject status card, patch upstream",
                 "Register entry and patch xposed metadata",
                 check):
        step, = [s for s in steps if s.startswith(name + "\n")]
        lines = step.split("        run: |\n", 1)[1].splitlines()
        while lines and not lines[-1].startswith("          "):
            lines.pop()
        script = textwrap.dedent("\n".join(lines)) + "\n"
        if "${{" in script:
            raise SystemExit("Unexpected action expression")
        cwd = "src" if "working-directory: src" in step else "."
        subprocess.run(["bash", "-e"], input=script, text=True, cwd=cwd, check=True)
    root = Path("src/app/src")
    digest = sha256()
    for p in sorted((p for p in root.rglob("*") if p.is_file()), key=lambda x: x.as_posix()):
        digest.update(f"{sha256(p.read_bytes()).hexdigest()}  ./{p.relative_to(root)}\n".encode())
    if digest.hexdigest() != source_sha:
        raise SystemExit("Generated Android sources differ from baseline")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as out:
        print(f"Rollback {label} · {baseline} · app/src SHA-256 {source_sha}", file=out)


if __name__ == "__main__":
    restore()
