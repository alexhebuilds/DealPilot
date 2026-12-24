"""Two isolated guide JVMs, a synthetic catalog and a disposable Redis. No model calls."""
import concurrent.futures
import contextlib
import hashlib
import http.server
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import threading
import time
import urllib.request
import urllib.error
import uuid

ROOT = Path(__file__).resolve().parents[2]
JAR = ROOT / "guide-service/target/guide-service-0.1.0.jar"
REDIS = Path(os.environ.get("GUIDE_TEST_REDIS", ROOT / ".runtime/redis-server-5.0.14.1-windows-amd64.exe"))
HOST = "127.0.0.1"


def check(ok, label):
    if not ok:
        raise RuntimeError(label)


def free_port():
    with socket.socket() as sock:
        sock.bind((HOST, 0))
        return sock.getsockname()[1]


def stop(child):
    if child.poll() is None:
        child.kill()
    child.wait(timeout=10)


def main():
    token = secrets.token_hex(16)
    password = secrets.token_hex(24)
    session = str(uuid.uuid4())
    blocked, resume = threading.Event(), threading.Event()
    auth_mode = "ok"
    resume.set()
    results = []

    class Catalog(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.path == "/user/me" and auth_mode in ("401","503"):
                self.send_error(int(auth_mode))
                return
            if self.path == "/user/me" and self.headers.get("authorization") == token:
                data = {"id": 71}
            elif self.path == "/guide-preferences/" + session:
                data = None
            elif self.path.startswith("/shop/of/type?"):
                blocked.set()
                resume.wait(2)
                data = [{"id": 11, "name": "青禾", "x": 120.1492, "y": 30.3161, "avgPrice": 45}]
            elif self.path == "/voucher/batch?shopIds=1":
                data = []
            else:
                self.send_error(404)
                return
            body = json.dumps({"success": auth_mode=="ok", "data": data if auth_mode=="ok" else None}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    with tempfile.TemporaryDirectory() as tmp, contextlib.ExitStack() as stack:
        catalog = stack.enter_context(http.server.ThreadingHTTPServer((HOST, 0), Catalog))
        threading.Thread(target=catalog.serve_forever, daemon=True).start()
        stack.callback(catalog.shutdown)
        env = {k:v for k,v in os.environ.items() if k.upper() in {
            "SYSTEMROOT","WINDIR","PATH","JAVA_HOME","USERPROFILE","USERNAME","TEMP","TMP","COMSPEC","SYSTEMDRIVE"}}
        env["SPRING_REDIS_PASSWORD"] = password
        redis_port = free_port()
        config = Path(tmp)/"redis.conf"
        config.write_text(f"bind {HOST}\nport {redis_port}\nrequirepass {password}\n",encoding="ascii")

        def start(args, port):
            child = subprocess.Popen(args,cwd=tmp,env=env,stdout=subprocess.DEVNULL,
                                     stderr=subprocess.DEVNULL,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
            stack.callback(stop,child)
            for _ in range(400):
                check(child.poll() is None, f"child on {port} failed at startup")
                try:
                    with socket.create_connection((HOST,port),timeout=.25):
                        return child
                except OSError:
                    time.sleep(.1)
            raise TimeoutError("temporary listener")

        def redis(command):
            with socket.create_connection((HOST,redis_port),timeout=3) as sock:
                sock.sendall(f"AUTH {password}\r\n{command}\r\n".encode())
                with sock.makefile("rb") as stream:
                    check(stream.readline()==b"+OK\r\n","test Redis authentication")
                    return stream.readline().strip()

        def guide():
            port=free_port()
            start(["java","-jar",str(JAR),f"--server.port={port}",f"--server.address={HOST}",
                   "--hmdp.guide.shared-sessions=true",f"--hmdp.guide.business-port={catalog.server_port}",
                   f"--spring.redis.port={redis_port}",f"--spring.redis.host={HOST}"],port)
            return port

        def ask(port,text):
            client=urllib.request.build_opener(urllib.request.ProxyHandler({}))
            body=json.dumps({"text":text,"conversation":session}).encode()
            req=urllib.request.Request(f"http://{HOST}:{port}/guide/chat",body,
                                       {"Authorization":token,"Content-Type":"application/json"})
            with client.open(req,timeout=8) as response:
                events=response.read().decode().replace("\r\n","\n")
            check(token not in events and password not in events,"credential leaked")
            return events

        def verify(label,events,expected,error=False):
            check(expected in events and ("event: error" in events)==error
                  and ("event: done" in events)!=error,label)
            print("PASS",label,flush=True)
            results.append(label)

        server=start([REDIS,config],redis_port)
        check(redis("PING")==b"+PONG","test Redis readiness")
        a,b=guide(),guide()
        verify("write_A",ask(a,"两个人预算180元，找附近美食"),"shop_card")
        verify("read_B",ask(b,"查看偏好"),"两人 / 180元")
        verify("reference_B",ask(b,"第二家呢"),"指定一家有效")
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as executor:
            resume.clear()
            blocked.clear()
            writing=executor.submit(ask,b,"改为4人预算300元，重新查店")
            try:
                check(blocked.wait(4),"overlap not reached")
                verify("reject_concurrent_A",ask(a,"改为6人预算999元"),"会话正在处理",True)
            finally:
                resume.set()
            verify("commit_B",writing.result(),"shop_card")
        verify("read_A",ask(a,"查看偏好"),"4人 / 300元")
        check(redis("SAVE")==b"+OK","snapshot failed")
        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as executor:
            resume.clear()
            blocked.clear()
            writing=executor.submit(ask,a,"预算改成900元，查店")
            try:
                check(blocked.wait(4),"write not in progress")
                stop(server)
            finally:
                resume.set()
            events=writing.result()
            check("event: shop_card" in events,"partial stream not observed")
            verify("reject_mid_turn_A",events,"无法确认会话状态",True)
        verify("reject_offline_A",ask(a,"改成8人预算800元"),"无法确认会话状态",True)
        verify("reject_offline_B",ask(b,"查看偏好"),"无法确认会话状态",True)
        start([REDIS,config],redis_port)
        start_time=time.monotonic()
        for _ in range(150):
            if redis("DBSIZE")==b":1":
                # Check both persistent clients have reconnected before issuing chat requests.
                with socket.create_connection((HOST,redis_port),timeout=3) as sock:
                    sock.sendall(f"AUTH {password}\r\nINFO clients\r\n".encode())
                    with sock.makefile("rb") as stream:
                        check(stream.readline()==b"+OK\r\n","auth failed")
                        info=stream.read(int(stream.readline()[1:])).decode()
                        clients=int(next(line.split(":")[1] for line in info.splitlines()
                                         if line.startswith("connected_clients:")))
                        if clients>=3:
                            break
            time.sleep(.1)
        else:
            raise TimeoutError("Redis reconnect or replayed lock")
        verify("restore_B",ask(b,"查看偏好"),"4人 / 300元")
        elapsed=round(time.monotonic()-start_time,3)
        verify("rewrite_A",ask(a,"改成3人预算210元，查店"),"shop_card")
        verify("confirm_B",ask(b,"查看偏好"),"3人 / 210元")
        for auth_mode,expected in [("503",503),("failure_envelope",503),("401",401)]:
            try:
                ask(b,"查看偏好")
                raise RuntimeError("authentication failure was ignored")
            except urllib.error.HTTPError as failure:
                check(failure.code==expected,f"unexpected authentication status {failure.code}")
                results.append(f"auth_{auth_mode}_to_{expected}")
        auth_mode="ok"
        verify("auth_recovered_A",ask(a,"查看偏好"),"3人 / 210元")
        report={"jarSha256":hashlib.sha256(JAR.read_bytes()).hexdigest(),"checks":results,
                "redisReadyToReadSeconds":elapsed,"catalog":"synthetic","model":"disabled"}
        Path(__file__).with_name("guide-sessions.json").write_text(json.dumps(report,indent=2)+"\n",encoding="utf8")


if __name__=="__main__":
    main()
