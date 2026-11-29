#!/usr/bin/env python3
"""Hoshiestar - passo 7: prepara o mundo base com varias regioes elegiveis (ver p7_sites.py).

  p7_prep.py gerar      boot 1: mundo plano novo, bots nos 8 sitios (chunks gerados), save-all, stop -> p7/mundo-gerado
  p7_prep.py varrer     (sem servidor) lista os tiles que nao sao da montagem nos chunks dos sitios -> p7/remover.txt
  p7_prep.py construir  boot 2: restaura mundo-gerado, modo sombra, tira os tiles estranhos (setblock ar), monta as 32
                        mini-bases, confere bloco a bloco, le 'estado' e 'motivos' ate haver 7 regioes elegiveis (ou
                        parar de melhorar), save-all, stop -> p7/mundo-base
Nunca usa kill; para com 'stop'. Nao imprime config da copia."""
import os
import re
import shutil
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7lib as L  # noqa: E402
import b_monta_paralelo as monta  # noqa: E402
r = L.r
sites = L.sites
P = L.P
COPIA = L.COPIA
TOOLS = "/home/user/Hoshiestar/tools"
ESPERADAS = 7


def libs():
    dst = COPIA + "/libraries"
    if not os.path.isdir(dst):
        shutil.copytree(L.S + "/degrauB/p6c/boot/copia/libraries", dst, symlinks=True)
        r.log("libraries copiadas de p6c/boot/copia (so leitura na origem)")


def mundo_plano():
    p = COPIA + "/server.properties"
    s = open(p).read()
    for k, v in (("level-type", "FLAT"), ("generator-settings", "2;7,2x3,2;1;"), ("spawn-monsters", "false"),
                 ("spawn-animals", "false"), ("spawn-npcs", "false"), ("allow-flight", "true")):
        if re.search(r"(?m)^%s=" % re.escape(k), s):
            s = re.sub(r"(?m)^%s=.*$" % re.escape(k), "%s=%s" % (k, v), s)
        else:
            s += "%s=%s\n" % (k, v)
    open(p, "w").write(s)


def varrer():
    sys.path.insert(0, TOOLS)
    import mundo_nbt as N
    mundo = os.environ.get("P7_BASE", P + "/mundo-gerado")
    pos = sites.posicoes()
    estranhos = []
    for s in sites.SITIOS:
        ch = sites.chunks_do_sitio(s, 6)
        for cx, cz, lv in N.todos_os_chunks(mundo, 0, lambda a, b: (a, b) in ch):
            for t in lv.get("TileEntities", []) or []:
                p = (t.get("x"), t.get("y"), t.get("z"))
                if p in pos:
                    continue
                estranhos.append((s[0], t.get("id"), p))
            # camada funda do AkashicBellow (y < 0, guardada em AkashicBellowDeepTiles): masmorras com spawner e bau
            for t in lv.get("AkashicBellowDeepTiles", []) or []:
                if "lichen" in str(t.get("id")):
                    continue
                estranhos.append((s[0], "fundo:" + str(t.get("id")), (t.get("x"), t.get("y"), t.get("z"))))
    with open(P + "/remover.txt", "w") as f:
        for nome, tid, p in estranhos:
            if "Rift" in str(tid):
                f.write("setblock %d %d %d minecraft:stone 0 replace\n" % p)
            f.write("setblock %d %d %d minecraft:air 0 replace\n" % p)
    por = {}
    for nome, tid, p in estranhos:
        por.setdefault((nome, tid), 0)
        por[(nome, tid)] += 1
    print("tiles estranhos nos chunks dos sitios: %d" % len(estranhos))
    for k, v in sorted(por.items()):
        print("   %s %s: %d" % (k[0], k[1], v))
    return 0


def esperar_marca(desde, marca, limite=300):
    return r.esperar_texto(COPIA + "/console.log", marca, desde=desde, limite=limite, passo=2)


def gerar():
    libs()
    if not os.path.isdir(COPIA + "/" + r.MUNDO):
        mundo_plano()
    base = os.environ.get("P7_BASE")
    if not base:
        base = P + "/mundo-vazio"
        if os.path.isdir(base):
            shutil.rmtree(base)
        os.makedirs(base)
    r.restaurar(COPIA, base)
    open(COPIA + "/hoshiestar.yml", "w").write(L.yml(paralelo=False))
    p = COPIA + "/server.properties"
    s = open(p).read()
    s = re.sub(r"(?m)^view-distance=.*$", "view-distance=5", s)
    open(p, "w").write(s)
    r.ligar(L.A, COPIA, [])
    t0 = time.time()
    time.sleep(20)
    r.regras(COPIA)
    b = L.Bots(COPIA, P, [(s[0], s[1], s[2]) for s in sites.SITIOS])
    b.entrar(t0, 30)
    b.teleportar()
    r.log("esperando 150 s para gerar os chunks em volta de cada bot")
    time.sleep(150)
    cl = COPIA + "/console.log"
    n = r.tamanho(cl)
    r.cmd(COPIA, "save-all")
    r.esperar_texto(cl, "Save complete", desde=n, limite=180, passo=2)
    b.sair()
    time.sleep(3)
    ok = r.parar(COPIA, dumps_em=P)
    r.guardar(COPIA, os.environ.get("P7_OUT", P + "/mundo-gerado"))
    shutil.copyfile(cl, P + "/gerar-console.log")
    r.log("mundo gerado guardado; parada limpa: %s" % ok)
    return 0 if ok else 1


def construir():
    libs()
    L.preparar_copia(os.environ.get("P7_BASE", P + "/mundo-gerado"), L.yml(modo="sombra", aquecimento=100, sinal=200), view=4)
    r.ligar(L.A, COPIA, [])
    t0 = time.time()
    cl = COPIA + "/console.log"
    time.sleep(20)
    r.regras(COPIA)
    b = L.Bots(COPIA, P, [(s[0], s[1], s[2]) for s in sites.SITIOS])
    b.entrar(t0, 30)
    b.teleportar()
    time.sleep(30)
    # 1) tiles estranhos (varrer)
    cmds = [l.strip() for l in open(P + "/remover.txt") if l.strip()]
    r.log("removendo %d tile(s) estranho(s) com setblock ar" % len(cmds))
    n = r.tamanho(cl)
    monta.enviar(COPIA, cmds + ["say p7-remover-fim"])
    esperar_marca(n, "p7-remover-fim")
    # 2) montagem
    m = sites.montagem()
    n = r.tamanho(cl)
    monta.enviar(COPIA, m.cmds + ["say p7-monta-fim"])
    if not esperar_marca(n, "p7-monta-fim", 600):
        r.log("ERRO: montagem sem resposta")
        return 1
    n = r.tamanho(cl)
    monta.enviar(COPIA, ["testforblock %d %d %d %s" % c for c in m.conferir] + ["say p7-confere-fim"], lote=60, pausa=0.5)
    esperar_marca(n, "p7-confere-fim", 600)
    txt = L.lido_desde(cl, n)
    ok = txt.count("Successfully found the block")
    fora = txt.count("outside of the world")
    r.log("conferencia: %d de %d blocos achados; 'outside of the world': %d" % (ok, len(m.conferir), fora))
    # 3) elegibilidade
    melhor = 0
    for rodada in range(8):
        time.sleep(30)
        t, d = L.estado(COPIA)
        L.mostrar(t, ("ultimo tick",))
        n = r.tamanho(cl)
        r.cmd(COPIA, "hoshie paralelo motivos 20")
        time.sleep(5)
        mot = L.lido_desde(cl, n)
        achados = []
        for l in mot.splitlines():
            if "motivo" in l.lower() or "regiao" in l.lower() or "exemplo" in l.lower() or "  " in l:
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
            for mm in []:
                achados.append(tuple(int(x) for x in mm.groups()))
        eleg = d.get("elegiveis", 0)
        r.log("rodada %d: regioes elegiveis %s de %s com tile" % (rodada, eleg, d.get("com_tile")))
        melhor = max(melhor, eleg)
        if eleg >= ESPERADAS:
            break
        if not achados:
            break
        pos = sites.posicoes()
        cs = ["setblock %d %d %d minecraft:air 0 replace" % p for p in achados if p not in pos]
        r.log("tiles de exemplo dos motivos (removidos agora): %d" % len(cs))
        n = r.tamanho(cl)
        monta.enviar(COPIA, cs + ["say p7-rodada-fim"])
        esperar_marca(n, "p7-rodada-fim", 120)
    n = r.tamanho(cl)
    r.cmd(COPIA, "save-all")
    r.esperar_texto(cl, "Save complete", desde=n, limite=180, passo=2)
    b.sair()
    time.sleep(3)
    okp = r.parar(COPIA, dumps_em=P)
    r.guardar(COPIA, P + "/mundo-base")
    shutil.copyfile(cl, P + "/construir-console.log")
    r.log("mundo-base guardado; melhor numero de regioes elegiveis: %d (esperado %d); parada limpa: %s" % (melhor, ESPERADAS, okp))
    return 0 if okp and melhor >= ESPERADAS else 2


if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in ("gerar", "varrer", "construir"):
        sys.exit(__doc__)
    sys.exit({"gerar": gerar, "varrer": varrer, "construir": construir}[sys.argv[1]]())
