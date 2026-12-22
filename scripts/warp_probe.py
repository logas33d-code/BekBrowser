"""Проверка WARP на CI: регистрирует аккаунт и пробует конфиг браузера на разных адресах/портах."""
import base64, json, subprocess, sys, time, urllib.request, datetime
sb = sys.argv[1]
kp = subprocess.run([sb, "generate", "wg-keypair"], capture_output=True, text=True).stdout
priv = kp.split("PrivateKey:")[1].split()[0]; pub = kp.split("PublicKey:")[1].split()[0]
body = {"key": pub, "install_id": "", "fcm_token": "", "tos": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000+00:00"),
        "type": "Android", "model": "BekBrowser", "locale": "en_US"}
rq = urllib.request.Request("https://api.cloudflareclient.com/v0a2483/reg", json.dumps(body).encode(),
    {"Content-Type": "application/json", "User-Agent": "okhttp/3.12.1", "CF-Client-Version": "a-6.81-2410012252.0"})
r = json.load(urllib.request.urlopen(rq, timeout=20)); r = r.get("result") or r
c = r["config"]; p = c["peers"][0]
print("endpoint:", p["endpoint"], "| account:", r.get("account", {}).get("account_type"), "| warp_enabled:", r.get("warp_enabled"))
res = list(base64.b64decode(c["client_id"]))[:3]
tpl = open("app/src/main/assets/vpn/warp-template.json").read()
ip0 = p["endpoint"]["v4"].split(":")[0]
def run(ip, port, reserved):
    t = tpl
    for k, v in {"__SOCKS_PORT__": "10808", "__ADDR_V4__": c["interface"]["addresses"]["v4"], "__ADDR_V6__": c["interface"]["addresses"]["v6"],
                 "__PRIVATE_KEY__": priv, "__PEER_IP__": ip, "__PEER_PORT__": str(port), "__PEER_PUBLIC_KEY__": p["public_key"], "__RESERVED__": json.dumps(reserved)}.items():
        t = t.replace(k, v)
    open("/tmp/c.json", "w").write(t)
    log = open("/tmp/sb.log", "w+")
    pr = subprocess.Popen([sb, "run", "-c", "/tmp/c.json"], stdout=log, stderr=log)
    time.sleep(1); t0 = time.time()
    out = subprocess.run(["curl", "-sS", "-m", "8", "--socks5-hostname", "127.0.0.1:10808", "https://www.cloudflare.com/cdn-cgi/trace"], capture_output=True, text=True)
    dt = time.time() - t0
    ph = subprocess.run(["curl", "-sS", "-m", "8", "-o", "/dev/null", "-w", "%{http_code}", "--socks5-hostname", "127.0.0.1:10808", "https://example.com/"], capture_output=True, text=True)
    pr.terminate(); pr.wait(); log.seek(0)
    ok = [l for l in out.stdout.split() if l.startswith(("warp=", "loc=", "colo="))]
    print(f"{ip}:{port} reserved={reserved} {dt:.1f}s {ok or out.stderr.strip()} example={ph.stdout}")
    if not ok: print("   ", log.read()[-900:].replace("\n", "\n    "))
run(ip0, 2408, res); run(ip0, 2408, [0, 0, 0])
for ip, port in [("162.159.192.1", 2408), ("162.159.193.5", 500), ("162.159.195.1", 4500), ("188.114.96.1", 1701), ("188.114.97.3", 854), ("162.159.192.7", 880), ("188.114.98.9", 2408), ("188.114.99.2", 8886)]:
    run(ip, port, res)
