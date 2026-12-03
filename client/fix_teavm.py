#!/usr/bin/env python3
"""Fix a TeaVM crash in webcraft builds: "Field index must be >= 0" in ClassIntrinsic.generateGetDeclaredAnnotations.

The getDeclaredAnnotationsImpl intrinsic reads the Class struct's "annotations" field, which TeaVM only creates
when Class.getDeclaredAnnotations is marked used. In our build the call is emitted without that being the case.
  1. ClassMetadataRequirements also honours getDeclaredAnnotationsImpl.
  2. ClassIntrinsic: if the field still doesn't exist, return an empty Annotation[] instead of crashing
     (same result webcraft's minimal-metadata mode gives anyway).
  3. General version of (1): derive hasGetFields/hasGetMethods/hasGetAnnotations/hasGetInterfaces/hasNewInstance
     from reachable Class.*Impl natives (fixes the same crash in WasmGCReflectionIntrinsics.initReflectionMethods).
Idempotent. Usage: fix_teavm.py <webcraft-build>/build/teavm/source
"""
import sys
from pathlib import Path

FIXES = [
    ("core/src/main/java/org/teavm/model/analysis/ClassMetadataRequirements.java",
     "// smp fix: the getDeclaredAnnotationsImpl intrinsic",
     '''        var getAnnotations = dependencyInfo.getMethod(new MethodReference(Class.class, "getDeclaredAnnotations",
                Annotation[].class));
        if (getAnnotations != null && getAnnotations.isUsed()) {''',
     '''        var getAnnotations = dependencyInfo.getMethod(new MethodReference(Class.class, "getDeclaredAnnotations",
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
        if (getAnnotations != null && getAnnotations.isUsed()) {'''),
    ("core/src/main/java/org/teavm/backend/wasm/intrinsics/gc/ClassIntrinsic.java",
     "// smp fix: no class annotations field",
     '''        var util = new WasmGCGenerationUtil(context.classInfoProvider());
        return util.allocateArray(ValueType.parse(Annotation.class), a -> {
            var block = new WasmBlock(false);''',
     '''        var util = new WasmGCGenerationUtil(context.classInfoProvider());
        if (context.classInfoProvider().getClassAnnotationsOffset() < 0) {
            // smp fix: no class annotations field was generated -> behave as "no annotations"
            return util.allocateArray(ValueType.parse(Annotation.class), a -> new WasmArrayNewFixed(a));
        }
        return util.allocateArray(ValueType.parse(Annotation.class), a -> {
            var block = new WasmBlock(false);'''),
    ("core/src/main/java/org/teavm/model/analysis/ClassMetadataRequirements.java",
     "// smp fix: reflection natives",
     '''                requirements.computeIfAbsent(decodeType(className), k -> new ClassInfo()).classInit = true;
            }
        }
    }''',
     '''                requirements.computeIfAbsent(decodeType(className), k -> new ClassInfo()).classInit = true;
            }
        }

        // smp fix: reflection natives. webcraft's patched TClass reaches its *Impl natives through more paths than
        // the public methods checked above (e.g. getDeclaredConstructors -> getDeclaredMethodsImpl), and those
        // natives read Class struct fields that only exist when the matching flag is set. Derive flags from them.
        for (var ref : dependencyInfo.getReachableMethods()) {
            if (!ref.getClassName().equals("java.lang.Class")) {
                continue;
            }
            var dep = dependencyInfo.getMethod(ref);
            if (dep == null || !dep.isUsed()) {
                continue;
            }
            switch (ref.getName()) {
                case "getDeclaredFieldsImpl":
                    hasGetFields = true;
                    break;
                case "getDeclaredMethodsImpl":
                    hasGetMethods = true;
                    break;
                case "getDeclaredAnnotationsImpl":
                    hasGetAnnotations = true;
                    break;
                case "getInterfacesImpl":
                    hasGetInterfaces = true;
                    break;
                case "newInstanceImpl":
                    hasNewInstance = true;
                    break;
                default:
                    break;
            }
        }
    }'''),
]

root = Path(sys.argv[1])
for rel, mark, old, new in FIXES:
    f = root / rel
    s = f.read_text()
    if mark in s:
        print("already applied:", rel)
    elif s.count(old) == 1:
        f.write_text(s.replace(old, new))
        print("applied:", rel)
    else:
        sys.exit("anchor not found in %s; TeaVM source changed, re-check the fix" % rel)
