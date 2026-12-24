"""Crash/restart experiment. Only invoked by phase51 with fresh loopback instances."""
import hashlib
import json
from pathlib import Path
import socket
import subprocess
import time


def require(condition, label):
    if not condition:
        raise RuntimeError(label)


def response(stream):
    line = stream.readline()
    kind, data = line[:1], line[1:-2]
    if kind == b"+":
        return data.decode()
    if kind == b":":
        return int(data)
    if kind == b"$":
        size = int(data)
        if size < 0:
            return None
        value = stream.read(size)
        require(stream.read(2) == b"\r\n", "invalid bulk response")
        return value.decode()
    if kind == b"*":
        return [response(stream) for _ in range(int(data))]
    raise RuntimeError("Temporary Redis command failed")


def exercise(db, port, secret, server, config, restart, launch, jar):
    mysql = ["mysql", "--no-defaults", "-h", "127.0.0.1", "-P", str(db), "-u", "root", "-N", "-B", "smoke"]

    def sql(statement):
        return subprocess.check_output(mysql, input=statement.encode(), timeout=10).decode().strip()

    def redis(*args):
        with socket.create_connection(("127.0.0.1", port), 3) as sock, sock.makefile("rb") as stream:
            for command in [("AUTH", secret), args]:
                parts = [str(v).encode() for v in command]
                sock.sendall(b"*%d\r\n" % len(parts) + b"".join(
                    b"$%d\r\n" % len(v) + v + b"\r\n" for v in parts))
                result = response(stream)
            return result

    orders = [(43, 80101), (44, 80102)]
    queue = "stream.orders"
    lua = (jar.parents[1]/"src/main/resources/seckill.lua").read_text(encoding="utf-8")
    sql("""
        INSERT INTO tb_seckill_voucher(voucher_id,stock) VALUES(801,2);
        DELIMITER //
        CREATE TRIGGER reject_first BEFORE INSERT ON tb_voucher_order
        FOR EACH ROW BEGIN
            IF NEW.id=80101 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback'; END IF;
        END//
        DELIMITER ;
    """)
    now = int(time.time())
    redis("HSET", "seckill:activity:801", "status", 1, "begin", now-10, "end", now+3600)
    redis("SET", "seckill:stock:801", 2)
    for user, oid in orders:
        require(redis("EVAL", lua, 0, 801, user, oid, now) == 0, "admission failed")

    def state():
        ids = sql("SELECT id,user_id FROM tb_voucher_order WHERE voucher_id=801 ORDER BY id;")
        groups = redis("XINFO", "GROUPS", queue)
        group = dict(zip(groups[0][::2], groups[0][1::2]))
        tail = redis("XREVRANGE", queue, "+", "-", "COUNT", 1)[0][0]
        return dict(orders=ids.splitlines(), db_stock=int(sql("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=801;")),
                    redis_stock=int(redis("GET","seckill:stock:801")),
                    buyers=sorted(redis("SMEMBERS","seckill:order:801")),
                    receipts=[redis("HGET",f"seckill:receipt:{oid}","state") for _,oid in orders],
                    pending=group["pending"], delivered=group["last-delivered-id"] == tail,
                    review=redis("XLEN",queue+".review"), blocked=redis("EXISTS","seckill:blocked:801"))

    def wait_for(label, expected, seconds):
        deadline = time.monotonic()+seconds
        while True:
            snapshot = state()
            if snapshot == expected:
                print("PASS", label, flush=True)
                return snapshot
            if time.monotonic() >= deadline:
                raise RuntimeError(f"{label}: {snapshot}")
            time.sleep(.25)

    initial = dict(orders=[], db_stock=2, redis_stock=0, buyers=["43","44"],
                   receipts=["PROCESSING"]*2, pending=0, delivered=False, review=0, blocked=0)
    partial = dict(initial, orders=["80102\t44"], db_stock=1, pending=2, delivered=True)
    complete = dict(initial, orders=["80101\t43","80102\t44"], db_stock=0, receipts=["SUCCESS"]*2, delivered=True)
    report = {"jarSha256":hashlib.sha256(jar.read_bytes()).hexdigest(),"persistence":"AOF always"}
    report["admitted"] = wait_for("reserved before worker startup", initial, 1)
    worker = launch()
    report["beforeCrash"] = wait_for("one rollback and one committed without ACK", partial, 12)
    worker.kill()
    worker.wait(timeout=10)
    server.kill()
    server.wait(timeout=10)
    sql("DROP TRIGGER reject_first;")
    # Remove only the test fault. Keep the same AOF directory and credentials.
    config.write_text(config.read_text(encoding="ascii").replace('rename-command EXPIRE ""\n', ''),encoding="ascii")
    restart()
    report["restored"] = wait_for("pending and receipts restored from AOF", partial, 3)
    start = time.monotonic()
    launch()
    report["recovered"] = wait_for("new worker claimed both pending orders", complete, 55)
    report["recoverySeconds"] = round(time.monotonic()-start,3)
    for user, oid in orders:
        redis("XADD",queue,"*","id",oid,"userId",user,"voucherId",801)
    report["duplicates"] = wait_for("duplicate delivery is idempotent",complete,8)
    require(redis("XLEN",queue)==4, "unexpected stream length")
    for user, oid in orders:
        require(redis("EVAL",lua,0,801,user,oid+10,int(time.time()))==2,"repeat buyer admitted")
        require(redis("HMGET",f"seckill:receipt:{oid}","user","voucher")==[str(user),"801"],"wrong receipt owner")
    report["repeatBuyersRejected"]=True
    Path(__file__).with_name("order-recovery.json").write_text(json.dumps(report,indent=2)+"\n",encoding="utf8")
    print("PASS buyer limits, receipt ownership and review queue",flush=True)
