"""An executor exits ungracefully after receiving a job. A second executor takes it over."""

import json
import multiprocessing as mp
import os
import time
from concurrent.futures import ThreadPoolExecutor
from fixture import server, ROOT


def crash(client, lane, pipe):
    item = client.claim(lane, "old-worker")[0]
    pipe.send(item)
    pipe.close()
    os._exit(19)


def check():
    external = os.getenv("BENCH_DATABASE_URL") is not None
    with (
        server(external=external) as client,
        ThreadPoolExecutor(max_workers=12) as pool,
    ):
        lane = client.lane(4, 2500)
        client.call("lanes", worker=True, expect=401)
        client.call(f"worker/{lane}/claim", dict(worker="bad", count=1), expect=401)
        copies = list(pool.map(lambda _: client.enqueue(lane, "order-22"), range(48)))
        assert len({j["id"] for j in copies}) == 1
        client.enqueue(lane, "order-22", attempts=4, expect=409)
        jid = copies[0]["id"]
        channel, child = mp.Pipe(False)
        process = mp.Process(target=crash, args=(client, lane, child))
        process.start()
        child.close()
        try:
            assert channel.poll(15), "executor did not receive a task"
            orphan = channel.recv()
            process.join(timeout=15)
            assert process.exitcode == 19
        finally:
            if process.is_alive():
                process.terminate()
                process.join()
            channel.close()
        for _ in range(100):
            fresh = client.claim(lane, "replacement")
            if fresh:
                break
            time.sleep(0.1)
        assert len(fresh) == 1 and fresh[0]["job"]["attempts"] == 2
        client.report(orphan, expect=409)
        assert client.report(fresh[0])["state"] == "DONE"
        audit = [r["action"] for r in client.call(f"jobs/{jid}/history")]
        assert audit == ["ENQUEUED", "CLAIMED", "RETRY", "CLAIMED", "DONE"]

        bad = client.enqueue(lane, "bad")
        client.report(client.claim(lane, "reject")[0], False, True)
        children = list(
            pool.map(lambda _: client.call(f"jobs/{bad['id']}/replay", {}), range(24))
        )
        assert len({j["id"] for j in children}) == 1
        assert client.call(f"jobs/{bad['id']}")["state"] == "DEAD"
        report = {
            "database": "PostgreSQL" if external else "H2",
            "duplicateSubmissions": len(copies),
            "uniqueJobs": 1,
            "crashExitCode": process.exitcode,
            "oldAckStatus": 409,
            "lifecycle": audit,
            "simultaneousReplayRequests": len(children),
            "replayChildren": 1,
        }
        print(json.dumps(report, indent=2))
        if os.getenv("SAVE_EVIDENCE") == "1":
            path = ROOT / "sample" / "failover.json"
            path.parent.mkdir(exist_ok=True)
            path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")


if __name__ == "__main__":
    mp.set_start_method("spawn", force=True)
    check()
