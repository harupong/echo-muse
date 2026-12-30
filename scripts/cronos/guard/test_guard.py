"""Check that firebreak's own fastboot writes stop at guard/fastboot. Needs no device.

Run by `05_stock_fireos.sh guard-test`, with guard/ first in PATH and
FASTBOOT_GUARD_REAL pointing at a stub that plays a locked or an unlocked cronos.
"""

import os
import pathlib
import shutil
import sys

from firebreak.devices import BOOTROM_UNLOCKS, KAMAKIRI_UNLOCKS, TARGETS
from firebreak.devices.cronos import CRONOS
from firebreak.reach import host
from firebreak.run import unlock
from firebreak.ui import ARGUMENTS, FatalError

guard = pathlib.Path(sys.argv[1]).resolve()
log = pathlib.Path(os.environ["FASTBOOT_GUARD_LOG"])
reached = pathlib.Path(os.environ["STUB_LOG"])
work = pathlib.Path(sys.argv[2])


def check(what: str, good: bool) -> None:
    print(("[OK] " if good else "[NG] ") + what)
    if not good:
        sys.exit(1)


def denied() -> list[str]:
    return log.read_text().splitlines() if log.exists() else []


def stops(stage) -> str:
    try:
        stage()
    except FatalError as error:
        return error.message
    return ""


found = shutil.which("fastboot")
check(f"firebreak resolves fastboot to the guard ({found})",
      found is not None and pathlib.Path(found).resolve() == guard)
check("cronos has no bootrom route that could write without fastboot",
      CRONOS not in BOOTROM_UNLOCKS and CRONOS not in KAMAKIRI_UNLOCKS)

ARGUMENTS.target = TARGETS[CRONOS]["fireos6"]
ARGUMENTS.verbose = False
unlock.time.sleep = lambda _: None
unlock.fastbrick_payload = lambda **_: (work, "bin/fastbrick.img", "test")
unlock.unpack = lambda **_: work

os.environ["STUB_UNLOCKED"] = "false"
check("reads still work through the guard", host.getvar(name="unlock_status") == "false")
said = stops(unlock.stage_fastbrick)
flashes = [line for line in denied() if " flash brick " in line]
check(f"locked fastboot: stage_fastbrick stopped, {len(flashes)} flashes refused",
      "did not start" in said and len(flashes) == 10)

os.environ["STUB_UNLOCKED"] = "true"
stops(unlock.stage_amonet_recovery)
check("unlocked fastboot: no recovery flash got through",
      not reached.exists() or "flash" not in reached.read_text())
calls = {line.split()[0] for line in reached.read_text().splitlines()}
check(f"only reads reached the real fastboot: {sorted(calls)}",
      calls <= {"--help", "--version", "devices", "getvar"})
