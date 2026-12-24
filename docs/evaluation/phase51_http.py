"""Isolated HTTP checks for the packaged application. Never use the demo database."""
import hashlib
import json
import socket
import subprocess
import time
import urllib.request
import urllib.error
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone


def start_redis(stack, port, secret):
    root = "/home/heanbo/dealpilot7"
    process = subprocess.Popen([
        "wsl.exe", "-d", "Ubuntu-24.04", "--cd", root, "--exec", "timeout", "180",
        "env", f"LD_LIBRARY_PATH={root}/app/usr/lib/x86_64-linux-gnu",
        "app/usr/bin/redis-server", "-"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL)
    digest = hashlib.sha256(secret.encode()).hexdigest()
    process.stdin.write((f'bind 127.0.0.1\nport {port}\nsave ""\nappendonly no\n'
                         f'user default on #{digest} ~* &* +@all\n').encode())
    process.stdin.close()

    @stack.callback
    def shutdown():
        if process.poll() is None:
            with socket.create_connection(("127.0.0.1", port), 3) as sock:
                sock.sendall(f"AUTH {secret}\r\nSHUTDOWN NOSAVE\r\n".encode())
                sock.recv(100)
            process.wait(timeout=10)

    for _ in range(100):
        if process.poll() is not None:
            raise RuntimeError("Redis 7 startup failed")
        try:
            with socket.create_connection(("127.0.0.1", port), 1) as sock:
                sock.sendall(f"AUTH {secret}\r\nINFO server\r\n".encode())
                with sock.makefile("rb") as reply:
                    if reply.readline() != b"+OK\r\n":
                        raise RuntimeError("Unexpected Redis instance")
                    size = int(reply.readline()[1:])
                    if b"redis_version:7." not in reply.read(size):
                        raise RuntimeError("Redis 7 required")
                return shutdown
        except OSError:
            time.sleep(.1)
    raise TimeoutError("WSL Redis")


def checkout(client, http, db, peer, shutdown_redis, skip_notification):
    subprocess.run(["mysql", "--no-defaults", "-h", "127.0.0.1", "-P", str(db),
                    "-u", "root", "smoke"], check=True, input=b"""
        INSERT INTO tb_user(id,phone) VALUES (42,'00000000042'),(43,'00000000043');
        INSERT INTO tb_shop(id,name,type_id,images,address,x,y,sold,comments,score)
        VALUES (1,'test',1,'','test',120,30,0,0,50);
        INSERT INTO merchant_shop(user_id,shop_id,role) VALUES (42,1,'DEMO');
    """)

    def request(path, token="", body=None, success=True, *, port=http, method=None, expected_error=None):
        headers = {"Origin": "http://127.0.0.1:8080", "X-Hmdp-Demo": "demo",
                   "authorization": token, "Content-Type": "application/json"}
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(f"http://127.0.0.1:{port}/{path}", data, headers, method=method)
        with client.open(req, timeout=8) as response:
            result = json.load(response)
        if success is None:
            return result["success"]
        if result.get("success") is not success:
            raise RuntimeError(f"Unexpected outcome at {path}: {result.get('errorMsg')}")
        if expected_error and expected_error not in result.get("errorMsg", ""):
            raise RuntimeError(f"Missing expected error at {path}: {result.get('errorMsg')}")
        return result.get("data")

    merchant = request("local-demo/merchant", body={})
    buyer = request("local-demo/consumer", body={})
    reader = peer or http
    if peer is not None:
        if request("shop/1", buyer, port=peer)["name"] != "test":
            raise RuntimeError("Unexpected shop before update")
        request("shop", merchant, {"id": 1, "name": "updated"}, method="PUT")
        # The local TTL is at least eight seconds. Require an earlier invalidation.
        deadline = time.monotonic() + 3
        while request("shop/1", buyer, port=peer)["name"] != "updated":
            if time.monotonic() >= deadline:
                raise RuntimeError("Peer still serves stale shop details")
            time.sleep(.05)
        print("Cross-JVM shop invalidation passed", flush=True)
    now = datetime.now(timezone(timedelta(hours=8))).replace(tzinfo=None, microsecond=0)
    today = now.date().isoformat()
    draft = dict(shopId=1, title="test", rules="test", payValue=8000, actualValue=10000,
                 minSpend=12000, stock=2, beginTime=(now-timedelta(minutes=1)).isoformat(),
                 endTime=(now+timedelta(hours=2)).isoformat(), validFrom=today,
                 validTo=(now.date()+timedelta(days=5)).isoformat(), weekdays=str(now.isoweekday()))
    campaigns = "merchant/campaigns"
    request(campaigns, buyer, draft, False)
    request(campaigns+"?shopId=1", buyer, success=False)
    request("voucher/seckill", merchant, {"shopId": 1}, False)
    vid = request(campaigns, merchant, draft)
    state = f"{campaigns}/{vid}/state"
    claim = f"voucher-order/seckill/{vid}"
    request(claim, buyer, {}, False)
    request(state+"?version=1&target=PUBLISHED", merchant, {})
    if not request("voucher/batch?shopIds=1", buyer, port=reader):
        raise RuntimeError("Published voucher missing")
    mysql = ["mysql", "--no-defaults", "-h", "127.0.0.1", "-P", str(db),
             "-u", "root", "-N", "smoke"]
    if peer is not None:
        subprocess.run(mysql, check=True, input=b"UPDATE tb_shop SET name='missed' WHERE id=1;")
        skip_notification()
        started = time.monotonic()
        if request("shop/1", buyer, port=http)["name"] != "missed":
            raise RuntimeError("Writer did not observe updated data")
        stale = 0
        while request("shop/1", buyer, port=peer)["name"] != "missed":
            stale += 1
            if time.monotonic() - started > 14:
                raise RuntimeError("Peer TTL failed to clear stale entry")
            time.sleep(.1)
        if not stale:
            raise RuntimeError("Missed notification was not reproduced")
        print("Peer missed notification, recovery seconds", round(time.monotonic()-started,3), flush=True)
        subprocess.run(mysql, check=True, input=b"""
            CREATE TRIGGER fail_pause BEFORE UPDATE ON marketing_campaign
            FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback';
        """)
        try:
            try:
                request(state+"?version=2&target=PAUSED", merchant, {}, False)
            except urllib.error.HTTPError as error:
                if error.code != 500:
                    raise
        finally:
            subprocess.run(mysql, check=True, input=b"DROP TRIGGER fail_pause;")
        campaign, = request(campaigns+"?shopId=1", merchant, port=peer)
        if not campaign["synced"] or campaign["status"] != "PUBLISHED" or campaign["version"] != 2:
            raise RuntimeError("Rollback did not restore the published campaign")
        print("Cross-JVM pause rollback passed")
    quote = f"voucher/{vid}/quote?bill=16800&date={today}"
    cost = request(quote, buyer)
    if (cost["total"], cost["saving"]) != (14800, 2000):
        raise RuntimeError("Wrong quote")
    order = request(claim, buyer, {})
    status = f"voucher-order/{order}/status"
    for _ in range(50):
        if request(status, buyer) == "SUCCESS":
            break
        time.sleep(.1)
    else:
        raise RuntimeError("Order not confirmed")
    request(status, merchant, success=False)
    row, = request(campaigns+"?shopId=1", merchant)
    if (row["issued"], row["stock"], row["blocked"]) != (1, 1, False):
        raise RuntimeError("Wrong merchant campaign counters")
    request(claim, buyer, {}, False)
    pause = state+"?version=2&target=PAUSED"
    if peer is None:
        request(pause, merchant, {})
    else:
        with ThreadPoolExecutor(max_workers=2) as pool:
            attempts = [pool.submit(request, pause, merchant, {}, None, port=p) for p in (http, peer)]
            if sorted(task.result() for task in attempts) != [False, True]:
                raise RuntimeError("Expected exactly one successful pause")
    request(quote, buyer, success=False)
    if request("voucher/batch?shopIds=1", buyer, port=reader):
        raise RuntimeError("Paused voucher visible")
    request(state+"?version=3&target=PUBLISHED", merchant, {})
    for _ in range(2):
        restored, = request("voucher/batch?shopIds=1", buyer, port=reader)
        if (restored["version"], restored["stock"], restored["rules"]) != (4, 1, draft["rules"]):
            raise RuntimeError("Incorrect voucher after resuming campaign")
    if peer is not None:
        # Simulate missing Pub/Sub by committing a new revision without publishing.
        subprocess.run(mysql, check=True, input=b"""
            START TRANSACTION;
            UPDATE tb_voucher SET rules='revised' WHERE shop_id=1;
            UPDATE marketing_campaign SET version=version+1 WHERE shop_id=1;
            COMMIT;
        """)
        updated, = request("voucher/batch?shopIds=1", buyer, port=peer)
        if updated["version"] != 5 or updated["rules"] != "revised":
            raise RuntimeError("Stale rules after missed notification")
        print("Cross-JVM concurrent pause and missed campaign notification passed")
        shutdown_redis()
        for instance in (http, peer):
            request(claim, merchant, {}, False, port=instance, expected_error="服务暂时不可用")
        count = subprocess.check_output(mysql, input=b"SELECT COUNT(*) FROM tb_voucher_order;")
        if int(count) != 1:
            raise RuntimeError("Unexpected order after Redis shutdown")
        print("Redis outage: both HTTP requests rejected, order count unchanged")
    print("Redis 7 HTTP permissions, publish, quote, order, ownership, duplicate and pause passed")
