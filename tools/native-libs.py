#!/usr/bin/env python3
"""Stage native AAR libraries in APK layout, rejecting conflicting duplicates."""
import os
import shutil
import sys

destination = sys.argv[1]
for source in sys.argv[2:]:
    for root, _, files in os.walk(source):
        for name in files:
            if not name.endswith('.so'):
                continue
            relative = os.path.relpath(os.path.join(root, name), source)
            target = os.path.join(destination, 'lib', relative)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            if os.path.exists(target):
                with open(target, 'rb') as old, open(os.path.join(root, name), 'rb') as new:
                    if old.read() != new.read():
                        raise SystemExit('Conflicting native library: ' + relative)
            else:
                shutil.copyfile(os.path.join(root, name), target)
