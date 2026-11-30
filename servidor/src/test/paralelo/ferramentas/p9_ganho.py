#!/usr/bin/env python3
"""Hoshiestar - passo 9, teste 7 (ganho, meta de maquina; plano secao 12.7 e roteiro-passo9 secao 4). Ferramenta de teste.

Um boot de uma copia de teste (127.0.0.1, offline) no mundo 7c com visao 4 e 8 bots parados nos sitios. Janelas de medida,
cada uma com 15 leituras de 'forge tps' (Overall e Dim 0, a cada 20 s), a diferenca de duas leituras de 'hoshie paralelo
estado' (tempo da fase) e 'hoshie regioes registro' (CSV por tick: conta por regiao):
  sem   sem espera de teste (e, se --jfr, com JFR de 5 min: nunca o spark)
  com   espera de teste de 20 ms nas 4 regioes elegiveis (A, B, C, E), marcadas pela COORDENADA do sitio, conferidas com
        'hoshie regioes <id>' (so as 4 tem a linha TESTE)
Cenarios: D (paralelo desligado), S (sombra), V (paralelo, classes vazio = fase vazia), P (paralelo, 3 threads, onda 1),
P1 P2 P4 (paralelo com 1, 2, 4 threads). So -Dhoshiestar.orcamento.teste=true (sem a propriedade do paralelo: a leitura fica
do jeito de producao). Nunca imprime valor de config, nunca usa kill (parada com 'stop'; se a copia nao parar em 5 min:
2 thread dumps e para por aqui).
Uso: p9_ganho.py <D|S|V|P|P1|P2|P4> --copia C --base MUNDO --jar JAR --saida-geral PASTA [--rotulo R] [--janelas sem,com] [--jfr]
Numeros de carga sintetica: indicacao, nao producao."""
import argparse
import csv
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import time

AQUI = os.path.dirname(os.path.abspath(__file__))
_ap = argparse.ArgumentParser(allow_abbrev=False)
_ap.add_argument("cenario", choices=["D", "S", "V", "P", "P1", "P2", "P4"])
_ap.add_argument("--copia", required=True)
_ap.add_argument("--base", required=True)
_ap.add_argument("--jar", required=True)
_ap.add_argument("--saida-geral", required=True)
_ap.add_argument("--rotulo", default=None)
_ap.add_argument("--janelas", default="sem")
_ap.add_argument("--jfr", action="store_true")
_ap.add_argument("--leituras", type=int, default=15)
_ap.add_argument("--espera-ms", type=int, default=20)
a = _ap.parse_args()
os.environ["P7_COPIA"] = os.path.abspath(a.copia)
os.environ["P7_SAIDA"] = os.path.abspath(a.saida_geral)
os.environ["HOSHIE_JAR"] = os.path.abspath(a.jar)
os.environ.pop("JAVA_TOOL_OPTIONS", None)      # sem as opcoes de proxy do ambiente em nenhum boot
sys.path.insert(0, AQUI)
sys.path.insert(0, os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools"))
import p7lib as L  # noqa: E402
import p7_sites as sites  # noqa: E402
import p7b_fotos as PF  # noqa: E402

r = L.r
copia = L.COPIA
cl = copia + "/console.log"
rot = a.rotulo or a.cenario
logdir = L.SAIDA + "/logs-" + rot
os.makedirs(logdir, exist_ok=True)
PONTO = {s[0]: (s[1], s[2]) for s in sites.SITIOS}
ELEGIVEIS = ["SitioA", "SitioB", "SitioC", "ParE1"]      # A, B, C e E (visao 4; D-81)
NOME_REGIAO = {"SitioA": "A", "SitioB": "B", "SitioC": "C", "SitioD": "D", "ParE1": "E", "ParE2": "E", "ParF1": "F1", "ParF2": "F2"}
RES = dict(cenario=a.cenario, rotulo=rot, janelas=[])

CFG = {
    "D": dict(paralelo=False),
    "S": dict(modo="sombra", classes="mesa,bau,bau_ender", threads=3),
    "V": dict(modo="paralelo", classes="", threads=3),
    "P": dict(modo="paralelo", classes="mesa,bau,bau_ender", threads=3),
    "P1": dict(modo="paralelo", classes="mesa,bau,bau_ender", threads=1),
    "P2": dict(modo="paralelo", classes="mesa,bau,bau_ender", threads=2),
    "P4": dict(modo="paralelo", classes="mesa,bau,bau_ender", threads=4),
}[a.cenario]
PARALELO_ATIVO = CFG.get("modo") == "paralelo"
COM_LOTES = PARALELO_ATIVO and CFG.get("classes")


def resp(c, espera=4):
    return PF.resposta(copia, c, espera)


def regioes():
    out, resumo, _ = PF.ler_regioes(copia, 5)
    return out, resumo


def nomes_da_regiao(g):
    ns = []
    for n, (x, z) in PONTO.items():
        if g["x0"] <= x <= g["x1"] and g["z0"] <= z <= g["z1"]:
            ns.append(NOME_REGIAO[n])
    if g["x0"] <= PF.AX <= g["x1"] and g["z0"] <= PF.AZ <= g["z1"]:
        ns.append("spawn")
    return "+".join(sorted(set(ns))) or "?"


def estado():
    t, d = L.estado(copia, 4)
    return t, d


def tps_leitura():
    n = r.tamanho(cl)
    r.cmd(copia, "forge tps")
    time.sleep(4)
    t = L.lido_desde(cl, n)
    o = re.findall(r"Overall\s*:\s*Mean tick time: ([0-9.]+) ms\. Mean TPS: ([0-9.]+)", t)
    d0 = re.findall(r"Dim\s+0\s*:\s*Mean tick time: ([0-9.]+) ms", t)
    return (float(o[-1][0]) if o else None), (float(o[-1][1]) if o else None), (float(d0[-1]) if d0 else None)


def mediana(v):
    v = [x for x in v if x is not None]
    return statistics.median(v) if v else None


def analisa_csv(arq, nomes):
    """Por regiao: linhas, mediana, p95 e maximo do ms por tick (so ticks em que a regiao rodou); -1 = tick inteiro."""
    por = {}
    with open(arq) as f:
        for row in csv.DictReader(f):
            try:
                rid, rodou, ms = int(row["regiao"]), int(row["rodou"]), float(row["ms"])
            except (ValueError, KeyError):
                continue
            if rid != -1 and not rodou:
                continue
            por.setdefault(rid, []).append(ms)
    out = {}
    for rid, v in por.items():
        v.sort()
        out[rid] = dict(nome=("tick inteiro" if rid == -1 else nomes.get(rid, "?")), n=len(v), mediana=statistics.median(v),
                        p95=v[min(len(v) - 1, int(0.95 * len(v)))], maximo=v[-1])
    return out


def janela_fase(s0, s1):
    if "fase_ms" not in s0 or "fase_ms" not in s1:
        return None
    dt = s1["ticks_com_lotes"] - s0["ticks_com_lotes"]
    if dt <= 0:
        return None
    f = lambda k: (s1[k] * s1["ticks_com_lotes"] - s0[k] * s0["ticks_com_lotes"]) / dt
    return dict(ticks=dt, fase_ms=f("fase_ms"), lotes_ms=f("lotes_ms"), juncao_ms=f("juncao_ms"))


def esperas(ligar):
    """Liga (ou desliga) a espera de teste nas 4 regioes elegiveis, pela coordenada; confere com 'hoshie regioes <id>'."""
    resp("hoshie regioes teste parar", 2)
    if not ligar:
        time.sleep(8)
    regs, _ = regioes()
    alvos = {}
    if ligar:
        for n in ELEGIVEIS:
            g = PF.id_por_coordenada(regs, *PONTO[n])
            if not g:
                r.log("ESPERA: nenhuma regiao na coordenada de %s" % n)
                continue
            alvos[g["id"]] = nomes_da_regiao(g)
            resp("hoshie regioes teste %d %d %d" % (PONTO[n][0], PONTO[n][1], a.espera_ms), 2)
        time.sleep(8)      # o retrato das regioes (de onde 'hoshie regioes <id>' le a espera) se refaz a cada 100 ticks (5 s)
    com, sem = {}, {}
    for g in regs:
        ls = resp("hoshie regioes %d" % g["id"], 2)
        tem = any("TESTE: espera de" in l for l in ls)
        (com if tem else sem)[g["id"]] = nomes_da_regiao(g)
    ok = (set(com) == set(alvos)) if ligar else (not com)
    r.log("ESPERA %s: regioes com espera %s; sem espera %d regioes; confere: %s" % ("ligada" if ligar else "desligada", sorted(com.values()), len(sem), "ok" if ok else "FALHOU"))
    return ok, com, regs


def janela(rotulo, com_espera, jfr=False):
    ok_esp, com, regs = esperas(com_espera)
    nomes = {g["id"]: nomes_da_regiao(g) for g in regs}
    time.sleep(8)
    w = dict(rotulo=rotulo, com_espera=com_espera, espera_confere=ok_esp, regioes_com_espera=sorted(com.values()))
    t_s0, s0 = estado()
    open(logdir + "/estado-%s-inicio.txt" % rotulo, "w").write(t_s0)
    pid = (r.pids_da(copia) or [None])[0]
    if jfr and pid:
        j = subprocess.run(["jcmd", str(pid), "JFR.start", "name=p9", "settings=profile", "duration=300s", "filename=%s/%s.jfr" % (logdir, rotulo)],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        r.log("JFR %s: %s" % (rotulo, j.stdout.strip().replace("\n", " | ")[-160:]))
        w["jfr"] = "%s/%s.jfr" % (logdir, rotulo)
    ms0 = int(time.time() * 1000) - 3000
    ls = resp("hoshie regioes registro 100", 3)
    m = re.search(r"hoshiestar/(orcamento-registro-\d+\.csv)", " ".join(ls))
    csv_nome = m.group(1) if m else None
    t0 = time.time()
    ov, d0, tp = [], [], []
    for i in range(a.leituras):
        o, tps, d = tps_leitura()
        ov.append(o)
        d0.append(d)
        tp.append(tps)
        if i < a.leituras - 1:
            time.sleep(16)
    t_s1, s1 = estado()
    open(logdir + "/estado-%s-fim.txt" % rotulo, "w").write(t_s1)
    regs2, resumo = regioes()
    w.update(duracao_s=round(time.time() - t0), overall_ms=ov, dim0_ms=d0, tps=tp, mediana_overall=mediana(ov), mediana_dim0=mediana(d0),
             fase=janela_fase(s0, s1), elegiveis=s1.get("elegiveis"), com_tile=s1.get("com_tile"), tiles_fase=s1.get("tiles_fase"),
             tiles_validos=s1.get("tiles_validos"), lotes=s1.get("lotes"), tiles_lote=s1.get("tiles_lote"),
             contadores={k: s1.get(k) for k in ("guardas_ilegal", "delegados", "portao", "falhas", "invariantes", "emergencias", "descartados",
                                                  "despejos", "mortas", "abortadas", "sujos_fase", "sem_conferencia", "descontadas", "escritas_fora",
                                                  "espera_media_ms", "espera_pior_ms", "fases", "fases_vazias")},
             regioes_fim=[dict(id=g["id"], nome=nomes_da_regiao(g), tiles=g["tiles"], rodada=g["rodada"], p95=g["p95"], N=g["N"], estado=g["estado"][:90]) for g in regs2],
             ids_mudaram=sorted(g["id"] for g in regs) != sorted(g["id"] for g in regs2))
    if not csv_nome:      # a resposta do comando nem sempre passa pelo filtro: acha o arquivo pela hora do pedido
        novos = sorted(f for f in os.listdir(copia + "/hoshiestar") if re.fullmatch(r"orcamento-registro-\d+\.csv", f)
                       and int(re.findall(r"\d+", f)[0]) >= ms0)
        csv_nome = novos[0] if novos else None
    if csv_nome and os.path.isfile(copia + "/hoshiestar/" + csv_nome):
        shutil.copyfile(copia + "/hoshiestar/" + csv_nome, logdir + "/%s-%s" % (rotulo, csv_nome))
        w["csv"] = logdir + "/%s-%s" % (rotulo, csv_nome)
        w["csv_por_regiao"] = {str(k): v for k, v in analisa_csv(w["csv"], nomes).items()}
    r.log("JANELA %s: mediana Overall %s ms, Dim 0 %s ms (%d leituras); fase %s; elegiveis %s de %s com tile; tiles na fase %s de %s" % (
        rotulo, w["mediana_overall"], w["mediana_dim0"], len([x for x in ov if x is not None]),
        ("%.2f ms (lotes %.2f, juncao %.2f; %d ticks)" % (w["fase"]["fase_ms"], w["fase"]["lotes_ms"], w["fase"]["juncao_ms"], w["fase"]["ticks"])) if w["fase"] else "sem",
        w["elegiveis"], w["com_tile"], w["tiles_fase"], w["tiles_validos"]))
    for rid, v in sorted((w.get("csv_por_regiao") or {}).items(), key=lambda kv: -kv[1]["mediana"])[:9]:
        r.log("   CSV %s regiao %s (%s): %d ticks, mediana %.2f ms, p95 %.2f, max %.2f" % (rotulo, rid, v["nome"], v["n"], v["mediana"], v["p95"], v["maximo"]))
    RES["janelas"].append(w)
    json.dump(RES, open(L.SAIDA + "/ganho-%s.json" % rot, "w"), indent=1, default=str)
    return w


def main():
    # --- subir
    texto = L.yml(modo=CFG.get("modo", "paralelo"), classes=CFG.get("classes", "mesa,bau,bau_ender"), threads=CFG.get("threads", 3),
                  parada=True, aquecimento=100, sinal=200, paralelo=CFG.get("paralelo", True))
    L.preparar_copia(a.base, texto, view=L.VIEW, apagar_playerdata=True)
    if os.path.isdir(copia + "/crash-reports"):
        shutil.rmtree(copia + "/crash-reports")
    if os.path.isdir(copia + "/hoshiestar"):
        for f in os.listdir(copia + "/hoshiestar"):
            if f.startswith("orcamento-registro-"):      # de um boot anterior: guarda (nao apaga) para nao perder a prova
                os.makedirs(L.SAIDA + "/csv-de-boot-anterior", exist_ok=True)
                shutil.move(copia + "/hoshiestar/" + f, L.SAIDA + "/csv-de-boot-anterior/" + f)
    if not L.conferir_visao_arquivo(copia, L.VIEW):
        sys.exit("ERRO: visao")
    props = ["-Dhoshiestar.orcamento.teste=true"]
    t_base = __import__("b_monta_paralelo").ler_level_dat(os.path.join(a.base, "level.dat")).get("Time", 0)
    sha = r.ligar(L.A, copia, props)
    txt = open(cl, errors="replace").read()
    m = re.search(r"Java is [^\n]*", txt)
    RES.update(jar_sha=sha, mundo_base=os.path.basename(a.base), time_base=t_base, java_linha=m.group(0)[:170] if m else None,
               java_exe=[os.path.realpath("/proc/%d/exe" % p) for p in r.pids_da(copia)], yml_sha=subprocess.run(
                   ["sha256sum", copia + "/hoshiestar.yml"], stdout=subprocess.PIPE, universal_newlines=True).stdout.split()[0])
    r.log("cenario %s rotulo %s: jar %s, mundo %s (Time %s); %s; java exe %s" % (a.cenario, rot, sha[:16], RES["mundo_base"], t_base, RES["java_linha"], RES["java_exe"]))
    t0 = time.time()
    bots = L.Bots(copia, logdir, sites.bot_posicoes())
    ok1 = bots.entrar(t0, 60)
    ok2 = bots.teleportar()
    r.log("bots entraram %s; nos sitios %s" % (ok1, ok2))
    time.sleep(45)
    ok_v = L.conferir_visao_jogo(copia, L.VIEW)
    RES.update(bots_entraram=ok1, bots_nos_sitios=ok2, visao_no_jogo=ok_v)
    parar_ja = False
    rc = 0
    try:
        # --- espera pelo estado estavel
        if COM_LOTES:
            ok, d = L.esperar_lotes(copia, 4, 300)
            RES["lotes_ok"] = ok
        time.sleep(30)
        regs, resumo = regioes()
        for g in regs:
            print("      " + nomes_da_regiao(g) + " " + g["texto"][:160], flush=True)
        t_e, d_e = estado()
        open(logdir + "/estado-base.txt", "w").write(t_e)
        RES["base"] = dict(regioes=[dict(id=g["id"], nome=nomes_da_regiao(g), chunks=g["chunks"], tiles=g["tiles"]) for g in regs],
                           elegiveis=d_e.get("elegiveis"), com_tile=d_e.get("com_tile"), tiles_fase=d_e.get("tiles_fase"),
                           tiles_validos=d_e.get("tiles_validos"), modo=d_e.get("modo"))
        r.log("BASE: %d regioes; elegiveis %s de %s com tile; tiles na fase %s de %s; modo efetivo %s" % (
            len(regs), d_e.get("elegiveis"), d_e.get("com_tile"), d_e.get("tiles_fase"), d_e.get("tiles_validos"), d_e.get("modo")))
        if COM_LOTES and (d_e.get("elegiveis") != 4 or d_e.get("tiles_fase") != 132):
            r.log("BOOT NAO VALE: esperava 4 regioes elegiveis e 132 tiles na fase (D-81); registrado, repetir o boot")
            RES["boot_valido"] = False
            rc = 5
        else:
            RES["boot_valido"] = True
            for nome in a.janelas.split(","):
                nome = nome.strip()
                if nome == "sem":
                    if a.jfr and "com" in a.janelas.split(","):
                        # linha de base do ganho SEM o JFR (o JFR 'profile' pesa varios ms por tick e entortaria a conta sem x com)
                        janela("sem0-" + rot, False, jfr=False)
                    janela("sem-" + rot, False, jfr=a.jfr)
                elif nome == "com":
                    janela("com-" + rot, True)
            resp("hoshie regioes teste parar", 2)
            t_f, d_f = estado()
            open(logdir + "/estado-final.txt", "w").write(t_f)
            RES["final"] = {k: d_f.get(k) for k in ("guardas_ilegal", "delegados", "portao", "falhas", "invariantes", "emergencias", "descartados",
                                                      "despejos", "mortas", "abortadas", "sujos_fase", "sem_conferencia", "descontadas", "escritas_fora",
                                                      "fases", "fases_vazias", "lotes", "tiles_lote", "elegiveis", "tiles_fase")}
            r.log("FINAL: %s" % RES["final"])
            r.cmd(copia, "hoshie paralelo motivos 12")
            time.sleep(4)
    finally:
        bots.sair()
        time.sleep(3)
        parar_ja = r.parar(copia, dumps_em=logdir)
        shutil.copyfile(cl, logdir + "/console.log")
        cr = os.listdir(copia + "/crash-reports") if os.path.isdir(copia + "/crash-reports") else []
        RES.update(parada_limpa=parar_ja, crash_reports=len(cr))
        r.log("fim do boot %s: parada limpa %s; crash-reports %d" % (rot, parar_ja, len(cr)))
        # JFR offline
        for w in RES["janelas"]:
            if w.get("jfr") and os.path.isfile(w["jfr"]):
                p = subprocess.run("jfr print --events jdk.ExecutionSample %s | python3 -I %s/jfr_paralelo.py" % (w["jfr"], AQUI), shell=True,
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
                w["jfr_resumo"] = p.stdout
                open(w["jfr"] + ".txt", "w").write(p.stdout)
                r.log("JFR resumo %s:\n%s" % (w["rotulo"], p.stdout[:900]))
        json.dump(RES, open(L.SAIDA + "/ganho-%s.json" % rot, "w"), indent=1, default=str)
    return rc if parar_ja else 7


if __name__ == "__main__":
    sys.exit(main())
