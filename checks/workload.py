"""Four OS processes consume jobs through HTTP. No direct access to queue tables."""

import json
import multiprocessing as mp
import os
import time
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor
from fixture import ROOT, server

TOTAL = 240


def worker(client, lane, index):
    count = 0
    idle = time.monotonic()
    while time.monotonic() - idle < 1.3:
        batch = client.claim(lane, "worker-" + str(index), 4)
        if not batch:
            time.sleep(0.09)
            continue
        for d in batch:
            number = int(d["job"]["key"].split("-")[1])
            permanent = number % 23 == 0
            transient = number % 7 == 0 and d["job"]["attempts"] == 1
            client.report(
                d, success=not permanent and not transient, permanent=permanent
            )
            count += 1
        idle = time.monotonic()
    return os.getpid(), count


def check():
    with server(external=True) as client:
        lane = client.lane(12, 20000)
        start = time.monotonic()
        with ThreadPoolExecutor(max_workers=10) as pool:
            submitted = list(
                pool.map(lambda i: client.enqueue(lane, f"job-{i}"), range(TOTAL))
            )
        assert len({j["id"] for j in submitted}) == TOTAL
        with ProcessPoolExecutor(
            max_workers=4, mp_context=mp.get_context("spawn")
        ) as pool:
            handles = [pool.submit(worker, client, lane, i) for i in range(4)]
            counts = [h.result(timeout=120) for h in handles]
        elapsed = time.monotonic() - start
        assert len(set(p for p, _ in counts)) == 4 and min(n for _, n in counts) > 0
        jobs = client.call(f"lanes/{lane}/jobs?limit=300")
        assert len(jobs) == TOTAL
        for j in jobs:
            i = int(j["key"].split("-")[1])
            expected = "DEAD" if i % 23 == 0 else "DONE"
            assert j["state"] == expected and "leaseId" not in j
            assert j["attempts"] == (2 if i % 7 == 0 and i % 23 != 0 else 1)
        report = {
            "database": "PostgreSQL",
            "jobs": TOTAL,
            "workerProcesses": 4,
            "laneCapacity": 12,
            "attemptsByWorker": [n for _, n in counts],
            "retries": sum(j["attempts"] - 1 for j in jobs),
            "done": sum(j["state"] == "DONE" for j in jobs),
            "dead": sum(j["state"] == "DEAD" for j in jobs),
            "elapsedSecondsIncludingSetupAndIdle": round(elapsed, 2),
        }
        assert sum(report["attemptsByWorker"]) == TOTAL + report["retries"]
        print(json.dumps(report, indent=2))
        if os.getenv("SAVE_EVIDENCE") == "1":
            path = ROOT / "sample" / "workload.json"
            path.parent.mkdir(exist_ok=True)
            path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")


if __name__ == "__main__":
    check()
