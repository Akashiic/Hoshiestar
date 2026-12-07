#!/usr/bin/env python3
"""Hoshiestar - executor dos BLOCOS do teste 8 (24 h somadas em blocos no mesmo mundo; decisao 53).

O container e reiniciado pelo ambiente (uma amostra: ~4h22 de vida), entao nao ha 24 h seguidas. Este executor soma 24 h de servidor em blocos
de poucas horas, todos no MESMO mundo: cada bloco comeca de um snapshot do mundo parado do bloco anterior.

  p9_blocos.bash <raiz> --copia C --jar J --alvo-h 24 --bloco-h 3 --bloco-min-h 1 --intervalo 30m --vida-h 4.25 --sobra-min 40 \\
        --bloco-inicial <pasta do bloco 1>:<horas>:<snapshot>

Estado em <raiz>/blocos.json; rodar o MESMO comando de novo retoma de onde parou. Cada bloco roda o p8_24h.py em modo --bloco-de, numa pasta nova
<raiz>/bloco-NN. Laco: soma as horas; restaura o snapshot do ultimo bloco bom em <copia>/world-test (se houver JVM da copia viva, e erro: para e
registra; NUNCA kill); guarda do uptime do container (/proc/uptime): bloco cheio, encurtado, espera (confere a cada 5 min) ou "estimativa errada";
roda o driver e espera; le o resultado:
  limpo   = chegou ao fim pedido, 'stop' limpo, snapshot guardado: soma as horas e vira o ultimo bloco bom;
  cortado = servidor morto/container reiniciado/pedido do operador: nao soma; o proximo recomeca do mesmo snapshot;
  falhou  = foi ate o fim (ou parou limpo por disco/log) mas um criterio falhou: registra, soma as horas e PARA para o coordenador julgar
            (rodar de novo com --aceitar-falha NN depois de julgar).
Arquivos: <raiz>/blocos.json, progresso.txt, batimento (a hora, a cada minuto), eventos.log (e executor.log = saida do processo), executor.lock, PARAR (crie para parar entre blocos),
resumo-blocos.txt (no fim). Saidas: 0 terminou (ou PARAR), 2 erro (ex.: JVM da copia viva), 3 bloco com falha para julgar, 4 cortes demais seguidos.

Nao liga servidor por conta propria alem do que o driver faz; nunca usa kill; nunca imprime valor de config da copia."""
import argparse
import fcntl
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import traceback

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
import b_roteiro_paralelo as r  # noqa: E402
import p8_24h as P8  # noqa: E402
import p8_carga as CG  # noqa: E402

FRASE_FIXA = "blocos nao mostram uma JVM viva por 24 h: heap, threads, fds e contadores recomecam a cada boot"
ESTADOS_ABERTOS = ("preparando", "rodando")
ESTADOS_FINAIS = ("limpo", "cortado", "falhou")

# ------------------------------------------------------------------------------------------------- partes puras (testadas)


def decidir_guarda(uptime_s, bloco_s, sobra_s, vida_s, minimo_s, tolerancia_s=1800):
    """Guarda do uptime do container. Devolve dict(acao, duracao_s, vida_s, motivo); acao em 'cheio', 'encurtado', 'espera', 'estimativa_errada'.
      cheio:            uptime + bloco + sobra <= vida;
      encurtado:        o que sobra da vida (vida - uptime - sobra), arredondado para baixo em minutos, se >= `minimo_s`;
      estimativa_errada: uptime > vida + tolerancia: a vida estimada estava errada; nova vida = uptime + bloco + sobra; roda o bloco cheio;
      espera:           senao (o container deve reiniciar; confere de novo em 5 min)."""
    if uptime_s + bloco_s + sobra_s <= vida_s:
        return dict(acao="cheio", duracao_s=int(bloco_s), vida_s=vida_s, motivo="uptime %.0f s + bloco %.0f s + sobra %.0f s <= vida %.0f s" % (uptime_s, bloco_s, sobra_s, vida_s))
    cabe = int((vida_s - uptime_s - sobra_s) // 60 * 60)
    if cabe >= minimo_s:
        return dict(acao="encurtado", duracao_s=min(cabe, int(bloco_s)), vida_s=vida_s,
                    motivo="o bloco cheio nao cabe; cabem %d s (>= minimo %d s)" % (cabe, minimo_s))
    if uptime_s > vida_s + tolerancia_s:
        nova = uptime_s + bloco_s + sobra_s
        return dict(acao="estimativa_errada", duracao_s=int(bloco_s), vida_s=nova,
                    motivo="uptime %.0f s passou da vida estimada %.0f s + %d s: a estimativa estava errada; vida estimada passa a %.0f s" % (uptime_s, vida_s, tolerancia_s, nova))
    return dict(acao="espera", duracao_s=None, vida_s=vida_s,
                motivo="nao cabe nem o bloco minimo (cabem %d s, minimo %d s); espero o container reiniciar" % (max(cabe, 0), minimo_s))


def ler_uptime_s(caminho="/proc/uptime"):
    return float(open(caminho).read().split()[0])


def parse_bloco_inicial(txt):
    """'<pasta>:<horas>:<snapshot>' -> (pasta, horas, snapshot). So separa pelos DOIS ultimos ':' (a pasta pode ter ':')."""
    partes = txt.rsplit(":", 2)
    if len(partes) != 3 or not partes[0] or not partes[2]:
        raise ValueError("--bloco-inicial precisa de <pasta>:<horas>:<snapshot>; recebi %r" % txt)
    return partes[0], float(partes[1]), partes[2]


def snapshot_completo(snap):
    """Snapshot de um bloco: a pasta com world-test/level.dat e o marcador COMPLETO (ou, para o snapshot do bloco 1 feito a mao, so o mundo)."""
    return bool(snap) and os.path.isfile(snap + "/" + r.MUNDO + "/level.dat")


def classificar_pasta(pasta):
    """Resultado de um bloco a partir da pasta de saida do driver: (estado, info). estado em limpo, cortado, falhou ou 'incompleto' (o driver nao
    chegou ao fim; ainda roda ou foi cortado). 'limpo' sem snapshot completo vira 'falhou'."""
    caminho = pasta + "/" + P8.NOME_ESTADO
    if not os.path.isfile(caminho):
        return "incompleto", dict(motivo="sem estado.json")
    try:
        est = json.load(open(caminho))
    except ValueError:
        return "incompleto", dict(motivo="estado.json ilegivel")
    b = est.get("bloco") or {}
    if est.get("fase") != "fim" or b.get("estado") not in ESTADOS_FINAIS:
        return "incompleto", dict(motivo="fase %s" % est.get("fase"))
    info = dict(estado=b["estado"], motivo=b.get("motivo"), horas=est.get("horas_servidor_bloco"), snapshot=est.get("snapshot"),
                motivo_fim=est.get("motivo_fim"))
    if info["estado"] == "limpo" and (not snapshot_completo(info["snapshot"]) or not os.path.isfile(info["snapshot"] + "/COMPLETO") or info["horas"] is None):
        info.update(estado="falhou", motivo="o bloco se disse limpo mas falta o snapshot completo ou as horas de servidor")
    return info["estado"], info


def ler_criterios(texto):
    """Linhas de criterio de um resumo.txt do driver -> [(nome, 'PASSOU'|'FALHOU'|'INFORMATIVO', detalhe)]."""
    out = []
    for l in texto.splitlines():
        m = re.match(r"^(\S.*?)\s+(PASSOU|FALHOU|INFORMATIVO)  (.*)$", l)
        if m:
            out.append((m.group(1), m.group(2), m.group(3)))
    return out


def cmdline_e_do_driver(cmdline, pasta):
    """True se a linha de comando (bytes, separada por \\0) e a de um p8_24h.py DESTA pasta de bloco. Um pid reaproveitado por outro processo (ou por
    um driver de outra pasta) nao conta como o driver vivo."""
    args = cmdline.split(b"\0")
    alvo = os.path.abspath(pasta).encode()
    return any(a.endswith(b"p8_24h.py") for a in args) and any(os.path.abspath(a.decode(errors="replace")).encode() == alvo for a in args[1:] if a)


def resolver_caminhos(a, base):
    """O .bash faz `cd /` antes de destacar: caminhos relativos de --copia, --jar e --bloco-inicial valem a partir da pasta onde o comando foi
    dado (`base`, vinda de P9_CWD), nao de `/`. Altera `a` (argparse.Namespace) e o devolve."""
    for k in ("copia", "jar"):
        v = getattr(a, k, None)
        if v:
            setattr(a, k, os.path.abspath(os.path.join(base, v)))
    if getattr(a, "bloco_inicial", None):
        partes = a.bloco_inicial.rsplit(":", 2)
        if len(partes) == 3:
            a.bloco_inicial = "%s:%s:%s" % (os.path.abspath(os.path.join(base, partes[0])), partes[1], os.path.abspath(os.path.join(base, partes[2])))
    return a


def carvao_de(mapa):
    return (mapa or {}).get(CG.CARVAO, 0) + (mapa or {}).get(CG.CARVAO_V, 0)


def lido(pasta):
    """Tudo que o resumo final le de uma pasta de bloco: (estado, serie, fotos, texto do resumo)."""
    def j(c, padrao):
        try:
            return json.load(open(pasta + "/" + c))
        except (OSError, ValueError):
            return padrao
    est = j(P8.NOME_ESTADO, {})
    try:
        txt = open(pasta + "/resumo.txt", errors="replace").read()
    except OSError:
        txt = ""
    return est, P8.ler_jsonl(pasta + "/series.jsonl"), P8.ler_jsonl(pasta + "/fotos/fotos.jsonl"), txt


def inclinacao_do_heap(serie):
    """MiB/h do heap vivo depois de GC, nos pontos do bloco (como o resumo do driver: sem os 2 primeiros se ha 6 ou mais). (inclinacao ou None, pontos)."""
    pts = [(p["decorrido_s"] / 3600.0, p["memoria"]["vivos_bytes"] / 2 ** 20) for p in serie if P8.ponto_heap_valido(p)]      # Hoshiestar: sem as leituras invalidas
    if len(pts) >= 6:
        pts = pts[2:]
    return P8.inclinacao([x for x, _ in pts], [y for _, y in pts]), len(pts)


def hora_do_progresso_mais_nova(caminho, linha_hora_nova):
    """True se vale gravar: o arquivo nao existe, esta ilegivel, ou a hora dele ('hora: AAAA-MM-DD HH:MM:SS', texto que ordena como data)
    e menor ou igual a nova."""
    try:
        with open(caminho, errors="replace") as f:
            antiga = f.readline().strip()
    except OSError:
        return True
    if not antiga.startswith("hora: ") or not linha_hora_nova.startswith("hora: "):
        return True
    return linha_hora_nova.strip() >= antiga


def heap_invalidos(serie):
    """Quantas leituras de heap da serie foram marcadas invalidas (valida = False): GC pulado ou regioes jovens que nao cairam."""
    return sum(1 for p in serie if (p.get("memoria") or {}).get("valida") is False)


def horas_continuas(b, serie):
    """Horas de servidor seguidas de um bloco: as horas gravadas (limpo/falhou) ou, no cortado, ate a ultima foto (limite inferior)."""
    if b.get("horas") is not None:
        return float(b["horas"]), "gravadas"
    if serie:
        return max(p.get("decorrido_s", 0) for p in serie) / 3600.0, "ate a ultima foto (cortado)"
    return 0.0, "sem fotos"


def somar_horas(blocos):
    """Horas somadas: blocos limpos e blocos com falha (a falha soma desde o fim do bloco, como a especificacao pede; o executor para ate o
    coordenador aceitar). Bloco com falha sem horas gravadas (ex.: queda da JVM) soma 0."""
    return sum(float(b.get("horas") or 0) for b in blocos if b.get("estado") in ("limpo", "falhou"))


def snapshot_de_partida(b):
    """O snapshot do bloco serve para restaurar: mundo com level.dat E o marcador COMPLETO (gravado so com 'stop' limpo, depois da copia).
    Excecao: o bloco inicial (snapshot feito a mao, sem COMPLETO). Hoshiestar: snapshot sem COMPLETO pode ter sido copiado com a JVM viva."""
    snap = b.get("snapshot")
    return snapshot_completo(snap) and (bool(b.get("inicial")) or os.path.isfile(snap + "/COMPLETO"))


def ultimo_bom(blocos):
    """Ultimo bloco (na ordem) que serve de ponto de partida: limpo, ou com falha ja aceita, e com snapshot COMPLETO (bloco aceito sem snapshot
    COMPLETO soma as horas mas nunca vira ponto de partida)."""
    for b in reversed(blocos):
        if (b.get("estado") == "limpo" or (b.get("estado") == "falhou" and b.get("aceito"))) and snapshot_de_partida(b):
            return b
    return None


def resumo_final(blocos, vidas=None, alvo_h=None):
    """Texto do resumo-blocos.txt a partir da lista de blocos do blocos.json (le a pasta de cada um)."""
    L_ = []
    dados = []
    for b in blocos:
        est, serie, fotos, txt = lido(b["pasta"]) if os.path.isdir(b.get("pasta", "")) else ({}, [], [], "")
        dados.append((b, est, serie, fotos, txt))
    limpas = [b for b in blocos if b.get("estado") == "limpo"]
    falhos = [b for b in blocos if b.get("estado") == "falhou"]
    cortados = [b for b in blocos if b.get("estado") == "cortado"]
    h_limpas = sum(float(b.get("horas") or 0) for b in limpas)
    h_falhos = sum(float(b.get("horas") or 0) for b in falhos)
    L_.append("TESTE 8 EM BLOCOS (24 h somadas no mesmo mundo; carga sintetica: indicacao, nao producao)")
    L_.append("horas limpas: %.2f h%s; blocos com falha: %d (%.2f h); blocos cortados (nao somam): %d; blocos limpos: %d" % (
        h_limpas, " de %.2f h pedidas" % alvo_h if alvo_h else "", len(falhos), h_falhos, len(cortados), len(limpas)))
    L_.append("")
    L_.append("BLOCOS")
    for b in blocos:
        L_.append("  %s  %-8s %6s h  %s%s" % (b.get("nome") or b.get("pasta"), b.get("estado"), ("%.2f" % float(b["horas"])) if b.get("horas") is not None else "-",
                                           b.get("pasta"), ("  [%s]" % b["motivo"]) if b.get("motivo") else ""))
    # criterios por bloco, lidos dos resumos de cada bloco
    L_.append("")
    L_.append("CRITERIOS POR BLOCO (lidos do resumo.txt de cada bloco; colunas bNN = bloco-NN; P = passou, F = falhou, i = informativo, - = sem a linha)")
    por_bloco = [dict((n, st) for n, st, _ in ler_criterios(txt)) for (_, _, _, _, txt) in dados]
    nomes = []
    for d in por_bloco:
        for n in d:
            if n not in nomes:
                nomes.append(n)
    cod = {"PASSOU": "P", "FALHOU": "F", "INFORMATIVO": "i"}
    L_.append("  %-40s %s" % ("criterio", " ".join("%-6s" % ("b%02d" % (b.get("n") or 0)) for b in blocos)))
    for n in nomes:
        L_.append("  %-40s %s" % (n[:40], " ".join("%-6s" % cod.get(d.get(n), "-") for d in por_bloco)))
    # continuidade, bloco a bloco
    L_.append("")
    L_.append("CADEIA DE CONTINUIDADE (t0 do bloco contra o mundo parado do bloco anterior)")
    cadeia_ok = True
    for b, est, serie, fotos, txt in dados:
        if b.get("inicial"):
            L_.append("  %s: bloco inicial (sem bloco anterior)" % b.get("nome"))
            continue
        c = est.get("continuidade")
        if c is None:
            L_.append("  %s: %s sem conferencia de continuidade" % (b.get("nome"), b.get("estado")))
            if b.get("estado") != "cortado":
                cadeia_ok = False
            continue
        if not c["ok"] and b.get("estado") != "cortado":
            cadeia_ok = False
        L_.append("  %s <- %s: %s  (%s)" % (b.get("nome"), os.path.basename(str(c.get("bloco_anterior"))), "PASSOU" if c["ok"] else "FALHOU",
                                          "; ".join("%s %s" % (n, "igual" if o else "DIFERENTE") for n, o, _ in c["itens"])))
    L_.append("  cadeia dos blocos que valem: %s" % ("PASSOU" if cadeia_ok else "FALHOU"))
    # series entre os blocos que valem (limpo, falhou; o cortado foi descartado)
    validos = [(b, est, serie, [f for f in fotos if f.get("rot") != "religar"]) for b, est, serie, fotos, _ in dados if b.get("estado") in ("limpo", "falhou")]
    L_.append("")
    L_.append("SERIES ENTRE OS BLOCOS (so blocos limpos e com falha; fotos 'religar' fora)")
    pontos_ctl, pontos_carga = [], []
    for b, est, serie, fotos in validos:
        for f in fotos:
            if f.get("ctl_mapa") is not None:
                pontos_ctl.append(("%s/%s" % (b.get("nome"), f.get("rot")), carvao_de(f["ctl_mapa"])))
            if f.get("carga_mapa") is not None:
                pontos_carga.append(("%s/%s" % (b.get("nome"), f.get("rot")), carvao_de(f["carga_mapa"])))

    def so_cai(pts):
        return all(b_[1] <= a_[1] for a_, b_ in zip(pts, pts[1:]))
    L_.append("  carvao so cai, controle:  %s  %s" % ("PASSOU" if so_cai(pontos_ctl) else "FALHOU", [v for _, v in pontos_ctl]))
    L_.append("  carvao so cai, carga:     %s  %s" % ("PASSOU" if so_cai(pontos_carga) else "FALHOU", [v for _, v in pontos_carga]))
    livros = sorted(set(f.get("livro") for _, _, _, fs in validos for f in fs if f.get("livro") is not None))
    sem_livro = [(b.get("nome"), f.get("rot")) for b, _, _, fs in validos for f in fs if f.get("livro") is None]
    L_.append("  livro-caixa constante em todos os blocos: %s  valores distintos %s; fotos sem leitura %s" % (
        "PASSOU" if len(livros) == 1 and not sem_livro else "FALHOU", livros, sem_livro or "nenhuma"))
    tiles = sorted(set(f["sitios_tiles"] for _, _, _, fs in validos for f in fs if "sitios_tiles" in f))
    L_.append("  itens em tiles dos sitios iguais em todos os blocos: %s  valores distintos %s" % ("PASSOU" if len(tiles) == 1 else "FALHOU", tiles))
    # conjunto elegivel, heap, janela
    L_.append("")
    L_.append("CONJUNTO ELEGIVEL POR BLOCO (elegiveis, com tile, lotes, tiles em lote; esperado 4, 4, 132 lotes)")
    for b, est, serie, fotos, txt in dados:
        ini = est.get("inicio") or {}
        conf = est.get("conjunto_elegivel")
        L_.append("  %s: %s, %s, %s, %s  -> %s" % (b.get("nome"), ini.get("elegiveis"), ini.get("com_tile"), ini.get("lotes"), ini.get("tiles_lote"),
                                                  "sem registro" if conf is None else ("ok" if conf.get("ok") else "DIFERENTE")))
    L_.append("")
    L_.append("INCLINACAO DO HEAP POR BLOCO (vivos depois de GC; MiB/h; so informativo, o criterio de vazamento esta no resumo de cada bloco)")
    for b, est, serie, fotos, txt in dados:
        sl, n = inclinacao_do_heap(serie)
        inval = heap_invalidos(serie)       # Hoshiestar (passo 2 do C): o agregador agora conta as leituras invalidas que deixou de fora
        L_.append("  %s: %s (%d pontos%s)" % (b.get("nome"), "%.1f MiB/h" % sl if sl is not None else "pontos insuficientes", n,
                                              "; %d leitura(s) invalida(s) fora da conta" % inval if inval else ""))
    melhor = max(((horas_continuas(b, serie), b.get("nome")) for b, est, serie, fotos, txt in dados), default=((0.0, ""), ""), key=lambda x: x[0][0])
    L_.append("")
    L_.append("MAIOR JANELA CONTINUA: %.2f h (%s; bloco %s)" % (melhor[0][0], melhor[0][1], melhor[1]))
    if vidas:
        L_.append("")
        L_.append("AMOSTRAS DA VIDA DO CONTAINER (boot ate o ultimo batimento antes do boot seguinte; limite inferior)")
        for v in vidas:
            L_.append("  boot %s; ultimo batimento %s; vida >= %s h" % (v.get("boot_anterior"), v.get("ultimo_batimento"), v.get("vida_h")))
    L_.append("")
    L_.append(FRASE_FIXA)
    return "\n".join(L_) + "\n"


# ------------------------------------------------------------------------------------------------- o que toca o sistema (trocado nos testes)


class Ops:
    """Tudo que o executor faz fora do proprio estado: ler uptime, dormir, restaurar, lancar e vigiar o driver, ver a JVM da copia."""

    def __init__(self):
        self._proc = None

    def uptime(self):
        return ler_uptime_s()

    def agora(self):
        return time.time()

    def dormir(self, s):
        time.sleep(s)

    def jvm_viva(self, copia):
        return r.pids_da(copia)

    def restaurar(self, copia, snap):
        """Apaga world-test* da copia e copia o mundo do snapshot (symlinks preservados). O snapshot nao e tocado."""
        r.restaurar(copia, snap + "/" + r.MUNDO)

    def lancar(self, pasta, argv):
        os.makedirs(pasta, exist_ok=True)
        self._proc = subprocess.Popen(argv, stdout=open(pasta + "/driver.log", "a"), stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, cwd="/",
                                      start_new_session=True)

    def vivo(self, pasta):
        if self._proc is not None and self._proc.poll() is None:
            return True
        try:
            pid = int(open(pasta + "/driver.pid").read().split()[0])
            return cmdline_e_do_driver(open("/proc/%d/cmdline" % pid, "rb").read(), pasta)
        except (OSError, ValueError, IndexError):
            return False


class ErroExecutor(Exception):
    def __init__(self, msg, rc=2):
        Exception.__init__(self, msg)
        self.rc = rc


class Executor:
    def __init__(self, A, ops=None):
        """A: dict com raiz, copia, jar, alvo_h, bloco_h, bloco_min_h, intervalo, vida_h, sobra_min, bloco_inicial (ou None), aceitar_falha (lista),
        max_cortados, driver_extra (lista de argumentos repassados ao p8_24h.py)."""
        self.A = A
        self.ops = ops or Ops()
        self.raiz = os.path.abspath(A["raiz"])
        os.makedirs(self.raiz, exist_ok=True)
        self.caminho = self.raiz + "/blocos.json"
        self.etapa = "iniciando"
        self._parar_bt = threading.Event()
        if os.path.isfile(self.caminho):
            self.est = json.load(open(self.caminho))
        else:
            self.est = dict(versao=1, criado=time.time(), blocos=[], vidas=[], vida_h_efetiva=A["vida_h"], boot_visto=None, erro=None)

    # ---------------------------------------------------------------------- log, estado, progresso
    def log(self, msg):
        linha = "[%s] %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg)
        print(linha, flush=True)
        try:
            with open(self.raiz + "/eventos.log", "a") as f:
                f.write(linha + "\n")
        except OSError:
            pass

    def salvar(self):
        P8.escrever_atomico(self.caminho, json.dumps(self.est, indent=1, sort_keys=True, default=str))
        self.progresso()

    def progresso(self):
        e = self.est
        atual = next((b for b in e["blocos"] if b.get("estado") in ESTADOS_ABERTOS), None)
        L_ = ["hora: %s" % time.strftime("%Y-%m-%d %H:%M:%S"),
              "horas somadas: %.2f h de %s h (limpas %.2f h)" % (somar_horas(e["blocos"]), self.A["alvo_h"],
                                                                sum(float(b.get("horas") or 0) for b in e["blocos"] if b.get("estado") == "limpo")),
              "bloco atual: %s; etapa: %s" % ((atual or {}).get("nome", "nenhum"), self.etapa),
              "vida estimada do container: %.2f h" % e.get("vida_h_efetiva", self.A["vida_h"]),
              "blocos:"]
        for b in e["blocos"]:
            L_.append("  %s  %-10s %6s h  %s" % (b.get("nome"), b.get("estado"), ("%.2f" % float(b["horas"])) if b.get("horas") is not None else "-",
                                               b.get("motivo") or ""))
        L_.append("amostras de vida do container (boot ate o ultimo batimento antes do boot seguinte):")
        for v in e.get("vidas", []):
            L_.append("  %s -> %s: >= %s h" % (v.get("boot_anterior"), v.get("ultimo_batimento"), v.get("vida_h")))
        if e.get("erro"):
            L_.append("ERRO: %s" % e["erro"])
        try:
            # Hoshiestar (passo 2 do C): progresso.txt nao volta no tempo (um executor/driver antigo, ainda vivo, nao regrava hora mais velha)
            caminho = self.raiz + "/progresso.txt"
            if not hora_do_progresso_mais_nova(caminho, L_[0]):
                return
            P8.escrever_atomico(caminho, "\n".join(L_) + "\n")
        except OSError:
            pass

    def batimento_uma_vez(self):
        """Grava a hora em <raiz>/batimento. Melhor esforco: um erro de disco aqui nao derruba o executor (a thread do batimento e a linha principal
        chamam isto; os temporarios de escrever_atomico tem nome por thread)."""
        try:
            P8.escrever_atomico(self.raiz + "/batimento", "%.0f %s\n" % (self.ops.agora(), time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(self.ops.agora()))))
        except OSError as e:
            try:
                self.log("aviso: nao gravei o batimento: %r" % (e,))
            except Exception:  # noqa: BLE001
                pass

    def _batedor(self):
        while not self._parar_bt.wait(60):
            try:
                self.batimento_uma_vez()
                self.progresso()
            except Exception:  # noqa: BLE001
                pass

    # ---------------------------------------------------------------------- amostra da vida do container
    def registrar_vida(self):
        """Hora do boot do container (agora - uptime) e o ultimo batimento antes dela. Se o boot mudou desde a ultima vez, e uma amostra da vida do
        container anterior (do boot dele ate o ultimo batimento): limite inferior."""
        agora = self.ops.agora()
        boot = agora - self.ops.uptime()
        try:
            hb = float(open(self.raiz + "/batimento").read().split()[0])
        except (OSError, ValueError, IndexError):
            hb = None
        fmt = lambda t: time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(t))  # noqa: E731
        hb_antes = hb if (hb is not None and hb < boot) else None            # so vale como "antes do boot" o batimento anterior a ele
        self.log("container: boot em %s (agora - uptime); ultimo batimento antes dele: %s" % (
            fmt(boot), fmt(hb_antes) if hb_antes else "nenhum" if hb is None else "nenhum (o ultimo batimento, %s, e posterior ao boot: mesmo container)" % fmt(hb)))
        antes = self.est.get("boot_visto")
        if antes is not None and abs(boot - antes) > 120 and hb is not None and hb > antes:
            v = dict(boot_anterior=fmt(antes), ultimo_batimento=fmt(hb), vida_h=round((hb - antes) / 3600.0, 2))
            self.est.setdefault("vidas", []).append(v)
            self.log("AMOSTRA DA VIDA DO CONTAINER: boot %s, ultimo batimento %s: vida >= %.2f h" % (v["boot_anterior"], v["ultimo_batimento"], v["vida_h"]))
        if antes is None or abs(boot - antes) > 120:
            self.est["boot_visto"] = boot
        self.batimento_uma_vez()
        self.salvar()

    # ---------------------------------------------------------------------- blocos
    def registrar_bloco_inicial(self):
        bi = self.A.get("bloco_inicial")
        if not bi or any(b.get("inicial") for b in self.est["blocos"]):
            return
        pasta, horas, snap = parse_bloco_inicial(bi)
        pasta, snap = os.path.abspath(pasta), os.path.abspath(snap)
        if not snapshot_completo(snap):
            raise ErroExecutor("o snapshot do bloco inicial (%s) nao tem %s/level.dat" % (snap, r.MUNDO))
        self.est["blocos"].insert(0, dict(n=1, nome="bloco-01", pasta=pasta, estado="limpo", horas=horas, snapshot=snap, inicial=True,
                                          motivo="bloco 1 ja feito (registrado por --bloco-inicial)"))
        self.log("bloco inicial registrado: %s; %.2f h; snapshot %s" % (pasta, horas, snap))
        self.salvar()

    def aceitar_falhas(self):
        for n in self.A.get("aceitar_falha") or []:
            b = next((b for b in self.est["blocos"] if b.get("n") == n), None)
            if b is None or b.get("estado") != "falhou":
                raise ErroExecutor("--aceitar-falha %s: nao ha bloco com falha com esse numero" % n)
            if not b.get("aceito"):
                b["aceito"] = True
                self.log("bloco %s com falha ACEITO pelo coordenador (as horas somam; %s)" % (
                    b["nome"], "o snapshot vale" if snapshot_de_partida(b) else "SEM snapshot COMPLETO: nao vira ponto de partida"))
        self.salvar()

    def argv_driver(self, b, ref):
        A = self.A
        argv = [sys.executable, "-u", AQUI + "/p8_24h.py", b["pasta"], "--jar", os.path.abspath(A["jar"]), "--copia", os.path.abspath(A["copia"]),
                "--bloco-de", ref["pasta"], "--duracao", "%ds" % b["duracao_pedida_s"], "--intervalo", A["intervalo"]]
        return argv + list(A.get("driver_extra") or [])

    def checar_sem_jvm(self):
        vivas = self.ops.jvm_viva(self.A["copia"])
        if vivas:
            raise ErroExecutor("ha JVM viva da copia (pid %s): nao restauro o mundo por cima; nao uso kill. Pare-a com 'stop' e rode de novo." % list(vivas))

    def decidir_e_esperar(self, bloco_s):
        """A guarda do uptime. Devolve a duracao (s) do bloco; espera em passos de 5 min enquanto nao cabe nem o bloco minimo."""
        A = self.A
        sobra_s, minimo_s = A["sobra_min"] * 60, A["bloco_min_h"] * 3600
        minimo_s = min(minimo_s, bloco_s)
        while True:
            if os.path.exists(self.raiz + "/PARAR"):
                raise ErroExecutor("arquivo PARAR (durante a espera pelo uptime)", rc=0)
            up = self.ops.uptime()
            vida_s = self.est.get("vida_h_efetiva", A["vida_h"]) * 3600
            d = decidir_guarda(up, bloco_s, sobra_s, vida_s, minimo_s)
            self.log("GUARDA DO UPTIME: uptime %.2f h; vida estimada %.2f h; decisao: %s%s (%s)" % (
                up / 3600.0, vida_s / 3600.0, d["acao"], (" %.2f h" % (d["duracao_s"] / 3600.0)) if d["duracao_s"] else "", d["motivo"]))
            if d["acao"] == "espera":
                self.etapa = "esperando o container reiniciar (uptime %.2f h)" % (up / 3600.0)
                self.progresso()
                self.ops.dormir(300)
                self.registrar_vida()
                continue
            if d["acao"] == "estimativa_errada":
                self.est["vida_h_efetiva"] = d["vida_s"] / 3600.0
                self.est.setdefault("estimativas_erradas", []).append(dict(hora=time.strftime("%Y-%m-%d %H:%M:%S"), uptime_h=round(up / 3600.0, 2), nova_vida_h=round(d["vida_s"] / 3600.0, 2)))
                self.salvar()
            return d["duracao_s"]

    def iniciar_bloco(self):
        """Passos 2 a 4: restaura o snapshot do ultimo bloco bom, a guarda do uptime e o lancamento do driver. Devolve o bloco (estado 'rodando')."""
        e = self.est
        ref = ultimo_bom(e["blocos"])
        if ref is None:
            raise ErroExecutor("nao ha bloco bom com snapshot para partir (use --bloco-inicial)")
        aberto = next((b for b in e["blocos"] if b.get("estado") == "preparando"), None)
        restante_s = max(0.0, (self.A["alvo_h"] - somar_horas(e["blocos"])) * 3600)
        bloco_s = min(self.A["bloco_h"] * 3600, restante_s)
        if aberto is None:
            n = max([b.get("n", 0) for b in e["blocos"]] + [0]) + 1
            aberto = dict(n=n, nome="bloco-%02d" % n, pasta=self.raiz + "/bloco-%02d" % n, estado="preparando", base=ref["nome"], horas=None)
            e["blocos"].append(aberto)
            self.salvar()
        self.etapa = "%s: restaurando o snapshot de %s" % (aberto["nome"], ref["nome"])
        self.salvar()
        self.checar_sem_jvm()
        self.log("%s: restauro %s/%s do snapshot de %s (%s)" % (aberto["nome"], self.A["copia"], r.MUNDO, ref["nome"], ref["snapshot"]))
        if not snapshot_de_partida(ref):              # Hoshiestar: segunda conferencia, logo antes de apagar o mundo da copia
            raise ErroExecutor("o snapshot de %s (%s) nao esta COMPLETO; nao restauro" % (ref["nome"], ref["snapshot"]))
        self.ops.restaurar(self.A["copia"], ref["snapshot"])
        self.etapa = "%s: guarda do uptime" % aberto["nome"]
        dur = self.decidir_e_esperar(bloco_s)
        aberto.update(estado="rodando", duracao_pedida_s=int(dur), de=ref["pasta"], t_inicio=self.ops.agora())
        self.etapa = "%s: rodando o driver" % aberto["nome"]
        self.salvar()
        self.log("%s: lanco o driver (--bloco-de %s; duracao %.2f h)" % (aberto["nome"], ref["pasta"], dur / 3600.0))
        self.ops.lancar(aberto["pasta"], self.argv_driver(aberto, dict(pasta=ref["pasta"])))
        return aberto

    def acompanhar(self, b, max_relancar=3):
        """Espera o driver do bloco acabar e le o resultado. Driver que sai sem fechar (nao chegou a fase fim) e relancado na MESMA pasta (retomada)."""
        relancados = 0
        self.etapa = "%s: esperando o driver" % b["nome"]
        while True:
            if self.ops.vivo(b["pasta"]):
                self.ops.dormir(30)
                continue
            estado, info = classificar_pasta(b["pasta"])
            if estado != "incompleto":
                break
            relancados += 1
            if relancados > max_relancar:
                estado, info = "falhou", dict(motivo="o driver saiu %d vezes sem fechar o bloco (%s)" % (relancados, info.get("motivo")), horas=None, snapshot=None)
                break
            self.log("%s: o driver nao esta vivo e o bloco nao fechou (%s): relanco na mesma pasta (retomada), tentativa %d" % (b["nome"], info.get("motivo"), relancados))
            self.ops.lancar(b["pasta"], self.argv_driver(b, dict(pasta=b["de"])))
        snap = info.get("snapshot") if estado != "cortado" else None
        if snap and not snapshot_de_partida(dict(snapshot=snap)):
            snap = None                                  # Hoshiestar: sem COMPLETO (ex.: copiado com a JVM viva) o bloco fica sem snapshot
        b.update(estado=estado, motivo=info.get("motivo"), horas=info.get("horas"), snapshot=snap,
                 t_fim=self.ops.agora())
        self.etapa = "%s: %s" % (b["nome"], estado)
        self.salvar()
        self.log("%s: %s (%s); horas de servidor %s; soma agora %.2f h de %s h" % (
            b["nome"], estado.upper(), info.get("motivo"), info.get("horas"), somar_horas(self.est["blocos"]), self.A["alvo_h"]))
        return b

    def cortados_seguidos(self):
        n = 0
        for b in reversed(self.est["blocos"]):
            if b.get("estado") != "cortado":
                break
            n += 1
        return n

    def finalizar(self, rc, motivo):
        txt = resumo_final(self.est["blocos"], self.est.get("vidas"), self.A["alvo_h"])
        P8.escrever_atomico(self.raiz + "/resumo-blocos.txt", txt)
        self.log("%s; resumo em %s/resumo-blocos.txt" % (motivo, self.raiz))
        return rc

    def executar(self, heartbeat=True):
        """Laco principal. Devolve o codigo de saida."""
        self.registrar_vida()
        if heartbeat:
            threading.Thread(target=self._batedor, daemon=True).start()
        try:
            self.registrar_bloco_inicial()
            self.aceitar_falhas()
            while True:
                if os.path.exists(self.raiz + "/PARAR"):
                    return self.finalizar(0, "arquivo PARAR")
                pend = [b for b in self.est["blocos"] if b.get("estado") == "falhou" and not b.get("aceito")]
                if pend:
                    return self.finalizar(3, "BLOCO COM FALHA (%s): parei para o coordenador julgar (depois: --aceitar-falha NN)" % ", ".join(b["nome"] for b in pend))
                if somar_horas(self.est["blocos"]) >= self.A["alvo_h"] - 1e-9:
                    return self.finalizar(0, "alvo de %s h cumprido (%.2f h)" % (self.A["alvo_h"], somar_horas(self.est["blocos"])))
                if self.cortados_seguidos() >= self.A["max_cortados"]:
                    return self.finalizar(4, "%d blocos cortados seguidos: parei (verifique o container e o servidor)" % self.cortados_seguidos())
                aberto = next((b for b in self.est["blocos"] if b.get("estado") in ESTADOS_ABERTOS), None)
                if aberto is not None and aberto["estado"] == "rodando":
                    self.log("RETOMANDO o %s (estado rodando)" % aberto["nome"])
                else:
                    aberto = self.iniciar_bloco()
                self.acompanhar(aberto)
                if aberto["estado"] != "falhou" and "operador" in str(aberto.get("motivo")):
                    return self.finalizar(0, "o operador pediu para parar (PARAR no bloco)")
        except ErroExecutor as e:
            self.est["erro"] = str(e) if e.rc else None
            self.salvar()
            return self.finalizar(e.rc, "ERRO: %s" % e if e.rc else str(e))
        finally:
            self._parar_bt.set()


# ------------------------------------------------------------------------------------------------- main


def criar_parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("raiz", help="pasta raiz (blocos.json, bloco-NN/, progresso.txt, resumo-blocos.txt); o mesmo comando retoma")
    ap.add_argument("--copia", required=True)
    ap.add_argument("--jar", required=True)
    ap.add_argument("--alvo-h", type=float, default=24.0, dest="alvo_h")
    ap.add_argument("--bloco-h", type=float, default=3.0, dest="bloco_h")
    ap.add_argument("--bloco-min-h", type=float, default=1.0, dest="bloco_min_h")
    ap.add_argument("--intervalo", default="30m")
    ap.add_argument("--vida-h", type=float, default=4.25, dest="vida_h", help="vida estimada do container")
    ap.add_argument("--sobra-min", type=float, default=40.0, dest="sobra_min", help="estimativa de preparo + fechamento (min)")
    ap.add_argument("--bloco-inicial", dest="bloco_inicial", help="<pasta>:<horas>:<snapshot> do bloco 1 ja feito")
    ap.add_argument("--aceitar-falha", type=int, action="append", default=[], dest="aceitar_falha", help="numero do bloco com falha que o coordenador julgou e aceitou")
    ap.add_argument("--max-cortados", type=int, default=3, dest="max_cortados", help="para depois de tantos blocos cortados seguidos")
    # parametros da bancada: iguais aos do bloco 1; repassados ao driver
    ap.add_argument("--modo", default="paralelo")
    ap.add_argument("--threads", type=int, default=3)
    ap.add_argument("--andarilhos", type=int, default=4)
    ap.add_argument("--carga-bases", type=int, default=2, dest="carga_bases")
    ap.add_argument("--carga-kits", type=int, default=2, dest="carga_kits")
    ap.add_argument("--jfr-max", default="800m", dest="jfr_max")
    return ap


def montar_argumentos(a, resto):
    extra = ["--modo", a.modo, "--threads", str(a.threads), "--andarilhos", str(a.andarilhos), "--carga-bases", str(a.carga_bases),
             "--carga-kits", str(a.carga_kits), "--jfr-max", a.jfr_max] + list(resto)
    return dict(raiz=a.raiz, copia=a.copia, jar=a.jar, alvo_h=a.alvo_h, bloco_h=a.bloco_h, bloco_min_h=a.bloco_min_h, intervalo=a.intervalo,
                vida_h=a.vida_h, sobra_min=a.sobra_min, bloco_inicial=a.bloco_inicial, aceitar_falha=a.aceitar_falha, max_cortados=a.max_cortados,
                driver_extra=extra)


def trava_da_copia(copia):
    """flock em <copia>.executor.lock (ao lado da copia, fora dela: nao entra no mundo nem no que o teste compara). Devolve o arquivo aberto
    (a trava vale enquanto ele estiver aberto) ou None se outro processo ja a segura."""
    f = open(os.path.realpath(copia) + ".executor.lock", "a+")
    try:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        f.close()
        return None
    return f


def main(argv=None):
    a, resto = criar_parser().parse_known_args(argv)
    resolver_caminhos(a, os.environ.get("P9_CWD") or os.getcwd())
    raiz = os.path.abspath(os.path.join(os.environ.get("P9_CWD") or os.getcwd(), a.raiz))
    os.makedirs(raiz, exist_ok=True)
    lockf = open(raiz + "/executor.lock", "w")
    try:
        fcntl.flock(lockf, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        sys.exit("ERRO: ja ha um executor rodando nesta pasta (%s/executor.lock)" % raiz)
    lockf.write("%d\n" % os.getpid())
    lockf.flush()
    # Hoshiestar (passo 2 do C): trava tambem por COPIA (a da pasta raiz nao impede dois executores de raizes diferentes na mesma copia)
    trava_copia = trava_da_copia(a.copia)
    if trava_copia is None:
        sys.exit("ERRO: ja ha um executor usando a copia %s (trava %s.executor.lock)" % (a.copia, os.path.realpath(a.copia)))
    P8.escrever_atomico(raiz + "/executor.pid", "%d\n" % os.getpid())
    ex = Executor(montar_argumentos(a, resto))
    try:
        return ex.executar()
    except Exception:  # noqa: BLE001
        ex.log("EXCECAO NO EXECUTOR (roteiro, nao servidor): %s" % traceback.format_exc()[-2000:])
        ex.log("o executor caiu; nada foi apagado. Rode o mesmo comando para retomar.")
        return 2


if __name__ == "__main__":
    sys.exit(main())
