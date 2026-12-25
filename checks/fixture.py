"""Start an isolated RelayQueue JVM and use its public API only."""

import json
import os
import secrets
import socket
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target" / "relayqueue.jar"
http = build_opener(ProxyHandler({}))


class Client:
    def __init__(self, base, operator, worker):
        self.base = base
        self.operator = operator
        self.worker = worker

    def call(self, path, data=None, method=None, worker=False, expect=200):
        request = Request(
            self.base + "/api/" + path,
            data=json.dumps(data).encode() if data is not None else None,
            method=method,
            headers={
                "Content-Type": "application/json",
                "X-API-Key": self.worker if worker else self.operator,
            },
        )
        try:
            with http.open(request, timeout=15) as r:
                assert r.status == expect
                return json.load(r)
        except HTTPError as error:
            if error.code != expect:
                raise AssertionError((path, error.code, error.read()[:300])) from error
            return None

    def lane(self, capacity, lease=5000):
        lane = "test-" + secrets.token_hex(5)
        self.call(
            "lanes/" + lane,
            dict(capacity=capacity, paused=False, leaseMs=lease, expectedRevision=0),
            "PUT",
        )
        return lane

    def enqueue(self, lane, key, attempts=3, expect=200):
        work = dict(
            handler="test.deliver",
            payload={"id": key},
            priority=1,
            maxAttempts=attempts,
            backoffMs=200,
        )
        return self.call(
            f"lanes/{lane}/jobs", dict(key=key, work=work, delayMs=0), expect=expect
        )

    def claim(self, lane, worker, count=1):
        return self.call(
            f"worker/{lane}/claim", dict(worker=worker, count=count), worker=True
        )

    def report(self, dispatch, success=True, permanent=False, expect=200):
        job = dispatch["job"]
        proof = dict(worker=job["owner"], leaseId=dispatch["leaseId"])
        return self.call(
            "worker/jobs/" + job["id"] + "/settle",
            dict(
                proof=proof,
                success=success,
                permanent=permanent,
                detail="ack" if success else "test failure",
            ),
            worker=True,
            expect=expect,
        )


@contextmanager
def server(*, demo=False, external=False):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    client = Client(
        f"http://127.0.0.1:{port}", secrets.token_hex(24), secrets.token_hex(24)
    )
    url = "jdbc:h2:mem:relay;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=12000"
    env = dict(
        os.environ,
        PORT=str(port),
        BIND_ADDRESS="127.0.0.1",
        API_KEY=client.operator,
        WORKER_KEY=client.worker,
        DATABASE_URL=url,
        DB_USER="sa",
        DB_PASSWORD="",
        TICK_MS="250",
        DEMO_WORKER=str(demo).lower(),
    )
    if external:
        url = os.environ["BENCH_DATABASE_URL"]
        assert url.split("?")[0].endswith("/relay")
        env.update(
            DATABASE_URL=url,
            DB_USER=os.environ["DB_USER"],
            DB_PASSWORD=os.environ["DB_PASSWORD"],
        )
    with tempfile.TemporaryDirectory() as tmp, open(Path(tmp) / "app.log", "wb") as log:
        proc = subprocess.Popen(
            ["java", "-Xmx384m", "-jar", str(JAR)],
            cwd=tmp,
            env=env,
            stdout=log,
            stderr=log,
        )
        try:
            for _ in range(120):
                if proc.poll() is not None:
                    break
                try:
                    client.call("lanes")
                except OSError:
                    time.sleep(0.5)
                    continue
                yield client
                return
            raise RuntimeError(
                (Path(tmp) / "app.log").read_text(errors="replace")[-2700:]
            )
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=15)
