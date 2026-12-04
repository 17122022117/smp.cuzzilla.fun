"""Runs last: every message smp-polish sent during the whole QoL suite passes the brand checker."""

HARNESS_PROBES = {"no-such-key"}  # test_harness sends this on purpose to prove missing keys are caught


def test_every_message_in_the_suite_is_branded(qol):
    msgs = [m for m in qol.con.logs("SMPMSG") if m.get("key") not in HARNESS_PROBES]
    assert msgs, "no messages were sent at all: the brand check would prove nothing"
    qol.brand.assert_ok(msgs)
