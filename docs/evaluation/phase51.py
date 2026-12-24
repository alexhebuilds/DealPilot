"""Run offline regression and smoke-test the packaged business service on Windows."""
import hashlib
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
import urllib.request
from contextlib import ExitStack

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "hm-dianping"
REDIS = ROOT / ".runtime/redis-server-5.0.14.1-windows-amd64.exe"
HOST = "127.0.0.1"


def port():
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        return sock.getsockname()[1]


def stop(process):
    process.terminate()
    process.wait(timeout=15)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--redis7", action="store_true", help="Run HTTP checkout on isolated WSL Redis 7")
    parser.add_argument("--dual", action="store_true", help="Run two HTTP services against the same isolated Redis 7")
    parser.add_argument("--cache", action="store_true", help="Include three paired shop-cache read rounds")
    parser.add_argument("--recovery", action="store_true", help="Crash an isolated order worker and AOF Redis")
    options = parser.parse_args()
    if options.recovery and (options.redis7 or options.dual or options.cache):
        parser.error("--recovery is a standalone Redis 5 AOF experiment")
    if options.dual and not options.redis7:
        parser.error("--dual requires --redis7")
    redis7 = options.redis7
    with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
        def start(args, listener, env=None):
            process = subprocess.Popen(args, cwd=tmp, env=env, stdout=subprocess.DEVNULL)
            stack.callback(stop, process)
            for _ in range(300):
                if process.poll() is not None:
                    raise RuntimeError(f"{args[0]} exited ({process.returncode})")
                try:
                    with socket.create_connection((HOST, listener), timeout=1):
                        return process
                except OSError:
                    time.sleep(.1)
            raise TimeoutError(args[0])

        db = port()
        mysql = ["mysqld", "--no-defaults", f"--datadir={tmp}/data"]
        subprocess.run(mysql + ["--initialize-insecure"], cwd=tmp, check=True)
        start(mysql + ["--no-monitor", "--mysqlx=OFF", "--bind-address=127.0.0.1", f"--port={db}"], db)
        tests = subprocess.run([shutil.which("mvn.cmd"), "-o", "-llr", "-q", "test",
                        "-Dtest=*IntegrationTest,ShopCacheBenchmarkTest" if options.cache else "-Dtest=*IntegrationTest",
                        f"-Dphase1.mysqlPort={db}", f"-Dredis.exe={REDIS}"],
                       cwd=APP, stdout=subprocess.PIPE)
        if tests.returncode:
            for line in tests.stdout.decode(errors="replace").splitlines():
                if line.startswith("[ERROR]") and "password" not in line.lower():
                    print(line[:240])
            tests.check_returncode()
        print("Integration tests passed", flush=True)
        ddl = (ROOT / "hmdp.sql").read_text(encoding="utf-8")
        tables = re.findall(r"CREATE TABLE `\w+`.*?\) ENGINE[^;]*;", ddl, re.S)
        migrations = APP / "src/main/resources/db"
        script = "\n".join(["CREATE DATABASE smoke;", "USE smoke;", *tables,
                            *(migrations.joinpath(f"phase{i}.sql").read_text(encoding="utf-8")
                              for i in (1, 2, 3, 4))])
        subprocess.run(["mysql", "--no-defaults", "-h", HOST, "-P", str(db), "-u", "root",
                        "--default-character-set=utf8mb4"], input=script.encode(), check=True)
        redis = port()
        secret = secrets.token_hex(24)
        config = Path(tmp) / "redis.conf"
        if redis7:
            from phase51_http import start_redis, checkout
            shutdown_redis = start_redis(stack, redis, secret)
        else:
            config.write_text(f"bind {HOST}\nport {redis}\nrequirepass {secret}\n", encoding="ascii")
            if options.recovery:
                with config.open("a",encoding="ascii") as f:
                    f.write('appendonly yes\nappendfsync always\nrename-command EXPIRE ""\n')
            server=start([REDIS, config], redis)
        with socket.create_connection((HOST, redis), timeout=3) as sock:
            sock.sendall(f"AUTH {secret}\r\nXGROUP CREATE stream.orders g1 0 MKSTREAM\r\n".encode())
            with sock.makefile("rb") as reply:
                if reply.readline() != b"+OK\r\n" or reply.readline() != b"+OK\r\n":
                    raise RuntimeError("Cannot initialize temporary consumer group")
        http = port()
        jar = APP / "target/hmdp-1.0-SNAPSHOT.jar"
        print("SHA256", hashlib.sha256(jar.read_bytes()).hexdigest(), flush=True)
        def start_business(listener):
            return start(["java", "-jar", jar, f"--server.address={HOST}", f"--server.port={listener}",
               "--hmdp.kafka.enabled=false",
               f"--spring.datasource.url=jdbc:mysql://{HOST}:{db}/smoke",
               "--spring.datasource.username=root", "--spring.datasource.password=",
               f"--spring.redis.host={HOST}", f"--spring.redis.port={redis}",
               "--spring.redis.database=0", f"--hmdp.local-demo.enabled={str(redis7).lower()}",
               f"--hmdp.campaign-cache.local-enabled={str(redis7).lower()}",
               f"--hmdp.shop-cache.local-enabled={str(options.dual).lower()}",
               "--hmdp.local-demo.user-id=42", "--hmdp.local-demo.consumer-id=43"],
              listener, dict(os.environ, SPRING_REDIS_PASSWORD=secret))
        if options.recovery:
            from order_recovery import exercise
            exercise(db,redis,secret,server,config,lambda: start([REDIS,config],redis),
                     lambda: start_business(port()),jar)
            return
        start_business(http)
        peer = port() if options.dual else None
        if peer is not None:
            start_business(peer)
        client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with client.open(f"http://{HOST}:{http}/shop/of/name", timeout=8) as response:
            result = json.load(response)
            if result.get("success") is not True or result.get("data") != []:
                raise RuntimeError("Unexpected empty catalog response")
        with socket.create_connection((HOST, redis), timeout=3) as sock:
            sock.sendall(f"AUTH {secret}\r\nXPENDING stream.orders g1\r\n".encode())
            with sock.makefile("rb") as reply:
                if any(reply.readline() != line for line in (b"+OK\r\n", b"*4\r\n", b":0\r\n")):
                    raise RuntimeError("Expected g1 with zero pending orders")
        print("HTTP catalog and empty consumer group passed")
        if redis7:
            def skip_notification():
                with socket.create_connection((HOST, redis), timeout=3) as conn:
                    conn.sendall((f"AUTH {secret}\r\nINCR cache:shop:version:1\r\n"
                                  "DEL cache:shop:detail:1\r\n").encode())
                    with conn.makefile("rb") as reply:
                        if (reply.readline() != b"+OK\r\n" or not reply.readline().startswith(b":")
                                or reply.readline() != b":1\r\n"):
                            raise RuntimeError("Cannot simulate missed invalidation")
            checkout(client, http, db, peer, shutdown_redis, skip_notification)


if __name__ == "__main__":
    main()
