from test_car_determinism import jvm, page, browser_ask  # noqa


def test_dbg(page, jvm):
    there = dict(kv.rsplit("=", 1) for kv in jvm.ask("bits").split())
    here = dict(kv.rsplit("=", 1) for kv in browser_ask(page, ["bits"])[0]["answer"].split())
    for k in there:
        print(("DIFF  " if there[k] != here[k] else "same  ") + k, "jvm", there[k], "browser", here[k])
