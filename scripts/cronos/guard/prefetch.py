"""Fill firebreak's cache ahead of time and check it. Touches no device.

Run by `05_stock_fireos.sh prefetch` and again by `install`. firebreak pins the SHA-256
of what it downloads; on top of that, the /system it unpacks must hash to the one read
off this Echo Show before LineageOS.
"""

import gzip
import hashlib
import sys

from firebreak.cache import CACHE, fetch, unpack
from firebreak.devices import TARGETS
from firebreak.devices.cronos import CRONOS, SOURCE
from firebreak.run.fireos.system import system_image
from firebreak.ui import ARGUMENTS

ARGUMENTS.target = TARGETS[CRONOS]["fireos6"]
ARGUMENTS.verbose = False
package = ARGUMENTS.target.installs.package

unpack(download=SOURCE)
print(f"[OK] {fetch(download=package).name}: SHA-256 {package.sha256}")
slices, _, _ = system_image(package=package)
hasher = hashlib.sha256()
for part in slices:
    with gzip.open(part) as file:
        while chunk := file.read(1 << 22):
            hasher.update(chunk)
if hasher.hexdigest() != sys.argv[1]:
    sys.exit(f"[NG] /system in {CACHE} hashes to {hasher.hexdigest()}")
print("[OK] Fire OS の system は、旧バックアップの system.img と同じ内容")
