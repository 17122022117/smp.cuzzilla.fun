#!/usr/bin/env python3
"""Fix a TeaVM crash in webcraft builds: "Field index must be >= 0" in ClassIntrinsic.generateGetDeclaredAnnotations.

The getDeclaredAnnotationsImpl intrinsic reads the Class struct's "annotations" field, but that field is only
created when Class.getDeclaredAnnotations is marked used. If only the Impl is reachable, codegen crashes.
This makes the requirement check also honour getDeclaredAnnotationsImpl. Idempotent.

Usage: fix_teavm.py <webcraft-build>/build/teavm/source
"""
import sys
from pathlib import Path

MARK = "// smp fix: the getDeclaredAnnotationsImpl intrinsic"
OLD = '''        var getAnnotations = dependencyInfo.getMethod(new MethodReference(Class.class, "getDeclaredAnnotations",
                Annotation[].class));
        if (getAnnotations != null && getAnnotations.isUsed()) {'''
NEW = '''        var getAnnotations = dependencyInfo.getMethod(new MethodReference(Class.class, "getDeclaredAnnotations",
                Annotation[].class));
        // smp fix: the getDeclaredAnnotationsImpl intrinsic reads the class "annotations" field, so the field
        // must exist whenever the Impl is reachable, even if getDeclaredAnnotations itself is not marked used.
        if (getAnnotations == null || !getAnnotations.isUsed()) {
            var impl = dependencyInfo.getMethod(new MethodReference(Class.class, "getDeclaredAnnotationsImpl",
                    Annotation[].class));
            if (impl != null && impl.isUsed()) {
                getAnnotations = impl;
            }
        }
        if (getAnnotations != null && getAnnotations.isUsed()) {'''

f = Path(sys.argv[1]) / "core/src/main/java/org/teavm/model/analysis/ClassMetadataRequirements.java"
s = f.read_text()
if MARK in s:
    print("already applied")
elif s.count(OLD) == 1:
    f.write_text(s.replace(OLD, NEW))
    print("applied")
else:
    sys.exit("anchor not found; TeaVM source changed, re-check the fix")
