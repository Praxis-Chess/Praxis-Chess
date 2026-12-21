#!/usr/bin/env python3
"""check-config.py — keep the Docker and desktop configs in step with the example.

    python docker/check-config.py

The image's config is a hand-kept copy of the settings in
backend/src/main/resources/application.example.yml. A key that exists only in
the Docker copy is usually a typo or a setting that was renamed in the example
and never followed — Spring ignores unknown keys silently, so the container
would quietly run with a default. This catches that.

No dependencies: a small indentation parser is enough for these two files.
Exit 0 clean, 1 on a mismatch.
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DOCKER = os.path.join(ROOT, "docker", "app", "application.yml")
DESKTOP = os.path.join(ROOT, "desktop", "app", "application.yml")
EXAMPLE = os.path.join(ROOT, "backend", "src", "main", "resources", "application.example.yml")

# Keys the Docker config may set although the example does not show them:
# Spring Boot's own switches that the example leaves at their defaults.
DOCKER_ONLY = {
    "management.tracing.enabled",
    "praxis-chess.practice.timezone",
    "praxis-chess.practice",
}

# Keys only the desktop app sets: how it was installed, its window's launch
# token, a local-only address, an orderly stop and log files that roll over.
DESKTOP_ONLY = DOCKER_ONLY | {
    "praxis-chess.install",
    "praxis-chess.desktop",
    "praxis-chess.desktop.token",
    "praxis-chess.desktop.instance",
    "server.address",
    "server.shutdown",
    "spring.lifecycle",
    "spring.lifecycle.timeout-per-shutdown-phase",
    "logging.file",
    "logging.file.name",
    "logging.logback",
    "logging.logback.rollingpolicy",
    "logging.logback.rollingpolicy.max-file-size",
    "logging.logback.rollingpolicy.max-history",
    "logging.logback.rollingpolicy.total-size-cap",
    # "Import a backup file" in Settings: Docker backups are far above the 1 MB default
    "spring.servlet",
    "spring.servlet.multipart",
    "spring.servlet.multipart.max-file-size",
    "spring.servlet.multipart.max-request-size",
}

KEY = re.compile(r"^(\s*)([A-Za-z0-9_\-\"\[\]./]+):(\s|$)")


def keys(path: str) -> set[str]:
    out, stack = set(), []
    with open(path, encoding="utf-8") as f:
        for raw in f:
            line = raw.rstrip("\n")
            stripped = line.lstrip()
            # Commented-out keys in the example still count: they document
            # settings that exist ("# commentary-model: ...").
            if stripped.startswith("#"):
                body = stripped.lstrip("#")
                if not KEY.match(body.lstrip()) or " " in body.lstrip().split(":")[0]:
                    continue
                indent = len(line) - len(stripped) + (len(body) - len(body.lstrip()) - 1)
                line = " " * max(indent, 0) + body.lstrip()
            m = KEY.match(line)
            if not m or stripped.startswith("-"):
                continue
            indent, name = len(m.group(1)), m.group(2)
            while stack and stack[-1][0] >= indent:
                stack.pop()
            stack.append((indent, name))
            out.add(".".join(n for _, n in stack))
    return out


def main() -> int:
    example = keys(EXAMPLE)
    failed = 0
    for name, path, allowed in (("docker/app/application.yml", DOCKER, DOCKER_ONLY),
                                ("desktop/app/application.yml", DESKTOP, DESKTOP_ONLY)):
        found = keys(path)
        missing = sorted(k for k in found - example if k not in allowed)
        if missing:
            print(f"{name} has keys the example does not:")
            for k in missing:
                print("  -", k)
            print("Rename them to match the example, or list them as allowed with a reason.")
            failed = 1
        else:
            print(f"ok: {len(found)} keys in {name}, all known to the example")
    return failed


if __name__ == "__main__":
    sys.exit(main())
