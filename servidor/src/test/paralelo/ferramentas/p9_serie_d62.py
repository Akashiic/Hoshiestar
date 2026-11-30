#!/usr/bin/env python3
"""Hoshiestar - passo 9, teste 6 (sem regressao), parte das medianas com carga pelo metodo do D-62.
Para cada boot da lista (rotulo:jar): restaura o mundo base de carga (layout c) na copia, escreve o MESMO hoshiestar.yml
(tudo desligado) e guarda o sha256, liga com scripts/aplicar-carga-sintetica.sh <copia> c --so-bots, confere os tiles
carregados (crucible chunks, >= 250; se faltar, tp do bot), espera 30 s, le 'forge tps' 15 vezes (a cada 20 s) e para com
'stop' (scripts/parar-carga-sintetica.sh). Nunca imprime valor de config. Carga sintetica: indicacao, nao producao.
Uso: p9_serie_d62.py <copia> <mundo-base-carga> <yml> <saida> rotulo:jar [rotulo:jar ...]"""
import glob, os, re, shutil, statistics, subprocess, sys, time

RAIZ = os.environ.get("HOSHIE_RAIZ", "/home/user/Hoshiestar")


def log(s):
    print("[d62 %s] %s" % (time.strftime("%H:%M:%S"), s), flush=True)


def sha(p):
    return subprocess.run(["sha256sum", p], stdout=subprocess.PIPE, universal_newlines=True).stdout.split()[0]


def cmd(copia, c, espera=4):
    cl = copia + "/console.log"
    n = os.path.getsize(cl)
    open(copia + "/console.in", "a").write(c + "\n")
    time.sleep(espera)
    with open(cl, errors="replace") as f:
        f.seek(n)
        return f.read()


def tiles(copia):
    t = cmd(copia, "crucible chunks", 4)
    m = re.search(r"Dimension: 0 Loaded Chunks: \d+ Active Chunks: \d+ Entities: \d+ Tile Entities: (\d+)", t)
    return int(m.group(1)) if m else 0


def ciclo(copia, base, yml, saida, rot, jar):
    env = dict(os.environ)
    env.pop("JAVA_TOOL_OPTIONS", None)
    for d in glob.glob(copia + "/world-test*"):
        shutil.rmtree(d)
    shutil.copytree(base, copia + "/world-test", symlinks=True)
    for d in ("crash-reports",):
        if os.path.isdir(copia + "/" + d):
            shutil.rmtree(copia + "/" + d)
    shutil.copyfile(jar, copia + "/server.jar")
    shutil.copyfile(yml, copia + "/hoshiestar.yml")
    info = {"rot": rot, "jar_sha": sha(copia + "/server.jar"), "yml_sha_antes": sha(copia + "/hoshiestar.yml")}
    log("%s: jar %s yml %s" % (rot, info["jar_sha"][:16], info["yml_sha_antes"][:16]))
    p = subprocess.run([RAIZ + "/scripts/aplicar-carga-sintetica.sh", copia, "c", "--so-bots"], env=env,
                       stdout=open("%s/%s-aplicar.log" % (saida, rot), "w"), stderr=subprocess.STDOUT)
    if p.returncode != 0:
        log("%s: ERRO no aplicar (rc %d); veja %s-aplicar.log" % (rot, p.returncode, rot))
        info["erro"] = "aplicar rc %d" % p.returncode
        subprocess.run([RAIZ + "/scripts/parar-carga-sintetica.sh", copia], env=env)
        return info
    # JDK do boot
    cl = copia + "/console.log"
    txt = open(cl, errors="replace").read()
    m = re.search(r"Java is [^\n]*", txt)
    info["java_linha"] = m.group(0)[:160] if m else None
    pids = subprocess.run(["pgrep", "-f", "server.jar nogui"], stdout=subprocess.PIPE, universal_newlines=True).stdout.split()
    info["java_exe"] = [os.path.realpath("/proc/%s/exe" % x) for x in pids if os.path.realpath("/proc/%s/cwd" % x) == os.path.realpath(copia)]
    # estado dos recursos (so ligado/desligado/recusado)
    st = cmd(copia, "hoshie status", 5)
    info["status"] = [re.sub(r"^.*sendRawMessage:\d+\]: ", "", l)[:140] for l in st.splitlines()
                      if re.search(r"ligad|RECUSADO|desligad", l) and "sendRawMessage" in l]
    te = tiles(copia)
    info["tiles_no_boot"] = te
    for tent in range(8):     # o bot e devolvido ao spawn logo apos o login (a1c.sh fazia 1 tp): repete ate carregar
        if te >= 250:
            break
        cmd(copia, "gamemode 1 CargaA", 3)
        cmd(copia, "tp CargaA 241 5 256", 3)
        time.sleep(30)
        te = tiles(copia)
        info["tp_manual"] = tent + 1
    info["tiles"] = te
    log("%s: tiles carregados %d" % (rot, te))
    time.sleep(30)
    vs, vd = [], []
    out = open("%s/%s-tps.txt" % (saida, rot), "w")
    for i in range(15):
        t = cmd(copia, "forge tps", 4)
        o = re.findall(r"Overall\s*:\s*Mean tick time: ([0-9.]+) ms\. Mean TPS: ([0-9.]+)", t)
        d0 = re.findall(r"Dim\s+0\s*:\s*Mean tick time: ([0-9.]+) ms", t)
        if o:
            vs.append(float(o[-1][0]))
        if d0:
            vd.append(float(d0[-1]))
        out.write("%s overall=%s dim0=%s\n" % (time.strftime("%T"), o[-1] if o else None, d0[-1] if d0 else None))
        out.flush()
        if i < 14:
            time.sleep(16)
    out.close()
    info["n_overall"], info["n_dim0"] = len(vs), len(vd)
    info["med_overall"] = statistics.median(vs) if vs else None
    info["med_dim0"] = statistics.median(vd) if vd else None
    info["min_max_overall"] = (min(vs), max(vs)) if vs else None
    log("%s: mediana Overall %s ms (min/max %s), Dim 0 %s ms, %d leituras" % (rot, info["med_overall"], info["min_max_overall"], info["med_dim0"], len(vs)))
    r = subprocess.run([RAIZ + "/scripts/parar-carga-sintetica.sh", copia], env=env, stdout=subprocess.PIPE, universal_newlines=True)
    info["parada"] = r.stdout.strip()[-80:]
    shutil.copyfile(cl, "%s/%s-console.log" % (saida, rot))
    info["crash_reports"] = len(os.listdir(copia + "/crash-reports")) if os.path.isdir(copia + "/crash-reports") else 0
    info["yml_sha_depois"] = sha(copia + "/hoshiestar.yml")
    log("%s: %s; crash-reports %d" % (rot, info["parada"], info["crash_reports"]))
    return info


def main():
    copia, base, yml, saida = [os.path.abspath(x) for x in sys.argv[1:5]]
    os.makedirs(saida, exist_ok=True)
    import json
    res = []
    for item in sys.argv[5:]:
        rot, jar = item.split(":", 1)
        if subprocess.run(["pgrep", "-f", "server.jar nogui"], stdout=subprocess.DEVNULL).returncode == 0:
            sys.exit("ERRO: ha servidor ligado (um por vez)")
        res.append(ciclo(copia, base, yml, saida, rot, jar))
        json.dump(res, open(saida + "/serie.json", "w"), indent=1)
    log("FIM da serie")
    open(saida + "/serie.fim", "w").write("fim\n")


if __name__ == "__main__":
    main()
