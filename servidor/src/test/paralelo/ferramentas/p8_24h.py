#!/usr/bin/env python3
"""Hoshiestar - teste 8 do Degrau B (plano, secao 12): 24 h, mini-bases + 4 andarilhos, conservacao e `estado` a cada 2 h.

DRIVER DESTACADO. Quem inicia e o p8_iniciar.bash (setsid + nohup): o driver sobrevive ao fim da chamada que o iniciou. A
copia de teste e os bots tambem sao processos proprios (start_new_session), entao a JVM nao depende do driver. Se o driver
for cortado, rodar o MESMO comando de novo retoma de onde estava (estado.json); servidor vivo = reanexa; servidor morto no
meio = registra como falha do teste e vai para o fechamento (nunca refaz o preparo, que apagaria o mundo).

  p8_iniciar.bash <saida> --jar J --copia C --base B --duracao 24h [--intervalo 2h] [--modo paralelo] [--threads 3] ...

O que faz (tudo em <saida>/):
  1. (se a copia nao existe) scripts/prepare-test-env.sh + sementes de uma copia pronta (libraries, eula, spigot.yml);
  2. restaura a base, fixa a visao em 4 (p7lib.fixar_visao), liga o jar, 8 bots nos sitios (conferindo a visao no jogo),
     registra as regioes elegiveis e os lotes (inicio-*.txt), liga o JFR (maxsize limitado) e os andarilhos;
  2b. CARGA SINTETICA (decisao 50; liga por padrao, --sem-carga desliga): bases de maquinas de 7 mods (tools/carga_sintetica.py) montadas UMA vez
     no mundo restaurado, a >= 5 secoes de sitios, spawn e rotas (p8_carga.py), com um bot parado por base, baus e fornalhas abastecidos
     (ids numericos, D-59). Registra no inicio regioes elegiveis, lotes e tiles em lote (esperado 4, 4 e 132: diferente = alerta e FALHA do
     criterio 'conjunto elegivel') e as regioes novas da carga (esperado: em serie). Cada foto conta as bases da carga como controle em serie.
  3. a cada --intervalo (e no tempo 0 e no fim): foto de conservacao (tiles, chao, livro-caixa do Mekanism; p7b_fotos),
     'hoshie paralelo estado' + contadores, 'hoshie regioes' + 'motivos', 'forge tps', memoria (vivos depois de GC pelo
     GC.class_histogram, que coleta mesmo com -XX:+DisableExplicitGC), thread dump (deadlock), excecoes nossas no log por
     offset, crash-reports/hs_err, disco; tudo em periodo-NN.json, series.jsonl e progresso.txt/progresso.log;
  4. no fim: JFR.dump + JFR.stop, 'stop' (so 'stop'; nunca kill, salvo --kill-se-travar no caso (b) do CLAUDE.md, registrado),
     confere que a JVM saiu, guarda o mundo, religa UMA vez (mesmo mundo, sem apagar playerdata), foto, 'stop', conta; resumo.txt.

Arquivos de controle: estado.json (onde esta; escrito com os.replace), progresso.txt (batimento a cada 30 s, com a hora),
progresso.log (eventos), driver.lock (flock: um driver por pasta), PARAR (crie este arquivo para parar com 'stop' e fechar).

MODO BLOCO (decisao 53; --bloco-de <saida do bloco anterior>): o teste de 24 h vira soma de blocos no MESMO mundo (o container e reiniciado pelo
ambiente). Neste modo o driver NUNCA restaura a base nem monta a carga (erro fatal antes de tocar o mundo): o mundo ja esta na copia (o p9_blocos.py
o restaura de um snapshot), a carga vem do carga-plano.json do bloco anterior, a foto t0 e comparada com a contagem do mundo parado do bloco anterior
('continuidade entre blocos'), o fim nao religa (a t0 do proximo bloco confere; --religar-no-fim religa) e guarda o mundo parado em <saida>/snap/world-test.
Servidor morto na retomada = bloco 'cortado' (o mundo e descartado; sem religar). Veja p9_blocos.py.

Todo numero e indicacao de carga sintetica, nao producao. Nunca imprime valor de config da copia."""
import argparse
import fcntl
import gzip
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
import p7lib as L  # noqa: E402
import p7_sites as sites  # noqa: E402
import p7b_fotos as PF  # noqa: E402
import p8_carga as CG  # noqa: E402

id_por_coordenada = PF.id_por_coordenada
NOME_ESTADO = "estado.json"

# ------------------------------------------------------------------------------------------------- partes puras (testadas)


def duracao_s(txt):
    """'24h', '90m', '1h30m', '600s' ou '600' -> segundos. ValueError se nao entender."""
    t = str(txt).strip().lower()
    if re.fullmatch(r"\d+", t):
        return int(t)
    m = re.fullmatch(r"(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?", t)
    if not m or not any(m.groups()):
        raise ValueError("duracao nao entendida: %r (use 24h, 90m, 1h30m, 600s)" % txt)
    h, mi, s = (int(x) if x else 0 for x in m.groups())
    return h * 3600 + mi * 60 + s


_RE_NIVEL_RUIM = re.compile(r"/(ERROR|SEVERE|FATAL)\]")
_RE_NIVEL_AVISO = re.compile(r"/WARN\]")
_RE_FRAME_NOSSO = re.compile(r"^\s+at\s+\S*hoshiestar[./]", re.I)
_RE_EXC = re.compile(r"(?:^|\s)([\w.$]+(?:Exception|Error))(?::|\s|$)")
_RE_CRASH = re.compile(r"Exception in server tick loop|This crash report has been saved|Encountered an unexpected exception|"
                       r"A fatal error has been detected|Server crash|Could not save crash report")
_RE_OOM = re.compile(r"OutOfMemoryError")
_RE_DEADLOCK = re.compile(r"[Dd]eadlock")
# Hoshiestar (Degrau C, passo 2): o relatorio do vigia (watchdog) e UMA mensagem de varias linhas: cabecalho '[vigia] TICK LENTO #N: ...',
# amostras de pilha ('    at hoshiestar...' do proprio vigia e do que ele viu na thread) e a linha final '  Arquivo: ...'. Os quadros dentro dele
# nao sao excecao nossa (falso positivo do bloco 8 do teste do Degrau B). O bloco vai do cabecalho ate a linha 'Arquivo:' ou ate o proximo
# registro do log (linha que comeca com '[HH:MM:SS]').
_RE_CABECALHO_VIGIA = re.compile(r"\[vigia\] TICK LENTO #\d+")
_RE_ARQUIVO_VIGIA = re.compile(r"^\s+Arquivo:")
_RE_REGISTRO_NOVO = re.compile(r"^\[\d\d:\d\d:\d\d\]")
CHAVES_LOG = ("nossa", "excecao", "cant_keep_up", "vigia", "crash", "oom", "deadlock", "linhas", "conhecida")
# Mensagens NOSSAS conhecidas e normais (nao contam como erro; contam em `conhecida`). Cada entrada tem de ser vista num boot sem problema.
# Boot: o paralelo diz que a coleta de fatos roda no "Done" (aviso do RFB-Main antes de o servidor ficar pronto; confirmado no ensaio do p8).
CONHECIDAS = ("paralelo recusado no boot: fatos do jogo ainda nao conferidos",)


class ClassificadorLog:
    """Conta, linha a linha, o que interessa no console.log. Respostas de comando (sendRawMessage) nao contam: o proprio
    'hoshie paralelo estado' imprime 'emergencias (erro nosso) 0'. `nossa` = frame de pilha em pacote hoshiestar, ou linha do
    [Hoshiestar] em nivel ERROR/SEVERE/FATAL, ou em WARN fora do [vigia] (o TICK LENTO do vigia e aviso normal e vai em `vigia`)."""

    def __init__(self, guardar=60, em_vigia=False):
        self.c = {k: 0 for k in CHAVES_LOG}
        self.nossas = []
        self.guardar = guardar
        self.em_vigia = em_vigia      # True: a linha anterior estava dentro de um relatorio do vigia que ainda nao acabou

    def alimenta(self, l):
        self.c["linhas"] += 1
        if "sendRawMessage" in l:
            return
        if _RE_CABECALHO_VIGIA.search(l):
            self.em_vigia = True
        elif self.em_vigia and _RE_REGISTRO_NOVO.match(l):
            self.em_vigia = False
        if self.em_vigia:
            if _RE_ARQUIVO_VIGIA.match(l):
                self.em_vigia = False
            if _RE_CABECALHO_VIGIA.search(l) and "[Hoshiestar]" in l:
                self.c["vigia"] += 1
            return                # o resto do relatorio (pilhas, contexto, mods) nao e erro nem excecao nossa
        nossa = False
        if "[Hoshiestar]" in l and any(c in l for c in CONHECIDAS):
            self.c["conhecida"] += 1
        elif _RE_FRAME_NOSSO.search(l):
            nossa = True
        elif "[Hoshiestar]" in l:
            if "[vigia]" in l:
                self.c["vigia"] += 1
            elif _RE_NIVEL_RUIM.search(l) or _RE_NIVEL_AVISO.search(l):
                nossa = True
        if nossa:
            self.c["nossa"] += 1
            if len(self.nossas) < self.guardar:
                self.nossas.append(l.rstrip()[:400])
        if _RE_EXC.search(l) and "[Hoshiestar] [vigia]" not in l:
            self.c["excecao"] += 1
        if "Can't keep up" in l:
            self.c["cant_keep_up"] += 1
        if _RE_CRASH.search(l):
            self.c["crash"] += 1
        if _RE_OOM.search(l):
            self.c["oom"] += 1
        if _RE_DEADLOCK.search(l):
            self.c["deadlock"] += 1


def classificar_log(texto):
    cl = ClassificadorLog()
    for l in texto.splitlines():
        cl.alimenta(l)
    return cl.c, cl.nossas


_EM_VIGIA = {}


def varrer_log(caminho, offset, guardar=60):
    """Classifica o console.log a partir de `offset` (bytes). Devolve (contagens, linhas nossas, novo offset). So consome linhas
    completas. Se o arquivo ficou menor que o offset (foi trocado), recomeca do zero."""
    # Hoshiestar (passo 2 do C): o relatorio do vigia pode ser partido entre duas chamadas; o estado "dentro do relatorio" fica por arquivo
    cl = ClassificadorLog(guardar, _EM_VIGIA.get(caminho, False))
    try:
        tam = os.path.getsize(caminho)
    except OSError:
        return cl.c, cl.nossas, offset
    if tam < offset:
        offset = 0
        cl.em_vigia = False
    novo = offset
    with open(caminho, "rb") as f:
        f.seek(offset)
        while True:
            lin = f.readline()
            if not lin:
                break
            if not lin.endswith(b"\n"):
                break
            novo += len(lin)
            cl.alimenta(lin.decode("utf-8", "replace"))
    _EM_VIGIA[caminho] = cl.em_vigia
    return cl.c, cl.nossas, novo


def ler_heap_usado_kb(saida_jcmd):
    """'garbage-first heap   total 8388608K, used 1234567K [...' -> 1234567 (KB), ou None."""
    m = re.search(r"heap\s+total\s+(\d+)K,\s+used\s+(\d+)K", saida_jcmd)
    return int(m.group(2)) if m else None


# Hoshiestar: leitura de heap invalida (teste 8, bloco 5). Com o GC locker preso, a JVM pula o GC completo do GC.class_histogram
# ('pre-dump GC was skipped') e o histograma conta lixo jovem como vivo. Prova: as regioes jovens nao caem depois do histograma.
PULOU_GC = "pre-dump GC was skipped"
JOVENS_MAX_DEPOIS = 32        # regioes jovens depois do histograma: ate aqui a leitura e boa
QUEDA_MIN_JOVENS = 0.5        # ou a queda tem de ser de pelo menos 50%
TENTATIVAS_HISTOGRAMA = 3


def ler_regioes_jovens(saida_jcmd):
    """'  region size 16384K, 177 young (2899968K), 2 survivors (32768K)' -> 177, ou None."""
    m = re.search(r"(\d+)\s+young\s+\(\d+K\)", saida_jcmd or "")
    return int(m.group(1)) if m else None


def avaliar_leitura_heap(heap_antes, heap_depois, linhas_puladas=0):
    """Funcao pura (sem servidor). Devolve (valida, motivo). Invalida se o console ganhou 'pre-dump GC was skipped' durante a leitura, ou se as
    regioes jovens depois do histograma nao cairam para <= JOVENS_MAX_DEPOIS nem pela metade. Sem 'young' legivel: invalida (nao da para provar)."""
    if linhas_puladas:
        return False, "o console ganhou %d linha(s) '%s' durante a leitura" % (linhas_puladas, PULOU_GC)
    a, d = ler_regioes_jovens(heap_antes), ler_regioes_jovens(heap_depois)
    if a is None or d is None:
        return False, "heap_info sem a contagem de regioes jovens (antes %s, depois %s)" % (a, d)
    if d <= JOVENS_MAX_DEPOIS or d <= a * (1 - QUEDA_MIN_JOVENS):
        return True, "regioes jovens %d -> %d" % (a, d)
    return False, "regioes jovens nao cairam (%d -> %d; esperado <= %d ou queda >= %d%%): o GC completo do histograma nao rodou" % (
        a, d, JOVENS_MAX_DEPOIS, int(QUEDA_MIN_JOVENS * 100))


def contar_linhas_arquivo(caminho, trecho, a_partir=0):
    """Linhas de `caminho` (a partir do byte `a_partir`) com `trecho`. (quantas, tamanho atual). Arquivo ausente: (0, a_partir)."""
    try:
        tam = os.path.getsize(caminho)
        if tam < a_partir:
            a_partir = 0
        n = 0
        with open(caminho, "rb") as f:
            f.seek(a_partir)
            for lin in f:
                if trecho.encode() in lin:
                    n += 1
        return n, tam
    except OSError:
        return 0, a_partir


def ponto_heap_valido(p):
    """Ponto da serie com heap vivo utilizavel: tem vivos_bytes e nao foi marcado invalido ('valida' ausente = estado antigo = valido)."""
    m = p.get("memoria") or {}
    return bool(m.get("vivos_bytes")) and m.get("valida") is not False


def ler_histograma(saida_jcmd, topo=20):
    """Saida do GC.class_histogram -> (bytes vivos totais, instancias totais, [(classe, instancias, bytes)] do topo) ou (None, None, [])."""
    m = re.search(r"^Total\s+(\d+)\s+(\d+)\s*$", saida_jcmd, re.M)
    linhas = []
    for l in saida_jcmd.splitlines():
        mm = re.match(r"^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S.*)$", l)
        if mm and len(linhas) < topo:
            linhas.append((mm.group(3).strip(), int(mm.group(1)), int(mm.group(2))))
    if not m:
        return None, None, linhas
    return int(m.group(2)), int(m.group(1)), linhas


CONTADORES_ZERO = ("guardas_ilegal", "delegados", "portao", "portao_monitor", "es_chunks", "falhas", "invariantes", "emergencias",
                   "descartados", "despejos", "mortas", "abortadas", "sujos_fase", "descontadas")
# Revisao da correcao do I1, m-A: a fase que nao compara as fotos dos invariantes (escrita de thread de fora a menos de 1 s,
# parada, primeiro segundo da fase). `descontadas` = fase dispensada COM diferenca nas fotos: tem de dar 0 (diferente = FALHA
# ate explicar). `sem_conferencia` e `escritas_fora` so ficam registrados por periodo (sem criterio).
CONTADORES_FOTOS = ("sem_conferencia", "descontadas", "escritas_fora")


def checar_fotos(d, modo):
    """(falhas, registro) da linha 'fotos dos invariantes' do estado. No modo paralelo a linha tem de existir (sem ela o
    contador `descontadas` nunca seria lido e o teste passaria cego) e `descontadas` tem de dar 0."""
    reg = {k: d.get(k) for k in CONTADORES_FOTOS}
    falhas = []
    if modo != "paralelo":
        return falhas, reg
    if d.get("descontadas") is None:
        falhas.append("o 'hoshie paralelo estado' nao trouxe a linha 'fotos dos invariantes' (diferencas descontadas nao lidas; jar antigo?)")
    elif d["descontadas"] != 0:
        falhas.append("diferencas descontadas = %d (fase que nao comparou as fotos tinha diferenca nelas: explicar pelo aviso '[paralelo] fase N:"
                      " as fotos dos invariantes mudaram' do log)" % d["descontadas"])
    return falhas, reg


def contadores_nao_zero(d):
    """Dos contadores que tem de dar 0 (plano 12.4 / 12.8), os que nao deram. Dicionario vazio (modo desligado) nao quebra nada."""
    return {k: d[k] for k in CONTADORES_ZERO if d.get(k) not in (None, 0)}


def inclinacao(xs, ys):
    """Minimos quadrados: inclinacao de y por x (None com menos de 2 pontos ou x constante)."""
    n = len(xs)
    if n < 2:
        return None
    mx, my = sum(xs) / n, sum(ys) / n
    den = sum((x - mx) ** 2 for x in xs)
    if den == 0:
        return None
    return sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / den


def ler_jsonl(caminho):
    if not os.path.isfile(caminho):
        return []
    return [json.loads(l) for l in open(caminho) if l.strip()]


def contagem_do_mundo_parado(est):
    """(contagem, origem) do mundo parado de um bloco ANTERIOR: `contagem_mundo_parado` (blocos novos: e o que foi guardado no snapshot), senao
    `contagem_religado` (fechamento antigo: o mundo que ficou na copia foi o religado), senao `contagem_final_completa`. (None, None) se nao ha."""
    for k in ("contagem_mundo_parado", "contagem_religado", "contagem_final_completa"):
        if est.get(k):
            return est[k], k
    return None, None


def livro_de_referencia(fotos, origem):
    """Livro-caixa do Mekanism da ultima foto do bloco anterior. Com `contagem_mundo_parado` o mundo e o do snapshot (a foto 'religar', se houver,
    e POSTERIOR a ele e nao conta); no fechamento antigo o mundo que ficou e o religado e a foto dele conta. (livro, rotulo) ou (None, None)."""
    for f in reversed(fotos):
        if origem == "contagem_mundo_parado" and f.get("rot") == "religar":
            continue
        if f.get("livro") is not None:
            return f["livro"], f.get("rot")
    return None, None


def comparar_continuidade(ref, foto, livro_ref, com_carga):
    """A foto t0 do bloco contra a contagem do mundo parado do bloco anterior (`ref`, de contar_mundo + contar_carga). [(nome, ok, detalhe)]:
    itens em tiles e chao dos sitios iguais; controle (carvao so cai, minerio+lingote igual, o resto igual); carga (mesma regra) e tiles da carga
    iguais; livro-caixa igual. Leitura que falta (None) = FALHOU: sem conferir nao ha como dizer que passou."""
    out = []

    def igual(nome, k):
        a, b = (ref or {}).get(k), (foto or {}).get(k)
        out.append((nome, a is not None and b is not None and a == b, "mundo parado %s, t0 %s" % (a, b)))

    def regra(nome, k):
        a, b = (ref or {}).get(k), (foto or {}).get(k)
        if a is None or b is None:
            out.append((nome, False, "falta a contagem (mundo parado %s, t0 %s)" % (a is not None, b is not None)))
            return
        c = CG.comparar_mapas(a, b)
        out.append((nome, CG.conserva(c), "minerio+lingote %+d (tem de ser 0), carvao %+d (so pode cair), outros %s" % (c["par"], c["carvao"], c["resto"] or "nenhum")))
    igual("itens em tiles dos sitios", "sitios_tiles")
    igual("chao dos sitios", "sitios_chao")
    regra("controle itens", "ctl_mapa")
    if com_carga:
        regra("carga itens", "carga_mapa")
        igual("carga tiles", "carga_tiles")
    out.append(("livro-caixa do Mekanism", livro_ref is not None and (foto or {}).get("livro") is not None and livro_ref == foto["livro"],
                "mundo parado %s, t0 %s" % (livro_ref, (foto or {}).get("livro"))))
    return out


def carga_do_bloco_anterior(plano, carga_anterior):
    """`est['carga']` de um bloco: o carga-plano.json do bloco anterior (bases, kits, ids, esperado) com a carga ja montada no mundo. `regioes` e
    `montagem` vem do estado do bloco anterior se la existirem (o plano e escrito antes de a carga ser montada e nao as tem)."""
    c = dict(plano)
    for k in ("regioes", "montagem"):
        if (carga_anterior or {}).get(k) is not None:
            c[k] = carga_anterior[k]
    c["montada"] = True
    c["feitas"] = [b["nome"] for b in c.get("bases", [])]
    c["bots_ok"] = None
    return c


def classificar_bloco(est, ok_geral):
    """(estado, motivo) de um bloco: 'cortado' (servidor morto na retomada/container reiniciado: o mundo nao serve de ponto de partida; o pedido do operador (PARAR) com 'stop' limpo
    e snapshot guardado e 'limpo' com horas parciais),
    'falhou' (foi ate o fim, ou parou limpo por disco/log, mas um criterio ou o 'stop' falhou: o coordenador julga) ou 'limpo'
    (tempo cumprido, JVM saiu com 'stop', snapshot guardado e nenhum criterio falhou)."""
    if est.get("cortado_motivo"):
        return "cortado", est["cortado_motivo"]
    if est.get("queda_jvm"):
        # a JVM morreu com o driver VIVO (o container nao reiniciou): e queda real do servidor, o que o teste existe para pegar. Nunca "cortado".
        return "falhou", "a JVM do servidor morreu com o driver vivo (queda real; veja crash/ e console-principal.log.gz)"
    motivo = est.get("motivo_fim") or ""
    operador = motivo.startswith("pedido do operador")
    if motivo == "servidor morreu":
        return "cortado", motivo
    if motivo != "tempo cumprido" and not operador:
        return "falhou", "parou antes do fim pedido: %s" % motivo
    if est.get("jvm_saiu_apos_stop") is not True:
        return "falhou", "a JVM nao saiu com 'stop'"
    if not est.get("snapshot_ok"):
        return "falhou", "sem snapshot completo do mundo parado"
    if not ok_geral or est.get("falhas"):
        return "falhou", "criterio ou falha registrada"
    if operador:
        return "limpo", "%s: 'stop' limpo e snapshot guardado; bloco mais curto que o pedido (as horas gravadas valem)" % motivo
    return "limpo", "tempo cumprido"


def texto_yml(P):
    """hoshiestar.yml da copia. "desligado" = SEM o bloco paralelo (como o p7_boot.py; 'modo: desligado' dentro do bloco e RECUSADO pelo jogo:
    aprendido no ensaio do p8)."""
    return L.yml(modo=P["modo"], classes="mesa,bau,bau_ender", threads=P["threads"], parada=True, aquecimento=100, sinal=200,
                 paralelo=(P["modo"] != "desligado"))


# Andarilhos: tudo a 5 secoes (1280 blocos) ou mais de qualquer sitio e do spawn, para NAO juntar regioes com as dos sitios
# (a posicao do bot e a distancia de visao fixam o conjunto de regioes elegiveis; D-79). (nome, rota, tamanho, x, z)
ANDARILHOS = [("Andarilho1", "linha", 4000, -2000, 5300), ("Andarilho2", "linha", 4000, -2000, 7000),
              ("Andarilho3", "circuito", 1000, -500, 9000), ("Andarilho4", "circuito", 1000, -500, 11500)]
SPAWN = (1411, 167)


def caixa_da_rota(spec, indice):
    """(x0, z0, x1, z1) onde a rota do andarilho passa (em blocos). `indice` e a posicao do bot no processo (a faixa Z dele)."""
    _, rota, tam, x, z = spec
    if rota == "linha":
        return x, z + indice * 16, x + tam, z + indice * 16
    return x, z + indice * 16, x + tam, z + tam + indice * 16


def distancia_em_secoes(caixa, ponto, folga_blocos=128):
    """Menor distancia de Chebyshev, em secoes de 256 blocos, entre a caixa da rota (mais a janela de chunks do bot) e o ponto."""
    x0, z0, x1, z1 = caixa
    sx0, sx1 = (x0 - folga_blocos) >> 8, (x1 + folga_blocos) >> 8
    sz0, sz1 = (z0 - folga_blocos) >> 8, (z1 + folga_blocos) >> 8
    px, pz = ponto[0] >> 8, ponto[1] >> 8
    dx = 0 if sx0 <= px <= sx1 else min(abs(px - sx0), abs(px - sx1))
    dz = 0 if sz0 <= pz <= sz1 else min(abs(pz - sz0), abs(pz - sz1))
    return max(dx, dz)


def andarilhos_longe_dos_sitios(specs, minimo=5):
    """[(nome, distancia em secoes ao mais proximo, ponto)] dos que ficam MAIS PERTO que `minimo` secoes de algum sitio ou do spawn."""
    pontos = [(s[1], s[2]) for s in sites.SITIOS] + [SPAWN]
    ruins = []
    for i, sp in enumerate(specs):
        cx = caixa_da_rota(sp, 0)
        d, p = min((distancia_em_secoes(cx, q), q) for q in pontos)
        if d < minimo:
            ruins.append((sp[0], d, p))
    return ruins


def hora_do_dia(seg):
    return seg % 86400


def idade_do_log_do_bot(texto_log, nome, agora_s=None):
    """Segundos desde a ultima linha '[HH:MM:SS] [nome]' do log do bot (formato 'HH:MM:SS [Nome] ...'), ou None se nunca apareceu."""
    ultima = None
    padrao = re.compile(r"^(\d\d):(\d\d):(\d\d) \[%s\] " % re.escape(nome))
    for l in texto_log.splitlines()[-4000:]:
        m = padrao.match(l)
        if m:
            ultima = int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3))
    if ultima is None:
        return None
    if agora_s is None:
        lt = time.localtime()
        agora_s = lt.tm_hour * 3600 + lt.tm_min * 60 + lt.tm_sec
    return (agora_s - ultima) % 86400


def bot_caiu(texto_log, nome, limite_s=180, agora_s=None):
    """True se o bot ja entrou alguma vez e nao escreve ha mais de `limite_s` s (o ticker dele loga a posicao a cada 15 s)."""
    ida = idade_do_log_do_bot(texto_log, nome, agora_s)
    return ida is not None and ida > limite_s


# ------------------------------------------------------------------------------------------------- jcmd


def _env_sem_java_opts():
    e = dict(os.environ)
    for k in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"):
        e.pop(k, None)
    return e


def jcmd(pid, *args, timeout=180):
    """Roda `jcmd <pid> ...` e devolve (rc, texto). Sem as opcoes de proxy do ambiente (elas imprimem 'Picked up ...')."""
    try:
        p = subprocess.run(["jcmd", str(pid)] + list(args), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True,
                           errors="replace", timeout=timeout, env=_env_sem_java_opts())
        return p.returncode, p.stdout
    except subprocess.TimeoutExpired:
        return 124, "jcmd estourou o prazo de %d s" % timeout
    except OSError as e:
        return 127, "jcmd nao rodou: %r" % (e,)


ESTADOS_FINAIS_BLOCO = ("limpo", "cortado", "falhou")      # os mesmos do p9_blocos.ESTADOS_FINAIS (copia local: o driver nao importa o executor)


def escrever_atomico(caminho, texto):
    tmp = "%s.tmp%d.%d" % (caminho, os.getpid(), threading.get_ident())      # pid E thread: duas threads do mesmo processo nao dividem o temporario
    with open(tmp, "w") as f:
        f.write(texto)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, caminho)


def tamanho_pasta(p):
    tot = 0
    for raiz, _, arqs in os.walk(p):
        for a in arqs:
            try:
                tot += os.path.getsize(os.path.join(raiz, a))
            except OSError:
                pass
    return tot


# ------------------------------------------------------------------------------------------------- o driver


def opcao_jfr_na_jvm(arquivo, maxsize, maxage, nome="p8"):
    """Hoshiestar (Degrau C, passo 2; relatorio do B 6.5 item 4): linha de -XX:StartFlightRecording para ligar o JFR JUNTO com a JVM (nunca
    spark; nunca o 'JFR.start' com o servidor ja rodando, que no teste 8 coincidiu com o tick lento do t0). Vai por JAVA_TOOL_OPTIONS, que
    se separa por espaco: caminho com espaco ou virgula nao serve (devolve None e o driver cai no JFR.start de antes). Mesmo nome (p8) e
    mesmos limites do JFR.start antigo, para JFR.dump e JFR.stop seguirem valendo; jdk.ThreadSleep desligado pelo motivo de jfr_inicia.
    Linha conferida num java 21 (JFR.start com 'jdk.ThreadSleep#enabled=false' gerou 0 evento); no JDK do servidor de teste: o mesmo java 21."""
    if arquivo is None or any(c in arquivo for c in " ,\t\n"):
        return None
    return ("-XX:StartFlightRecording=name=%s,settings=default,disk=true,maxsize=%s,maxage=%s,dumponexit=true,filename=%s,"
            "jdk.ThreadSleep#enabled=false" % (nome, maxsize, maxage, arquivo))


class Jar:
    """O que r.ligar espera em `a` (jar, raiz, memoria)."""

    def __init__(self, jar, raiz, memoria):
        self.jar, self.raiz, self.memoria = jar, raiz, memoria


class Driver:
    espera_histograma_s = 10      # Hoshiestar: pausa entre as tentativas do histograma (o teste zera)

    def __init__(self, P, saida):
        self.P = P
        self.saida = saida
        self.copia = os.path.realpath(P["copia"])
        self.cl = self.copia + "/console.log"
        self.logdir = saida + "/bots"
        self.ger = saida + "/geral"
        for d in (self.logdir, self.ger, saida + "/periodos", saida + "/jfr", saida + "/dumps", saida + "/fotos"):
            os.makedirs(d, exist_ok=True)
        self.estado_path = saida + "/" + NOME_ESTADO
        self.est = None
        self.etapa = "iniciando"
        self._parar_bt = threading.Event()
        self.t_driver = time.time()
        L.COPIA = self.copia          # p7lib.preparar_copia le este global na hora da chamada

    # -------------------------------------------------------------------------- estado, log, batimento
    def log(self, msg):
        linha = "[%s] %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg)
        print(linha, flush=True)
        try:
            with open(self.saida + "/progresso.log", "a") as f:
                f.write(linha + "\n")
        except OSError:
            pass

    def salvar(self):
        escrever_atomico(self.estado_path, json.dumps(self.est, indent=1, sort_keys=True, default=str))

    def batimento(self):
        e = self.est or {}
        t0 = e.get("t0")
        dec = (time.time() - t0) if t0 else 0
        livre = shutil.disk_usage(self.saida).free / 2 ** 30
        linhas = ["hora: %s" % time.strftime("%Y-%m-%d %H:%M:%S"), "fase: %s" % e.get("fase"), "etapa: %s" % self.etapa,
                  "decorrido: %.1f min de %.1f" % (dec / 60, (e.get("t_fim", 0) - t0) / 60 if t0 else 0),
                  "fotos feitas: %s; proximo periodo: %s" % (e.get("fotos_feitas"), e.get("prox_k")),
                  "servidor vivo: %s (pid %s)" % (bool(r.pids_da(self.copia)), e.get("pid")),
                  "disco livre: %.1f GiB; console.log: %.1f MiB" % (livre, r.tamanho(self.cl) / 2 ** 20),
                  "alertas: %d; falhas: %d" % (len(e.get("alertas", [])), len(e.get("falhas", []))),
                  "driver pid: %d" % os.getpid()]
        escrever_atomico(self.saida + "/progresso.txt", "\n".join(linhas) + "\n")

    def _batedor(self):
        while not self._parar_bt.wait(30):
            try:
                self.batimento()
            except Exception:  # noqa: BLE001
                pass

    def alerta(self, msg):
        self.log("ALERTA: " + msg)
        self.est.setdefault("alertas", []).append("%s %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg))
        self.salvar()

    def falha(self, msg):
        self.log("FALHA: " + msg)
        self.est.setdefault("falhas", []).append("%s %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg))
        self.salvar()

    def pausa(self, seg):
        """sleep que mantem o batimento (a thread batedora) e olha o arquivo PARAR."""
        fim = time.time() + seg
        while time.time() < fim:
            time.sleep(min(2, max(0.1, fim - time.time())))

    # -------------------------------------------------------------------------- copia de teste
    def criar_copia_se_preciso(self):
        P = self.P
        if os.path.isfile(self.copia + "/HOSHIESTAR-TEST-ENV.txt"):
            self.log("copia de teste ja existe: %s" % self.copia)
            return
        if os.path.exists(self.copia) and os.listdir(self.copia):
            sys.exit("ERRO: %s existe, nao e uma copia de teste e nao esta vazia" % self.copia)
        if not P.get("origem"):
            sys.exit("ERRO: a copia nao existe e falta --origem (pasta do servidor original para o prepare-test-env.sh)")
        self.etapa = "criando a copia de teste"
        sh = P["raiz"] + "/scripts/prepare-test-env.sh"
        p = subprocess.run([sh, P["origem"], self.copia], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        open(self.ger + "/prepare-test-env.log", "w").write(p.stdout)
        if p.returncode != 0:
            sys.exit("ERRO: prepare-test-env.sh rc=%d (veja %s/prepare-test-env.log)" % (p.returncode, self.ger))
        self.log("copia criada por scripts/prepare-test-env.sh em %s" % self.copia)
        sem = P.get("semear_de")
        if not sem:
            sys.exit("ERRO: copia nova precisa de --semear-de <copia de teste ja pronta> (libraries/, eula.txt, spigot.yml). Sem isso o 1o boot baixa "
                     "bibliotecas e o spigot.yml nasce com outra distancia de visao. Nao aceito a EULA por voce.")
        for nome in ("libraries", "eula.txt", "spigot.yml"):
            origem = os.path.join(sem, nome)
            destino = os.path.join(self.copia, nome)
            if not os.path.exists(origem):
                sys.exit("ERRO: %s nao existe na copia pronta %s" % (nome, sem))
            if os.path.isdir(origem):
                shutil.copytree(origem, destino, symlinks=True)
            else:
                shutil.copyfile(origem, destino)
        # chaves de mundo que os bots precisam (as mesmas de p7_prep.mundo_plano e de b_roteiro_paralelo.sub_base)
        pr = self.copia + "/server.properties"
        s = open(pr).read()
        for k, v in (("level-type", "FLAT"), ("generator-settings", "2;7,2x3,2;1;"), ("spawn-monsters", "false"),
                     ("spawn-animals", "false"), ("spawn-npcs", "false"), ("allow-flight", "true")):
            if re.search(r"(?m)^%s=" % re.escape(k), s):
                s = re.sub(r"(?m)^%s=.*$" % re.escape(k), "%s=%s" % (k, v), s)
            else:
                s += "%s=%s\n" % (k, v)
        open(pr, "w").write(s)
        self.log("sementes copiadas de uma copia pronta (libraries, eula.txt, spigot.yml) e chaves de mundo escritas (valores nao impressos)")

    # -------------------------------------------------------------------------- servidor
    def pid(self):
        p = r.pids_da(self.copia)
        return p[0] if p else None

    def arquivo_jfr(self):
        return self.saida + "/jfr/p8-final.jfr"

    def jfr_junto(self):
        """Linha do JFR na JVM (ou None: desligado com --jfr-depois, ou caminho que nao cabe em JAVA_TOOL_OPTIONS)."""
        P = self.P
        if P.get("jfr_depois"):
            return None
        return opcao_jfr_na_jvm(self.arquivo_jfr(), P.get("jfr_max", "800m"), P.get("jfr_idade", "26h"))

    def props(self):
        extra = [self.jfr_junto()]
        return ["-Dhoshiestar.orcamento.teste=true"] + list(self.P.get("prop") or []) + [e for e in extra if e]

    def ligar(self, rotulo):
        """Liga o jar na copia (sem restaurar nada). Move o console.log anterior para a saida (r.ligar apaga o da copia)."""
        if os.path.exists(self.cl):
            destino = "%s/geral/console-anterior-%s.log.gz" % (self.saida, time.strftime("%H%M%S"))
            with open(self.cl, "rb") as f, gzip.open(destino, "wb") as g:
                shutil.copyfileobj(f, g)
        jfr_ant = self.arquivo_jfr()
        if self.jfr_junto() and os.path.exists(jfr_ant):      # a JVM nova grava no mesmo nome ao sair: guarda o da JVM anterior
            os.replace(jfr_ant, "%s/jfr/p8-anterior-%s.jfr" % (self.saida, time.strftime("%H%M%S")))
        try:
            sha = r.ligar(Jar(self.P["jar"], self.P["raiz"], self.P["memoria"]), self.copia, self.props())
        except SystemExit as e:
            self.falha("nao liguei a copia (%s): %s" % (rotulo, e))
            raise
        self.est["jar_sha"] = sha
        self.est["pid"] = self.pid()
        self.est["log_offset"] = 0
        self.log("copia ligada (%s): jar sha256 %s; pid %s" % (rotulo, sha, self.est["pid"]))
        self.salvar()
        return sha

    # -------------------------------------------------------------------------- bots
    def grupo_sitios(self):
        return dict(nome="sitios", cmds=self.logdir + "/sitios.cmds", log=self.logdir + "/sitios.log", out=self.logdir + "/sitios.out")

    def sobe_sitios(self, t0):
        bots = L.Bots(self.copia, self.logdir, sites.bot_posicoes())
        # L.Bots usa logdir/bots.{cmds,log,out}
        ok1 = bots.entrar(t0, 60)
        ok2 = bots.teleportar() if ok1 else False
        self.est["grupos"]["sitios"] = dict(cmds=bots.cmds, log=bots.log, out=bots.out, nomes=[n for n, _, _ in bots.nomes_pos])
        self.salvar()
        return ok1, ok2

    def lanca_bot(self, nome, rota, tam, cmds, log, out):
        args = [sys.executable, "-I", L.BOT, "--nomes", nome, "--rota", rota, "--tempo", "0", "--cmds", cmds, "--log", log,
                "--espera-entrada", "150", "--seguir-tp", "--visao", str(L.VIEW), "--velocidade", str(self.P["velocidade"])]
        if rota != "parado":
            args += ["--tamanho", str(tam)]
        subprocess.Popen(args, stdout=open(out, "a"), stderr=subprocess.STDOUT, start_new_session=True)

    def sobe_andarilhos(self):
        n = self.P["andarilhos"]
        specs = ANDARILHOS[:n]
        ruins = andarilhos_longe_dos_sitios(specs)
        if ruins:
            self.alerta("andarilho(s) a menos de 5 secoes de um sitio (as regioes juntam): %s" % ruins)
        ok = 0
        for i, (nome, rota, tam, x, z) in enumerate(specs):
            g = dict(cmds=self.logdir + "/%s.cmds" % nome, log=self.logdir + "/%s.log" % nome, out=self.logdir + "/%s.out" % nome,
                     nomes=[nome], rota=rota, tam=tam, x=x, z=z)
            for a in (g["cmds"], g["log"]):
                open(a, "w").close()
            self.est["grupos"][nome] = g
            self.salvar()
            if self.entra_e_posiciona(nome, g):
                ok += 1
        self.log("andarilhos no jogo e nas rotas: %d de %d" % (ok, len(specs)))
        return ok == len(specs)

    def entra_e_posiciona(self, nome, g, tentativas=4):
        """(Re)lanca um bot e o leva para o ponto dele (tp pelo console). Sitios: posicao parada; andarilhos: inicio da rota."""
        for t in range(tentativas):
            n0 = len(self.ler(g["log"]))
            if g.get("rota"):
                self.lanca_bot(nome, g["rota"], g["tam"], g["cmds"], g["log"], g["out"])
            else:
                self.lanca_bot(nome, "parado", 0, g["cmds"], g["log"], g["out"])
            fim = time.time() + 200
            entrou = False
            while time.time() < fim:
                if "join game" in self.ler(g["log"])[n0:]:
                    entrou = True
                    break
                time.sleep(2)
            if not entrou:
                self.log("bot %s nao entrou (tentativa %d)" % (nome, t + 1))
                self.pausa(30)
                continue
            if g.get("rota"):
                x, z = g["x"], g["z"]
            else:
                x, z = next((px, pz) for n, px, pz in sites.bot_posicoes() if n == nome)
            time.sleep(4)
            r.cmd(self.copia, "gamemode 1 " + nome)
            for tent in range(10):
                r.cmd(self.copia, "tp %s %d 6 %d" % (nome, x, z))
                time.sleep(12)
                pos = re.findall(r"\[%s\] teleportado para (-?[\d.]+) (-?[\d.]+) (-?[\d.]+)" % re.escape(nome), self.ler(g["log"])[n0:])
                if pos and abs(float(pos[-1][0]) - x) < 10 and abs(float(pos[-1][2]) - z) < 10:
                    return True
            self.log("bot %s entrou mas o tp para %d,%d nao foi confirmado" % (nome, x, z))
            return False
        return False

    def ler(self, caminho):
        try:
            return open(caminho, errors="replace").read()
        except OSError:
            return ""

    def confere_bots(self):
        """Reconecta so o que caiu (o bot_anda.py nao reconecta). Cada queda e cada religacao vao para o log e para o estado."""
        rein = self.est.setdefault("reinicios", {})
        for gname, g in list(self.est["grupos"].items()):
            txt = self.ler(g["log"])
            for nome in g["nomes"]:
                if not bot_caiu(txt, nome):
                    continue
                n = rein.get(nome, 0)
                self.alerta("BOT CAIU: %s (sem linha no log ha %s s); religacao %d" % (nome, idade_do_log_do_bot(txt, nome), n + 1))
                if n >= 6:
                    self.alerta("bot %s ja caiu 6 vezes: nao religo mais" % nome)
                    continue
                rein[nome] = n + 1
                self.salvar()
                gg = g
                if gname == "sitios":
                    gg = dict(g, rota=None)
                ok = self.entra_e_posiciona(nome, gg, tentativas=1)
                self.log("bot %s religado: %s" % (nome, ok))

    def sair_bots(self):
        for g in self.est.get("grupos", {}).values():
            try:
                with open(g["cmds"], "a") as f:
                    f.write("SAIR\n")
            except OSError:
                pass

    # -------------------------------------------------------------------------- modo bloco (decisao 53)
    def em_bloco(self):
        return bool(self.P.get("bloco_de"))

    def proibir_em_bloco(self, o_que):
        """Em modo bloco o mundo e continuacao do bloco anterior: restaurar a base ou montar a carga o destruiria. Erro fatal ANTES de tocar o mundo."""
        if self.em_bloco():
            self.falha("MODO BLOCO: %s e proibido (o mundo ja tem a carga e e a continuacao do bloco anterior); nao toquei no mundo" % o_que)
            sys.exit(2)

    def restaurar_base(self, texto):
        """A UNICA chamada que restaura a base (apaga world-test*). Nunca em modo bloco."""
        self.proibir_em_bloco("restaurar a base")
        L.preparar_copia(self.P["base"], texto, view=self.P["visao"])

    def preparar_bloco_offline(self):
        """Preparo do modo bloco, sem tocar no mundo: confere que ele esta na copia, escreve hoshiestar.yml e fixa a visao (como o preparar_copia faz,
        sem a restauracao), le a carga do bloco anterior (carga-plano.json) e escreve o carga-plano.json deste bloco."""
        P, est = self.P, self.est
        ant = P["bloco_de"]
        if not os.path.isfile(ant + "/" + NOME_ESTADO):
            self.falha("modo bloco: %s/%s nao existe (o bloco anterior)" % (ant, NOME_ESTADO))
            sys.exit(2)
        if not os.path.isfile(self.copia + "/" + r.MUNDO + "/level.dat"):
            self.falha("modo bloco: o mundo da copia (%s) nao tem level.dat; o p9_blocos.py restaura o snapshot antes de chamar o driver" % r.MUNDO)
            sys.exit(2)
        est["bloco"] = dict(de=ant, estado="preparando")
        if (P.get("carga") or {}).get("ligada"):
            try:
                plano = json.load(open(ant + "/carga-plano.json"))
                est_ant = json.load(open(ant + "/" + NOME_ESTADO))
            except (OSError, ValueError) as e:
                self.falha("modo bloco: nao li o carga-plano.json do bloco anterior: %r" % (e,))
                sys.exit(2)
            est["carga"] = carga_do_bloco_anterior(plano, est_ant.get("carga"))
            if len(est["carga"]["bases"]) != P["carga"]["bases"]:
                self.alerta("modo bloco: o plano do bloco anterior tem %d base(s) e a opcao pede %d; vale o plano" % (len(est["carga"]["bases"]), P["carga"]["bases"]))
            shutil.copyfile(ant + "/carga-plano.json", self.saida + "/carga-plano.json")
            self.log("modo bloco: carga do plano do bloco anterior: %s (ja montada no mundo; nao monto de novo)" % [b["nome"] for b in est["carga"]["bases"]])
        else:
            est["carga"] = None
            self.log("modo bloco: carga sintetica DESLIGADA (--sem-carga ou --carga-bases 0)")
        open(self.copia + "/hoshiestar.yml", "w").write(texto_yml(P))
        L.fixar_visao(self.copia, P["visao"])
        self.salvar()

    def checar_continuidade(self):
        """Foto t0 deste bloco contra o mundo parado do bloco anterior. Grava est['continuidade']; diferenca = FALHA (criterio 'continuidade entre blocos')."""
        P, est = self.P, self.est
        ant = P["bloco_de"]
        est_ant = json.load(open(ant + "/" + NOME_ESTADO))
        ref, origem = contagem_do_mundo_parado(est_ant)
        fotos_ant = ler_jsonl(ant + "/fotos/fotos.jsonl")
        livro_ref, rot_livro = livro_de_referencia(fotos_ant, origem)
        t0 = next((f for f in ler_jsonl(self.saida + "/fotos/fotos.jsonl") if f.get("rot") == "t0"), None)
        com_carga = bool(est.get("carga") and est["carga"].get("montada"))
        if ref is None or t0 is None:
            itens = [("continuidade", False, "sem %s" % ("contagem do mundo parado do bloco anterior" if ref is None else "foto t0 deste bloco"))]
        else:
            itens = comparar_continuidade(ref, t0, livro_ref, com_carga)
        ok = all(i[1] for i in itens)
        est["continuidade"] = dict(ok=ok, referencia=origem, bloco_anterior=ant, livro_de=rot_livro, itens=[[n, o, d] for n, o, d in itens])
        self.salvar()
        self.log("CONTINUIDADE com o bloco anterior (%s, contagem '%s'): %s" % (ant, origem, "PASSOU" if ok else "FALHOU"))
        for n, o, d in itens:
            self.log("  continuidade: %-28s %s  %s" % (n, "ok" if o else "DIFERENTE", d))
        if not ok:
            self.falha("criterio 'continuidade entre blocos': %s" % "; ".join("%s (%s)" % (n, d) for n, o, d in itens if not o))
        return ok

    def encerrar_cortado(self, motivo):
        """Bloco cortado: o mundo sera descartado. Marca, escreve o resumo com o motivo e fecha. NAO religa e NAO faz o fechamento com boot."""
        est = self.est
        est["cortado_motivo"] = motivo
        est["motivo_fim"] = est.get("motivo_fim") or "servidor morreu"
        est["bloco"] = dict(est.get("bloco") or {}, estado="cortado", motivo=motivo)
        est["fase"] = "fim"
        est["t_fechou"] = time.time()
        self.salvar()
        self.log("BLOCO CORTADO: %s (o mundo deste bloco sera descartado; nao religo e nao faco o fechamento com boot)" % motivo)
        self.sair_bots()
        try:
            self.coletar_evidencias("corte")              # o proximo `ligar` move o console.log e o proximo bloco recalcula o crash_antes
        except Exception:  # noqa: BLE001
            self.alerta("a coleta de evidencias do corte deu excecao no ROTEIRO: %s" % traceback.format_exc()[-800:])
        txt = resumir(self.saida)
        escrever_atomico(self.saida + "/resumo.txt", txt)
        print(txt, flush=True)

    def fixar_resultado_do_bloco(self, ok_geral):
        est = self.est
        estado, motivo = classificar_bloco(est, ok_geral)
        est["bloco"] = dict(est.get("bloco") or {}, estado=estado, motivo=motivo, horas_servidor=est.get("horas_servidor_bloco"), snapshot=est.get("snapshot"))
        self.salvar()
        self.log("BLOCO %s (%s); horas de servidor %s" % (estado.upper(), motivo, est.get("horas_servidor_bloco")))

    # -------------------------------------------------------------------------- carga sintetica (decisao 50)
    def planejar_carga(self):
        """Escolhe as posicoes e monta o plano da carga, OFFLINE, logo depois de o mundo ser restaurado (o mesmo ponto em que o estado da carga e
        zerado: uma marca 'montada' de um mundo anterior nunca sobrevive a uma restauracao). Sem servidor. Sai (rc 2) se nao ha lugar."""
        P, est = self.P, self.est
        self.proibir_em_bloco("planejar a carga (zeraria a carga ja montada)")
        est["carga"] = None
        c = P.get("carga") or {}
        if not c.get("ligada"):
            self.log("carga sintetica: DESLIGADA (--sem-carga ou --carga-bases 0)")
            return
        pontos = [(s_[1], s_[2]) for s_ in sites.SITIOS] + [SPAWN]
        rotas = [caixa_da_rota(sp, i) for i, sp in enumerate(ANDARILHOS)]      # todas as 4 rotas, mesmo com menos andarilhos: a posicao nao muda
        try:
            pos = CG.escolher_posicoes(c["bases"], c["kits"], pontos, rotas, distancia_em_secoes)
        except ValueError as e:
            self.falha("carga sintetica: %s" % e)
            sys.exit(2)
        ids, origem = CG.ler_ids_pipes(P["base"])
        if origem.startswith("padrao"):
            self.alerta("carga: ids dos canos do BuildCraft pelo padrao (%s); os canos podem nascer com o tipo errado" % origem)
        plano = CG.plano_da_carga(pos, c["kits"], ids)
        por_nome = CG.comandos_com_id_por_nome([x for b in plano["bases"] for x in b["comandos"]])
        if por_nome:
            self.falha("carga sintetica: %d comando(s) com id de item por NOME (o jogo ignora; bau vazio, D-59)" % len(por_nome))
            sys.exit(2)
        resumo = CG.resumo_do_plano(plano, origem)
        resumo.update(montada=False, feitas=[], bots_ok=None, mundo_base_antes=CG.tiles_do_mundo_base_na_janela(P["base"], resumo["bases"]))
        est["carga"] = resumo
        if any(t for _, t in resumo["mundo_base_antes"].values()):
            self.alerta("carga: o mundo base ja tem tile entity na janela de uma base da carga: %s" % resumo["mundo_base_antes"])
        escrever_atomico(self.saida + "/carga-plano.json", json.dumps(resumo, indent=1, sort_keys=True, default=str))
        self.salvar()
        self.log("carga sintetica: %d base(s) de %d kit(s) em %s; bots em %s; ids dos canos %s; itens esperados %s; blocos de mod ~%d" % (
            len(resumo["bases"]), c["kits"], [(b["nome"], tuple(b["centro"])) for b in resumo["bases"]], [tuple(b["bot"]) for b in resumo["bases"]], origem,
            resumo["esperado_itens"], sum(b["tes"] for b in resumo["bases"])))

    def sobe_carga(self):
        """Um bot parado por base da carga, no jogo e no lugar (grupo proprio em est['grupos'], como os andarilhos: confere_bots e sair_bots servem)."""
        c = self.est.get("carga")
        if not c:
            return True
        ok = 0
        for b in c["bases"]:
            nome = b["nome"]
            g = dict(cmds=self.logdir + "/%s.cmds" % nome, log=self.logdir + "/%s.log" % nome, out=self.logdir + "/%s.out" % nome,
                     nomes=[nome], rota="parado", tam=0, x=b["bot"][0], z=b["bot"][1])
            for a in (g["cmds"], g["log"]):
                open(a, "w").close()
            self.est["grupos"][nome] = g
            self.salvar()
            if self.entra_e_posiciona(nome, g):
                ok += 1
        self.log("bots da carga no jogo e no lugar: %d de %d" % (ok, len(c["bases"])))
        return ok == len(c["bases"])

    def chunk_pronto(self, x, z, limite=180):
        """True quando o chunk de (x, z) esta carregado: `setblock x 0 z bedrock` (ja e rocha-mae em y=0: inofensivo) nao diz 'outside of the world'."""
        t0 = time.time()
        while time.time() - t0 < limite:
            n = r.tamanho(self.cl)
            r.cmd(self.copia, "setblock %d 0 %d minecraft:bedrock 0" % (x, z))
            time.sleep(5)
            if CG.chunk_respondeu_carregado(PF.lido_desde(self.cl, n)):
                return True
            time.sleep(3)
        return False

    def monta_carga(self):
        """Monta as bases da carga por setblock (blocos de 40 comandos por segundo). UMA vez: com a marca 'montada' no estado nao faz nada
        (remontar reabasteceria os baus e mudaria a conta de itens). Uma base cujo chunk nao carregou, ou que colocou menos de 95% dos
        blocos, fica em montagem.nao_colocados_bases (o criterio 'carga montada como planejado' falha)."""
        est = self.est
        self.proibir_em_bloco("montar a carga")
        c = est.get("carga")
        if not c:
            return True
        if c.get("montada"):
            self.log("carga ja montada (marca no estado): nao monto de novo")
            return True
        mont = c.setdefault("montagem", dict(por_base={}, nao_colocados_bases=[]))
        for b in c["bases"]:
            nome = b["nome"]
            if nome in c["feitas"]:
                continue
            x0, z0, x1, z1 = b["caixa"]
            self.etapa = "carga: chunks da base %s" % nome
            if not (self.chunk_pronto(x1, z1) and self.chunk_pronto(x0, z0)):
                self.alerta("carga: os chunks da base %s nao carregaram em 180 s; nao monto essa base" % nome)
                mont["nao_colocados_bases"].append(nome)
                mont["por_base"][nome] = dict(motivo="chunks nao carregaram")
                self.salvar()
                continue
            _, cmds = CG.comandos_da_base(b, c["kits"], c["ids"])
            self.etapa = "carga: montando a base %s (%d comandos)" % (nome, len(cmds))
            n = r.tamanho(self.cl)
            t0 = time.time()
            CG.enviar_em_blocos(self.copia, cmds, r.cmd, time.sleep)
            time.sleep(10)
            col, nao = CG.contar_respostas(PF.lido_desde(self.cl, n))
            mont["por_base"][nome] = dict(comandos=len(cmds), colocados=col, nao_colocados=nao, segundos=round(time.time() - t0, 1))
            self.log("carga: base %s: %d comandos em %.0f s; respostas 'Block placed' %d, 'couldn't be placed' %d" % (nome, len(cmds), time.time() - t0, col, nao))
            if col < 0.95 * len(cmds):
                self.alerta("carga: a base %s respondeu 'Block placed' a %d de %d comandos" % (nome, col, len(cmds)))
                mont["nao_colocados_bases"].append(nome)
            c["feitas"].append(nome)
            self.salvar()
        c["montada"] = True
        self.salvar()
        return not mont["nao_colocados_bases"]

    def registra_inicio(self, sufixo=""):
        """Regioes elegiveis, lotes e tiles em lote AGORA: arquivos inicio<sufixo>-*.txt; devolve (dict do estado, d, regioes, motivos)."""
        P = self.P
        self.etapa = "registrando regioes elegiveis e lotes%s" % sufixo
        if P["modo"] == "paralelo":
            ok, d = L.esperar_lotes(self.copia, CG.ESPERADO_CONJUNTO["lotes"], 300)
            if not ok:
                self.alerta("menos de %d lote(s) na fase apos 300 s (modo paralelo)%s" % (CG.ESPERADO_CONJUNTO["lotes"], sufixo))
        txt, d = self.estado_jogo(6)
        regs, resumo, cru = PF.ler_regioes(self.copia, 6)
        mot = PF.resposta(self.copia, "hoshie paralelo motivos 400", 8)
        open(self.saida + "/inicio%s-estado.txt" % sufixo, "w").write(txt[-30000:])
        open(self.saida + "/inicio%s-regioes.txt" % sufixo, "w").write("\n".join(cru) + "\n")
        open(self.saida + "/inicio%s-motivos.txt" % sufixo, "w").write("\n".join(mot) + "\n")
        ini = {k_: v for k_, v in d.items() if isinstance(v, (int, float, str))}
        ini["regioes"] = len(regs)
        self.log("INICIO%s: regioes elegiveis %s de %s com tile; lotes %s com %s tile(s); %d regioes no total; modo %s" % (
            sufixo, d.get("elegiveis"), d.get("com_tile"), d.get("lotes"), d.get("tiles_lote"), len(regs), d.get("modo")))
        return ini, d, regs, mot

    # -------------------------------------------------------------------------- comandos do jogo
    def estado_jogo(self, espera=6):
        txt, d = L.estado(self.copia, espera)
        return txt, d

    def tps(self):
        n = r.tamanho(self.cl)
        r.cmd(self.copia, "forge tps")
        time.sleep(5)
        t = PF.lido_desde(self.cl, n)
        m = re.search(r"Overall : Mean tick time: ([0-9.]+) ms\. Mean TPS: ([0-9.]+)", t)
        return (float(m.group(1)), float(m.group(2))) if m else (None, None), t

    # -------------------------------------------------------------------------- JFR
    def jfr_inicia(self):
        pid = self.pid()
        P = self.P
        arq = self.saida + "/jfr/p8-final.jfr"
        if self.jfr_junto():
            # JFR ja ligado na linha de comando da JVM (props): aqui so confere que a gravacao 'p8' existe. Nao faz JFR.start.
            rc, out = jcmd(pid, "JFR.check", "name=p8")
            open(self.ger + "/jfr-start.txt", "w").write(out)
            ok = rc == 0 and "p8" in out and "running" in out
            self.est["jfr"] = dict(rc=rc, arquivo=arq, maxsize=P.get("jfr_max"), maxage=P.get("jfr_idade"), sem_threadsleep=True, junto_com_a_jvm=True,
                                   texto=out.strip()[:300])
            self.log("JFR ligado junto com a JVM; JFR.check rc=%s: %s" % (rc, "gravando" if ok else out.strip()[:200]))
            if not ok:
                self.alerta("JFR da linha de comando nao esta gravando: %s" % out.strip()[:200])
            self.salvar()
            return
        rc, out = jcmd(pid, "JFR.start", "name=p8", "settings=default", "maxsize=" + P["jfr_max"], "maxage=" + P["jfr_idade"],
                       "disk=true", "dumponexit=true", "filename=" + arq, "jdk.ThreadSleep#enabled=false")
        open(self.ger + "/jfr-start.txt", "w").write(out)
        # jdk.ThreadSleep desligado: no ensaio do p8 ele foi 155 MB de 190 MB em 19 min (7 milhoes de eventos, ~6000/s de sleeps de >= 20 ms
        # em ~340 threads); sem ele o maxsize cobre horas, nao minutos. ThreadPark, MonitorWait e amostras de execucao continuam.
        self.est["jfr"] = dict(rc=rc, arquivo=arq, maxsize=P["jfr_max"], maxage=P["jfr_idade"], sem_threadsleep=True, texto=out.strip()[:300])
        self.log("JFR.start rc=%s maxsize=%s: %s" % (rc, P["jfr_max"], out.strip().splitlines()[-1][:200] if out.strip() else ""))
        if rc != 0:
            self.alerta("JFR nao iniciou: %s" % out.strip()[:200])
        self.salvar()

    def jfr_parcial(self, k):
        """Dump parcial (seguro contra queda da JVM); guarda so o mais novo."""
        pid = self.pid()
        arq = "%s/jfr/p8-parcial-%02d.jfr" % (self.saida, k)
        rc, out = jcmd(pid, "JFR.dump", "name=p8", "filename=" + arq, timeout=300)
        tam = os.path.getsize(arq) if os.path.isfile(arq) else 0
        for velho in sorted(f for f in os.listdir(self.saida + "/jfr") if f.startswith("p8-parcial-"))[:-1]:
            os.remove(self.saida + "/jfr/" + velho)
        return dict(rc=rc, tamanho=tam, texto=out.strip()[-200:])

    def jfr_fim(self):
        pid = self.pid()
        arq = self.saida + "/jfr/p8-final.jfr"
        if pid is None:
            return dict(rc=None, tamanho=os.path.getsize(arq) if os.path.isfile(arq) else 0, texto="JVM ja saiu")
        # JFR.stop com filename grava UMA vez (dump + stop em duas chamadas gravava o arquivo duas vezes: 98 MB e depois 198 MB no ensaio)
        rc, out = jcmd(pid, "JFR.stop", "name=p8", "filename=" + arq, timeout=600)
        tam = os.path.getsize(arq) if os.path.isfile(arq) else 0
        rc2, out2 = rc, ""
        if rc != 0 or not tam:
            rc, out = jcmd(pid, "JFR.dump", "name=p8", "filename=" + arq, timeout=600)
            tam = os.path.getsize(arq) if os.path.isfile(arq) else 0
        self.log("JFR.stop rc=%s (%d bytes)" % (rc, tam))
        resumo = ""
        if tam:
            jfr = shutil.which("jfr")
            if jfr:
                try:
                    p = subprocess.run([jfr, "summary", arq], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True,
                                       timeout=300, env=_env_sem_java_opts())
                    resumo = p.stdout
                    open(self.ger + "/jfr-summary.txt", "w").write(p.stdout)
                except (subprocess.TimeoutExpired, OSError):
                    pass
        return dict(rc=rc, tamanho=tam, stop_rc=rc2, texto=(out.strip() + " | " + out2.strip())[-300:],
                    resumo=resumo.splitlines()[:8])

    # -------------------------------------------------------------------------- memoria, threads
    def memoria(self, k):
        pid = self.pid()
        if pid is None:
            return {}
        out = {}
        motivos = []
        for tent in range(1, TENTATIVAS_HISTOGRAMA + 1):
            if tent > 1:
                self.thread_dump(k, "histograma%d" % (tent - 1), pasta="periodos")      # Hoshiestar: o GC locker preso pede dump de threads
                time.sleep(self.espera_histograma_s)
            pulos0, pos0 = contar_linhas_arquivo(self.cl, PULOU_GC)
            rc, h0 = jcmd(pid, "GC.heap_info")
            out["heap_usado_antes_kb"] = ler_heap_usado_kb(h0)
            t0 = time.time()
            rc, hist = jcmd(pid, "GC.class_histogram", timeout=300)      # GC completo: so conta o que esta vivo
            out["histograma_s"] = round(time.time() - t0, 1)
            vivos, inst, topo = ler_histograma(hist)
            out["vivos_bytes"], out["vivos_instancias"] = vivos, inst
            out["topo"] = topo[:15]
            rc, h1 = jcmd(pid, "GC.heap_info")
            out["heap_usado_depois_kb"] = ler_heap_usado_kb(h1)
            novas, _ = contar_linhas_arquivo(self.cl, PULOU_GC, pos0)
            valida, motivo = avaliar_leitura_heap(h0, h1, novas)
            motivos.append("tentativa %d: %s" % (tent, motivo))
            open("%s/periodos/memoria-%02d.txt" % (self.saida, k), "w" if tent == 1 else "a").write(
                "%svalida=%s tentativa=%d motivo=%s\nvivos_bytes=%s instancias=%s\n%s\n--- heap_info antes\n%s\n--- heap_info depois\n%s\n" % (
                    "" if tent == 1 else "\n=== repeticao ===\n", valida, tent, motivo, vivos, inst,
                    "\n".join("%12d %12d %s" % (b_, n, c) for c, n, b_ in topo), h0, h1))
            if valida:
                break
        out["valida"], out["tentativas"], out["motivo_validade"] = valida, tent, "; ".join(motivos)
        if not valida:
            self.alerta("memoria %02d: leitura de heap INVALIDA depois de %d tentativas (%s); o ponto fica fora do criterio de vazamento" % (k, tent, motivo))
        try:
            st = open("/proc/%d/status" % pid).read()
            out["rss_kb"] = int(re.search(r"VmRSS:\s+(\d+)", st).group(1))
            out["threads_jvm"] = int(re.search(r"Threads:\s+(\d+)", st).group(1))
            out["fds"] = len(os.listdir("/proc/%d/fd" % pid))
        except (OSError, AttributeError, ValueError):
            pass
        return out

    def thread_dump(self, k, rotulo="periodo", pasta="dumps"):
        pid = self.pid()
        if pid is None:
            return {}
        rc, txt = jcmd(pid, "Thread.print", timeout=180)
        arq = "%s/%s/threads-%s-%02d.txt.gz" % (self.saida, pasta, rotulo, k)
        with gzip.open(arq, "wt") as g:
            g.write(txt)
        return dict(rc=rc, threads=len(re.findall(r'^"', txt, re.M)), deadlock=bool(re.search(r"Found one Java-level deadlock|Found \d+ deadlock", txt)),
                    arquivo=os.path.basename(arq))

    def dumps_atraso(self, rotulo):
        """save-all sem resposta: dois thread dumps (como o CLAUDE.md pede antes de qualquer decisao sobre travamento)."""
        pid = self.pid()
        for i in (1, 2):
            if pid is not None:
                rc, txt = jcmd(pid, "Thread.print", timeout=180)
                with gzip.open("%s/dumps/threads-atraso-%s-%d.txt.gz" % (self.saida, rotulo, i), "wt") as g:
                    g.write(txt)
            time.sleep(10)
        self.alerta("save-all sem resposta na foto %s: dois thread dumps em dumps/" % rotulo)

    # -------------------------------------------------------------------------- um periodo (foto, estado, memoria, log)
    def periodo(self, k, rotulo, final=False):
        P, est = self.P, self.est
        t_ini = time.time()
        self.etapa = "periodo %s: regioes" % rotulo
        res = dict(k=k, rotulo=rotulo, hora=time.strftime("%Y-%m-%d %H:%M:%S"), decorrido_s=int(t_ini - est["t0"]))
        regs, resumo, cru_reg = PF.ler_regioes(self.copia, 6)
        ctl = id_por_coordenada(regs, PF.AX, PF.AZ)
        ge = id_por_coordenada(regs, *next((s[1], s[2]) for s in sites.SITIOS if s[0] == "ParE1"))
        res["regioes"] = len(regs)
        res["regioes_resumo"] = resumo
        open("%s/periodos/regioes-%s.txt" % (self.saida, rotulo), "w").write("\n".join(cru_reg) + "\n")
        self.etapa = "periodo %s: estado" % rotulo
        txt, d = self.estado_jogo(6)
        open("%s/periodos/estado-%s.txt" % (self.saida, rotulo), "w").write(txt[-30000:])
        res["estado"] = {k_: v for k_, v in d.items() if isinstance(v, (int, float, str))}
        nz = contadores_nao_zero(d)
        res["contadores_nao_zero"] = nz
        if nz:
            self.alerta("contadores que tem de dar 0 e nao deram (%s): %s" % (rotulo, nz))
        ff, res["fotos_invariantes"] = checar_fotos(d, P["modo"])
        for x in ff:
            self.falha("%s (%s)" % (x, rotulo))
        if P["modo"] == "paralelo" and est.get("inicio") and d:
            i0 = est["inicio"]
            if d.get("lotes") != i0.get("lotes") or d.get("tiles_lote") != i0.get("tiles_lote"):
                self.alerta("lotes/tiles no lote mudaram (%s): %s lotes %s tiles -> %s lotes %s tiles (pode ser bau aberto ou tile novo; confira)" % (
                    rotulo, i0.get("lotes"), i0.get("tiles_lote"), d.get("lotes"), d.get("tiles_lote")))
            if d.get("elegiveis") != i0.get("elegiveis"):
                self.alerta("regioes elegiveis mudaram (%s): %s -> %s (o conjunto de sitios deveria ser o mesmo; andarilhos geram tiles?)" % (
                    rotulo, i0.get("elegiveis"), d.get("elegiveis")))
        self.etapa = "periodo %s: motivos" % rotulo
        mot = PF.resposta(self.copia, "hoshie paralelo motivos 40", 6)
        open("%s/periodos/motivos-%s.txt" % (self.saida, rotulo), "w").write("\n".join(mot) + "\n")
        self.etapa = "periodo %s: tps" % rotulo
        (ms, tps), _ = self.tps()
        res["tick_ms"], res["tps"] = ms, tps
        self.etapa = "periodo %s: foto de conservacao" % rotulo
        carga = est.get("carga")
        carga_regs, extra = [], None
        if carga and carga.get("montada"):
            # as bases da carga: contagem offline dentro de Fotos.tirar (antes de apagar o region/ da foto) e `hoshie regioes contar` do jogo
            carga_regs = [id_por_coordenada(regs, *b["centro"]) for b in carga["bases"]]
            extra = lambda pasta: CG.contar_carga(pasta, carga["bases"])  # noqa: E731
        fotos = PF.Fotos(self.copia, self.saida + "/fotos", "p8", ids_contar=[g["id"] for g in [ctl, ge] + carga_regs if g],
                         ao_atraso=self.dumps_atraso, mundo=self.copia + "/" + r.MUNDO, extra=extra)
        foto = fotos.tirar(rotulo, manter=(rotulo in ("t0", "final")))
        res["foto"] = {k_: foto[k_] for k_ in ("tick_mundo", "livro", "save_ok", "linhas_livro", "ctl_itens", "ctl_energia", "ctl_tiles",
                                              "ctl_chao", "sitios_tiles", "sitios_chao", "carga_itens", "carga_tiles", "carga_chao", "carga_energia",
                                              "extra_erro") if k_ in foto}
        self.etapa = "periodo %s: log" % rotulo
        c, nossas, novo = varrer_log(self.cl, est.get("log_offset", 0))
        est["log_offset"] = novo
        acum = est.setdefault("acum", {k_: 0 for k_ in CHAVES_LOG})
        for k_, v in c.items():
            acum[k_] = acum.get(k_, 0) + v
        res["log"] = c
        if nossas:
            with open(self.saida + "/excecoes-nossas.txt", "a") as f:
                f.write("== periodo %s (%s)\n%s\n" % (rotulo, res["hora"], "\n".join(nossas)))
            self.alerta("excecao/erro NOSSO no log no periodo %s: %d linha(s) (veja excecoes-nossas.txt)" % (rotulo, c["nossa"]))
        for k_ in ("crash", "oom", "deadlock"):
            if c.get(k_):
                self.alerta("log: %s = %d no periodo %s" % (k_, c[k_], rotulo))
        crashes = sorted(os.listdir(self.copia + "/crash-reports")) if os.path.isdir(self.copia + "/crash-reports") else []
        novos = [x for x in crashes if x not in est.get("crash_antes", [])]
        hs = sorted(x for x in os.listdir(self.copia) if x.startswith("hs_err")) + sorted(x for x in os.listdir(self.saida) if x.startswith("hs_err"))
        res["crash_novos"], res["hs_err"] = novos, hs
        if novos or hs:
            self.alerta("crash-reports novos %s; hs_err %s" % (novos, hs))
        self.etapa = "periodo %s: memoria e threads" % rotulo
        res["memoria"] = self.memoria(k)
        res["threads"] = self.thread_dump(k)
        if res["threads"].get("deadlock"):
            self.alerta("DEADLOCK no thread dump do periodo %s" % rotulo)
        if not final:
            res["jfr"] = self.jfr_parcial(k)
        else:
            res["jfr"] = self.jfr_fim()
        # disco
        self.etapa = "periodo %s: disco" % rotulo
        res["disco"] = dict(livre_gib=round(shutil.disk_usage(self.saida).free / 2 ** 30, 2), console_log=r.tamanho(self.cl),
                            mundo=tamanho_pasta(self.copia + "/" + r.MUNDO), logs_copia=tamanho_pasta(self.copia + "/logs") if os.path.isdir(self.copia + "/logs") else 0,
                            jfr=tamanho_pasta(self.saida + "/jfr"), saida=tamanho_pasta(self.saida))
        res["duracao_periodo_s"] = round(time.time() - t_ini, 1)
        escrever_atomico("%s/periodos/periodo-%s.json" % (self.saida, rotulo), json.dumps(res, indent=1, default=str))
        with open(self.saida + "/series.jsonl", "a") as f:
            f.write(json.dumps(res, default=str) + "\n")
        est["fotos_feitas"] = est.get("fotos_feitas", 0) + 1
        self.salvar()
        m = res["memoria"]
        self.log("periodo %s: tick %s ms (TPS %s); livro %s J; vivos %s MiB; threads %s; fds %s; nossas %d; excecoes (todas) %d; contadores nao-zero %s; "
                 "lotes %s (%s tiles); fotos: sem conferencia %s, descontadas %s, escritas de fora %s; carga: itens %s, tiles %s; disco livre %s GiB; levou %.0f s" % (
                     rotulo, ms, tps, res["foto"].get("livro"), (m.get("vivos_bytes") or 0) // 2 ** 20, res["threads"].get("threads"), m.get("fds"),
                     c["nossa"], c["excecao"], nz or "nenhum", d.get("lotes"), d.get("tiles_lote"), d.get("sem_conferencia"), d.get("descontadas"),
                     d.get("escritas_fora"), res["foto"].get("carga_itens"), res["foto"].get("carga_tiles"), res["disco"]["livre_gib"], res["duracao_periodo_s"]))
        return res

    # -------------------------------------------------------------------------- fases
    def preparar_e_subir(self):
        P, est = self.P, self.est
        est["fase"] = "preparando"
        self.salvar()
        self.criar_copia_se_preciso()
        if r.algum_servidor():
            self.falha("ha servidor de teste ligado (um por vez). Nao mexo.")
            sys.exit(2)
        livre = shutil.disk_usage(self.saida).free / 2 ** 30
        if livre < P["min_disco_gib"] + 2:
            self.falha("pouco disco livre para comecar: %.1f GiB" % livre)
            sys.exit(2)
        if self.em_bloco():
            self.etapa = "modo bloco: config, visao e carga do plano (sem restaurar nada)"
            self.preparar_bloco_offline()
        else:
            self.etapa = "restaurando a base e escrevendo a config"
            texto = texto_yml(P)
            try:
                self.restaurar_base(texto)                                 # unica chamada que restaura (apaga world-test*)
            except SystemExit as e:
                self.falha("preparar_copia saiu: %s" % e)
                sys.exit(2)
            self.etapa = "planejando a carga sintetica (offline)"
            self.planejar_carga()                                          # zera est['carga'] junto com a restauracao do mundo
        est["fase"] = "subindo"
        est["t_prep"] = time.time()
        crash_antes = sorted(os.listdir(self.copia + "/crash-reports")) if os.path.isdir(self.copia + "/crash-reports") else []
        est["crash_antes"] = crash_antes
        est["grupos"] = {}
        self.salvar()
        self.etapa = "ligando a copia"
        t_lig = time.time()
        self.ligar("principal")
        if not L.conferir_visao_arquivo(self.copia, P["visao"]):
            self.alerta("a distancia de visao dos arquivos nao e a fixada (server.properties/spigot.yml)")
        self.etapa = "bots nos sitios"
        ok1, ok2 = self.sobe_sitios(t_lig)
        est["inicio_bots"] = dict(entraram=ok1, nos_sitios=ok2)
        if not (ok1 and ok2):
            self.alerta("nem todos os bots dos sitios entraram/foram para o lugar (entraram %s, no lugar %s)" % (ok1, ok2))
        time.sleep(45)
        est["visao_jogo_ok"] = L.conferir_visao_jogo(self.copia, P["visao"])
        if not est["visao_jogo_ok"]:
            self.alerta("a visao no jogo nao confere com a fixada")
        # regioes elegiveis e lotes, ANTES dos andarilhos (o registro de referencia); com carga: antes e depois de montar a carga
        carga = est.get("carga")
        if self.em_bloco():
            # a carga ja esta no mundo: bots parados dela, assenta, e UM registro (o de referencia do bloco)
            if carga:
                self.etapa = "carga: bots"
                carga["bots_ok"] = self.sobe_carga()
                if not carga["bots_ok"]:
                    self.alerta("nem todos os bots da carga entraram/foram para o lugar")
                self.etapa = "carga: assentando"
                self.pausa(60)
            ini, d, regs, mot = self.registra_inicio("")
            self.salvar()
        else:
            ini, d, regs, mot = self.registra_inicio("-antes-da-carga" if carga else "")
        if carga and not self.em_bloco():
            est["inicio_antes_da_carga"] = ini
            d0, regs0 = d, regs
            self.etapa = "carga: bots"
            carga["bots_ok"] = self.sobe_carga()
            if not carga["bots_ok"]:
                self.alerta("nem todos os bots da carga entraram/foram para o lugar")
            self.monta_carga()
            self.etapa = "carga: assentando"
            self.pausa(60)
            ini, d, regs, mot = self.registra_inicio("")
            carga["regioes"] = CG.registro_regioes_carga(carga["bases"], regs0, regs, d0, d, CG.ler_motivos(mot))
            for b in carga["regioes"]["por_base"]:
                self.log("carga: base %s: regiao %s (%s chunks, %s tiles); nova: %s; em serie: %s (%s)" % (
                    b["nome"], b["regiao"], b.get("chunks"), b.get("tiles"), b["nova"], b["serie"], b["como"]))
            for a in carga["regioes"]["alertas"]:
                self.alerta("carga: " + a)
            self.salvar()
        est["inicio"] = ini
        conf = CG.conferir_conjunto(d, P["modo"])
        est["conjunto_elegivel"] = conf
        self.log("CONJUNTO ELEGIVEL: %s -> %s" % (conf["msg"], {True: "ok", False: "DIFERENTE", None: "nao se aplica"}[conf["ok"]]))
        if conf["ok"] is False:
            self.alerta("conjunto elegivel diferente do esperado (%s)" % conf["msg"])
            self.falha("criterio 'conjunto elegivel': %s" % conf["msg"])
        # andarilhos
        self.etapa = "andarilhos"
        ok = self.sobe_andarilhos() if P["andarilhos"] else True
        est["inicio_andarilhos_ok"] = ok
        if not ok:
            self.alerta("nem todos os andarilhos entraram nas rotas")
        self.jfr_inicia()
        est["fase"] = "rodando"
        est["t0"] = time.time()
        est["t_fim"] = est["t0"] + P["duracao_s"]
        est["prox_k"] = 0
        est["fotos_feitas"] = 0
        est["log_offset"] = 0       # o log inteiro desde o boot conta (o boot tambem pode ter excecao nossa)
        self.salvar()
        self.log("TESTE COMECOU: t0 %s; termina em %s (duracao %s s; intervalo %s s)" % (
            time.strftime("%H:%M:%S", time.localtime(est["t0"])), time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(est["t_fim"])),
            P["duracao_s"], P["intervalo_s"]))

    @staticmethod
    def rotulo_do_periodo(k, intervalo_s):
        if k == 0:
            return "t0"
        t = k * intervalo_s
        return "h%02d" % (t // 3600) if t % 3600 == 0 else "m%03d" % (t // 60)

    def fotos_de_intervalo(self):
        """Quantas fotos de intervalo (k = 0 .. n-1, a de k = 0 e a do tempo 0); a foto FINAL e do fechamento, em t_fim."""
        P = self.P
        return max(1, -(-P["duracao_s"] // P["intervalo_s"]))

    def rodar(self):
        """Laco do periodo de teste. Retoma sozinho (prox_k e t0 vem do estado)."""
        P, est = self.P, self.est
        n_int = self.fotos_de_intervalo()
        ultimo_bots = 0
        motivo = "tempo cumprido"
        while True:
            agora = time.time()
            self.etapa = "esperando"
            if os.path.exists(self.saida + "/PARAR"):
                motivo = "pedido do operador (arquivo PARAR)"
                break
            if self.pid() is None:
                self.falha("A JVM DO SERVIDOR MORREU durante o teste (sem 'stop' nosso). Vou para o fechamento; veja o console.log guardado e crash-reports.")
                motivo = "servidor morreu"
                break
            livre = shutil.disk_usage(self.saida).free / 2 ** 30
            if livre < P["min_disco_gib"]:
                self.falha("DISCO: livre %.1f GiB < %.1f GiB: paro o teste com 'stop' para nao encher o disco" % (livre, P["min_disco_gib"]))
                motivo = "disco"
                break
            tam = r.tamanho(self.cl) / 2 ** 30
            if tam > P["console_max_gib"]:
                self.falha("console.log com %.1f GiB (> %.1f): explosao de log; paro com 'stop'" % (tam, P["console_max_gib"]))
                motivo = "console.log grande demais"
                break
            if est["prox_k"] < n_int and agora >= est["t0"] + est["prox_k"] * P["intervalo_s"]:
                k = est["prox_k"]
                rot = self.rotulo_do_periodo(k, P["intervalo_s"])
                try:
                    self.periodo(k, rot)
                except Exception:  # noqa: BLE001
                    self.alerta("o periodo %s deu excecao no ROTEIRO (nao no servidor): %s" % (rot, traceback.format_exc()[-1500:]))
                if k == 0 and self.em_bloco():
                    try:
                        self.checar_continuidade()
                    except Exception:  # noqa: BLE001
                        self.falha("criterio 'continuidade entre blocos': a conferencia deu excecao no ROTEIRO: %s" % traceback.format_exc()[-800:])
                est["prox_k"] = k + 1
                self.salvar()
                if P.get("teste_sair_apos_foto") is not None and est.get("fotos_feitas") == P["teste_sair_apos_foto"]:
                    self.log("TESTE DE RETOMADA: saindo agora, depois da foto %s (o servidor e os bots seguem ligados)" % est["fotos_feitas"])
                    self._parar_bt.set()
                    os._exit(0)
                continue
            if agora >= est["t_fim"] and est["prox_k"] >= n_int:
                break
            if agora - ultimo_bots > 120:
                ultimo_bots = agora
                try:
                    self.etapa = "conferindo bots"
                    self.confere_bots()
                except Exception:  # noqa: BLE001
                    self.alerta("confere_bots deu excecao no ROTEIRO: %s" % traceback.format_exc()[-800:])
            time.sleep(10)
        est["motivo_fim"] = motivo
        self.salvar()
        return motivo

    def fechar(self, motivo):
        P, est = self.P, self.est
        if self.em_bloco() and motivo == "servidor morreu":
            return self.encerrar_queda()
        if est.get("fase") == "religando":
            return self.fechar_religar_interrompido()
        est["fase"] = "parando"
        self.salvar()
        self.log("FECHAMENTO: %s" % motivo)
        vivo = self.pid() is not None
        if vivo:
            try:
                self.etapa = "foto final"
                self.periodo(self.fotos_de_intervalo(), "final", final=True)
            except Exception:  # noqa: BLE001
                self.alerta("o periodo final deu excecao no ROTEIRO: %s" % traceback.format_exc()[-1500:])
                try:
                    est["jfr_fim"] = self.jfr_fim()
                except Exception:  # noqa: BLE001
                    pass
        self.etapa = "parando: bots e 'stop'"
        self.sair_bots()
        time.sleep(8)
        if est.get("t0") and not est.get("t_stop_pedido"):      # so na 1a vez: numa retomada do fechamento o tempo com o container fora nao e tempo de servidor
            est["t_stop_pedido"] = time.time()
            est["horas_servidor_bloco"] = round((est["t_stop_pedido"] - est["t0"]) / 3600.0, 4)      # do t0 ate o pedido de 'stop'
            self.salvar()
        ok = r.parar(self.copia, dumps_em=self.saida + "/dumps")
        if not ok:
            self.falha("A JVM NAO SAIU 5 min depois do 'stop' (dois thread dumps em dumps/).")
            if P.get("kill_se_travar"):
                for p in r.pids_da(self.copia):
                    self.log("KILL REGISTRADO: kill -TERM %d (copia de teste; caso (b) do CLAUDE.md: ignorou o stop por 5 min; 2 thread dumps guardados)" % p)
                    est.setdefault("kills", []).append(dict(pid=p, hora=time.strftime("%Y-%m-%d %H:%M:%S")))
                    subprocess.run(["kill", "-TERM", str(p)])
                self.pausa(60)
        jvm_fora = not r.pids_da(self.copia)
        if jvm_fora:
            os.sync()                                      # Hoshiestar: o mundo gravado pela JVM vai para o disco ANTES do marcador (retomada confia nele)
        est["jvm_saiu_apos_stop"] = jvm_fora
        self.log("JVM fora depois do 'stop': %s" % jvm_fora)
        self.salvar()
        self.coletar_evidencias("fechamento")
        if self.em_bloco() and not jvm_fora:
            # Hoshiestar: modo bloco com a JVM ainda viva: o mundo esta sendo escrito; NAO copia nem conta. Sem snapshot (mesmo significado em
            # estado.json que a queda da JVM: snapshot None, snapshot_ok False), para nenhum executor partir dele, nem o que aceita a falha.
            est["snapshot"] = None
            est["snapshot_ok"] = False
            try:
                os.remove(self.saida + "/snap/COMPLETO")      # marcador velho de um fechamento anterior nao vale para este
            except FileNotFoundError:
                pass
            self.log("a JVM NAO saiu: nao copio nem conto o mundo (seria copiado com a JVM viva); bloco sem snapshot")
            self.salvar()
        else:
            # guarda o mundo parado e conta offline
            self.etapa = "guardando e contando o mundo parado"
            if jvm_fora:
                os.sync()                                  # Hoshiestar: o que a JVM gravou ao sair vai para o disco antes de copiar
            mundo_final = self.saida + ("/snap/" + r.MUNDO if self.em_bloco() else "/mundo-final")      # modo bloco: uma copia so, e e o snapshot
            os.makedirs(os.path.dirname(mundo_final), exist_ok=True)
            r.guardar(self.copia, mundo_final)
            est["contagem_final_completa"] = PF.contar_mundo(mundo_final)
            if est.get("carga") and est["carga"].get("montada"):
                est["contagem_final_completa"].update(CG.contar_carga(mundo_final, est["carga"]["bases"]))
            self.log("mundo final guardado e contado: controle itens=%d; itens em tiles nos sitios=%d (chao %d)" % (
                est["contagem_final_completa"]["ctl_itens"], est["contagem_final_completa"]["sitios_tiles"], est["contagem_final_completa"]["sitios_chao"]))
            if self.em_bloco():
                est["contagem_mundo_parado"] = est["contagem_final_completa"]
                est["snapshot"] = self.saida + "/snap"
                est["snapshot_ok"] = True
                os.sync()                                  # Hoshiestar: a copia inteira no disco antes do COMPLETO (container pode cair seco)
                escrever_atomico(self.saida + "/snap/COMPLETO", "mundo parado com 'stop' limpo, copiado e contado\n")
            self.salvar()
        if P["religar"] and jvm_fora and not est.get("falhas_religar"):
            self.religar()
        self.terminar()

    def terminar(self):
        """Ultimo passo do fechamento: fase fim, resumo e (em modo bloco) a classificacao do bloco."""
        est = self.est
        completando = est.get("fase") == "fim" and est.get("t_fechou")      # Hoshiestar: relancado para completar um terminar() cortado
        est["fase"] = "fim"
        if not completando:
            est["t_fechou"] = time.time()
        self.salvar()
        self.etapa = "resumo"
        txt, ok_geral = resumir_ex(self.saida)
        if self.em_bloco():
            self.fixar_resultado_do_bloco(ok_geral)
            txt, ok_geral = resumir_ex(self.saida)
        escrever_atomico(self.saida + "/resumo.txt", txt)
        print(txt, flush=True)
        self.log("FIM. Resumo em %s/resumo.txt" % self.saida)

    def coletar_evidencias(self, onde):
        """console.log (comprimido), contagem de linhas ruins, crash-reports novos e hs_err: tudo para a pasta do bloco, ANTES de o proximo `ligar`
        mover ou apagar o console.log e de o proximo bloco recalcular o `crash_antes`. Serve ao fechamento, a queda real da JVM e ao corte."""
        est = self.est
        if os.path.isfile(self.cl):
            with open(self.cl, "rb") as f, gzip.open(self.saida + "/console-principal.log.gz", "wb") as g:
                shutil.copyfileobj(f, g)
            c, nossas, novo = varrer_log(self.cl, est.get("log_offset", 0))
            acum = est.setdefault("acum", {k_: 0 for k_ in CHAVES_LOG})
            for k_, v in c.items():
                acum[k_] = acum.get(k_, 0) + v
            est["log_offset"] = novo
            if nossas:
                with open(self.saida + "/excecoes-nossas.txt", "a") as f:
                    f.write("== %s\n%s\n" % (onde, "\n".join(nossas)))
                self.alerta("excecao/erro NOSSO no log do %s: %d linha(s)" % (onde, c["nossa"]))
            for k_ in ("crash", "oom", "deadlock"):
                if c.get(k_):
                    self.alerta("log: %s = %d no %s" % (k_, c[k_], onde))
        cr = self.copia + "/crash-reports"
        crashes = sorted(os.listdir(cr)) if os.path.isdir(cr) else []
        est["crash_novos_total"] = [x for x in crashes if x not in est.get("crash_antes", [])]
        hs = sorted(x for x in os.listdir(self.copia) if x.startswith("hs_err"))
        est["hs_err_total"] = sorted(set(est.get("hs_err_total") or []) | set(hs))
        if est["crash_novos_total"] or hs:
            os.makedirs(self.saida + "/crash", exist_ok=True)
            for x in est["crash_novos_total"]:
                try:
                    shutil.copy2(cr + "/" + x, self.saida + "/crash/" + x)
                except OSError as e:
                    self.alerta("nao copiei o crash-report %s: %r" % (x, e))
            for x in hs:
                try:
                    shutil.move(self.copia + "/" + x, self.saida + "/crash/" + x)      # mover: o hs_err nao tem "antes" e contaminaria o bloco seguinte
                except OSError as e:
                    self.alerta("nao movi o %s: %r" % (x, e))
        if est["crash_novos_total"]:
            self.alerta("crash-reports novos no teste: %s" % est["crash_novos_total"])
        if hs:
            self.alerta("hs_err no teste: %s" % hs)
        self.salvar()

    def encerrar_queda(self):
        """Modo bloco: a JVM morreu com o driver VIVO (sem 'stop' nosso; o container nao reiniciou). E queda real do servidor: junta o console.log e os
        crash-reports/hs_err na pasta do bloco, avalia o criterio 'sem crash' e marca o bloco como `falhou` (o executor para para o coordenador julgar).
        Nao religa, nao guarda snapshot (o mundo de uma JVM derrubada nao serve de ponto de partida) e nao soma horas."""
        est = self.est
        est["queda_jvm"] = True
        est["motivo_fim"] = "servidor morreu"
        est["jvm_saiu_apos_stop"] = False
        est["snapshot_ok"] = False
        est["fase"] = "parando"
        self.salvar()
        self.log("QUEDA REAL DA JVM com o driver vivo: junto console.log e crash-reports; bloco FALHOU (nao e corte de container); nao religo e nao guardo snapshot")
        self.sair_bots()
        try:
            self.coletar_evidencias("queda da JVM")
        except Exception:  # noqa: BLE001
            self.alerta("a coleta de evidencias da queda deu excecao no ROTEIRO: %s" % traceback.format_exc()[-800:])
        self.terminar()

    def fechar_religar_interrompido(self):
        """Fechamento retomado com a fase 'religando': o container reiniciou (ou o driver caiu) DURANTE o religar. O mundo ja foi guardado e contado
        ANTES do religar e e o valido; refazer o fechamento guardaria por cima dele o mundo de uma JVM derrubada. Nao religa de novo e nao regrava
        o snapshot. O religar vira falha registrada (o bloco sai `falhou`, com o snapshot de antes do religar intacto, para o coordenador julgar)."""
        est = self.est
        self.falha("o religar foi interrompido (container reiniciado ou driver cortado); nao repito o religar e nao regravo o snapshot (o mundo guardado antes do religar segue valendo)")
        est["religar_parou"] = False
        self.sair_bots()
        self.terminar()

    def religar(self):
        """Religa UMA vez no MESMO mundo (sem restaurar, sem apagar playerdata), com os bots dos sitios, 1 foto, 'stop' e contagem."""
        P, est = self.P, self.est
        est["fase"] = "religando"
        self.salvar()
        self.etapa = "religando"
        try:
            t_lig = time.time()
            self.ligar("religar")
            est["religar_offset"] = 0
            est["grupos"] = {}
            ok1, ok2 = self.sobe_sitios(t_lig)
            self.log("religar: bots entraram %s; no lugar %s" % (ok1, ok2))
            if est.get("carga") and est["carga"].get("montada"):
                try:
                    self.log("religar: bots da carga no lugar: %s" % self.sobe_carga())
                except Exception:  # noqa: BLE001
                    self.alerta("religar: os bots da carga deram excecao no ROTEIRO: %s" % traceback.format_exc()[-600:])
            time.sleep(60)
            ok, d = L.esperar_lotes(self.copia, 1, 300) if P["modo"] == "paralelo" else (True, {})
            self.pausa(P["religar_s"])
            res = dict(hora=time.strftime("%Y-%m-%d %H:%M:%S"))
            txt, d = self.estado_jogo(6)
            open(self.saida + "/religar-estado.txt", "w").write(txt[-30000:])
            res["contadores_nao_zero"] = contadores_nao_zero(d)
            res["estado"] = {k_: v for k_, v in d.items() if isinstance(v, (int, float, str))}
            ff, res["fotos_invariantes"] = checar_fotos(d, P["modo"])
            for x in ff:
                self.falha("%s (religar)" % x)
            regs, _, _ = PF.ler_regioes(self.copia, 6)
            ctl = id_por_coordenada(regs, PF.AX, PF.AZ)
            ge = id_por_coordenada(regs, *next((s[1], s[2]) for s in sites.SITIOS if s[0] == "ParE1"))
            fotos = PF.Fotos(self.copia, self.saida + "/fotos", "p8r", ids_contar=[g["id"] for g in (ctl, ge) if g], ao_atraso=self.dumps_atraso)
            foto = fotos.tirar("religar", manter=False)
            res["foto"] = {k_: foto[k_] for k_ in ("livro", "ctl_itens", "ctl_energia", "sitios_tiles", "sitios_chao", "save_ok") if k_ in foto}
            c, nossas, _ = varrer_log(self.cl, 0)
            res["log"] = c
            if nossas:
                open(self.saida + "/excecoes-nossas.txt", "a").write("== religar\n%s\n" % "\n".join(nossas))
            if res["contadores_nao_zero"] or c["nossa"] or c["crash"]:
                self.alerta("religar: contadores nao-zero %s; nossas %d; crash %d" % (res["contadores_nao_zero"], c["nossa"], c["crash"]))
            est["religar"] = res
            self.sair_bots()
            time.sleep(8)
            ok = r.parar(self.copia, dumps_em=self.saida + "/dumps")
            est["religar_parou"] = ok
            if not ok:
                self.falha("a JVM do religar nao saiu com 'stop'")
            with open(self.cl, "rb") as f, gzip.open(self.saida + "/console-religar.log.gz", "wb") as g:
                shutil.copyfileobj(f, g)
            mundo_rel = self.saida + "/mundo-religado"
            r.guardar(self.copia, mundo_rel)
            est["contagem_religado"] = PF.contar_mundo(mundo_rel)
            if est.get("carga") and est["carga"].get("montada"):
                est["contagem_religado"].update(CG.contar_carga(mundo_rel, est["carga"]["bases"]))
            self.log("religar: mundo contado: controle itens=%d; itens em tiles nos sitios=%d (chao %d)" % (
                est["contagem_religado"]["ctl_itens"], est["contagem_religado"]["sitios_tiles"], est["contagem_religado"]["sitios_chao"]))
        except SystemExit:
            self.falha("o religar nao subiu")
        except Exception:  # noqa: BLE001
            self.falha("o religar deu excecao no ROTEIRO: %s" % traceback.format_exc()[-1500:])
        self.salvar()

    # -------------------------------------------------------------------------- retomada
    def retomar(self):
        P, est = self.P, self.est
        fase = est.get("fase")
        self.log("RETOMANDO: fase %s; fotos feitas %s; proximo periodo %s" % (fase, est.get("fotos_feitas"), est.get("prox_k")))
        if self.em_bloco() and est.get("queda_jvm") and fase != "fim":
            self.encerrar_queda()                      # a queda real ja foi decidida; o driver caiu no meio da coleta: refaz so a coleta e o resumo
            return True
        if self.em_bloco():
            # modo bloco: o mundo deste bloco so serve se o servidor segue vivo e o preparo terminou. Servidor morto = bloco CORTADO (resumo com o
            # motivo; sem religar, sem fechamento com boot: o p9_blocos.py descarta este mundo e recomeca do snapshot).
            if fase in ("novo", "preparando", "subindo"):
                if self.pid() is not None:
                    self.sair_bots()
                    r.parar(self.copia, dumps_em=self.saida + "/dumps")
                self.encerrar_cortado("o driver foi cortado no preparo (fase %s); o preparo nao se refaz em modo bloco" % fase)
                return True
            if fase == "rodando" and self.pid() is None:
                est["motivo_fim"] = "servidor morreu"
                self.falha("na retomada a JVM do servidor nao esta viva (container reiniciado ou servidor morto): bloco cortado")
                self.encerrar_cortado("servidor morto na retomada (container reiniciado ou JVM morta)")
                return True
            if fase in ("parando", "religando") and self.pid() is None and est.get("jvm_saiu_apos_stop") is not True:
                self.encerrar_cortado("servidor morto na retomada durante o fechamento sem confirmacao do 'stop' (fase %s)" % fase)
                return True
        if fase in ("novo", "preparando", "subindo"):
            if self.pid() is not None:
                self.log("retomada no preparo com servidor vivo: paro com 'stop' e refaco o preparo (o teste ainda nao tinha comecado)")
                self.sair_bots()
                r.parar(self.copia, dumps_em=self.saida + "/dumps")
            return False                     # refaz a partir do preparo
        if fase == "rodando":
            if self.pid() is None:
                self.falha("na retomada a JVM do servidor nao esta viva (morreu com o driver parado, ou parou)")
                est["motivo_fim"] = "servidor morreu"
            else:
                est["pid"] = self.pid()
                self.salvar()
            return True
        if fase in ("parando", "religando"):
            if self.pid() is not None:
                self.sair_bots()
                r.parar(self.copia, dumps_em=self.saida + "/dumps")
            return True
        return True


def resumir(saida):
    """Texto do resumo (so o texto)."""
    return resumir_ex(saida)[0]


def resumir_ex(saida):
    """Le estado.json, series.jsonl e fotos.jsonl e escreve o veredito de cada criterio do teste 8. Devolve (texto, todos os criterios passaram)."""
    est = json.load(open(saida + "/estado.json"))
    P = est["params"]
    serie = []
    if os.path.isfile(saida + "/series.jsonl"):
        serie = [json.loads(l) for l in open(saida + "/series.jsonl") if l.strip()]
    L_ = []
    ok_geral = True

    def item(nome, ok, detalhe):
        nonlocal ok_geral
        if ok is False:
            ok_geral = False
        L_.append("%-34s %s  %s" % (nome, {True: "PASSOU", False: "FALHOU", None: "INFORMATIVO"}[ok], detalhe))

    bloco = bool(P.get("bloco_de"))
    L_.append("TESTE 8 (BLOCO de %.2f h, no mesmo mundo do bloco anterior) - resumo (carga sintetica: indicacao, nao producao)" % (P["duracao_s"] / 3600.0) if bloco
              else "TESTE 8 (24 h) - resumo (carga sintetica: indicacao, nao producao)")
    L_.append("jar sha256: %s; modo %s; threads %s; duracao pedida %s s; periodos feitos: %d" % (
        est.get("jar_sha"), P["modo"], P["threads"], P["duracao_s"], len(serie)))
    if est.get("t0"):
        fim = est.get("t_fechou") or time.time()
        L_.append("de %s a %s (%.2f h de teste ate o fechamento); motivo do fim: %s" % (
            time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(est["t0"])), time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(fim)),
            (fim - est["t0"]) / 3600, est.get("motivo_fim")))
    L_.append("inicio: regioes elegiveis %s de %s com tile; lotes %s (%s tiles); visao no jogo ok: %s" % (
        (est.get("inicio") or {}).get("elegiveis"), (est.get("inicio") or {}).get("com_tile"), (est.get("inicio") or {}).get("lotes"),
        (est.get("inicio") or {}).get("tiles_lote"), est.get("visao_jogo_ok")))
    L_.append("")
    acum = est.get("acum", {})
    if bloco:
        pedido_op = str(est.get("motivo_fim") or "").startswith("pedido do operador")
        item("cumpriu a duracao do bloco", True if est.get("motivo_fim") == "tempo cumprido" else (None if pedido_op else False), "motivo: %s; duracao pedida para o bloco %.2f h; horas de servidor (t0 ate o pedido de stop) %s" % (
            est.get("motivo_fim"), P["duracao_s"] / 3600.0, est.get("horas_servidor_bloco")))
        cont = est.get("continuidade")
        if cont is None:
            item("continuidade entre blocos", False, "a foto t0 nao foi conferida contra o mundo parado do bloco anterior")
        else:
            item("continuidade entre blocos", bool(cont["ok"]), "contra %s (contagem '%s'): %s" % (
                cont.get("bloco_anterior"), cont.get("referencia"), "; ".join("%s %s (%s)" % (n, "igual" if o else "DIFERENTE", d) for n, o, d in cont["itens"])))
    else:
        item("cumpriu a duracao", est.get("motivo_fim") == "tempo cumprido", "motivo: %s" % est.get("motivo_fim"))
    conf = est.get("conjunto_elegivel")
    if conf is None:
        item("conjunto elegivel", None, "o inicio nao registrou a conferencia (estado de uma versao anterior do driver)")
    else:
        elegs = [(p_["rotulo"], (p_.get("estado") or {}).get("elegiveis"), (p_.get("estado") or {}).get("lotes"), (p_.get("estado") or {}).get("tiles_lote")) for p_ in serie]
        item("conjunto elegivel", conf["ok"], "no inicio, com a carga no mundo: %s; por periodo (elegiveis, lotes, tiles em lote; so registro): %s" % (
            conf["msg"], [e[1:] for e in elegs]))
    carga_est = est.get("carga")
    if carga_est and carga_est.get("regioes"):
        rg = carga_est["regioes"]
        item("regioes novas da carga em serie", None if all(b["serie"] is not False for b in rg["por_base"]) else False,
             "%d regiao(oes) nova(s); com tile %s -> %s; por base: %s (provado = motivo de inelegibilidade com exemplo na base; inferido = conjunto elegivel igual ao de antes)" % (
                 rg["regioes_novas"], rg["com_tile_antes"], rg["com_tile_depois"],
                 ["%s regiao %s %s" % (b["nome"], b["regiao"], ("provado" if b["serie"] else "inferido" if b["serie"] is None else "NAO")) for b in rg["por_base"]]))
    elif P.get("carga", {}).get("ligada"):
        if bloco:
            item("regioes novas da carga em serie", None, "modo bloco: as regioes da carga foram registradas no bloco que montou a carga")
        else:
            item("regioes novas da carga em serie", False, "a carga estava ligada e o inicio nao registrou as regioes dela")
    item("sem excecao nossa", acum.get("nossa", 0) == 0, "linhas nossas no log: %d (excecoes de terceiros, so informativo: %d)" % (acum.get("nossa", 0), acum.get("excecao", 0)))
    crashes = est.get("crash_novos_total") or []
    hs = any(p.get("hs_err") for p in serie) or bool(est.get("hs_err_total"))
    morreu = any("MORREU" in f for f in est.get("falhas", []))
    item("sem crash", not morreu and not crashes and not hs and acum.get("crash", 0) == 0 and acum.get("oom", 0) == 0,
         "crash-reports novos %s; hs_err %s; linhas de crash no log %d; OOM %d; kills %s" % (crashes, hs, acum.get("crash", 0), acum.get("oom", 0), est.get("kills", [])))
    dl = acum.get("deadlock", 0) + sum(1 for p in serie if (p.get("threads") or {}).get("deadlock"))
    item("sem deadlock", dl == 0, "deadlock no log/thread dumps: %d (%d thread dumps)" % (dl, len(serie)))
    nz = {}
    for p in serie:
        for k_, v in (p.get("contadores_nao_zero") or {}).items():
            nz.setdefault(k_, []).append((p["rotulo"], v))
    religar_nz = (est.get("religar") or {}).get("contadores_nao_zero") or {}
    if P["modo"] == "paralelo":
        item("contadores em 0", not nz and not religar_nz, "nao-zero: %s; religar: %s" % (nz or "nenhum", religar_nz or "nenhum"))
    else:
        item("contadores em 0", None, "modo %s: contadores do paralelo nao se aplicam" % P["modo"])
    if P["modo"] == "paralelo":
        fts = [(p["rotulo"], p.get("fotos_invariantes") or {}) for p in serie]
        sem_linha = [r_ for r_, f in fts if f.get("descontadas") is None]
        desc = [(r_, f["descontadas"]) for r_, f in fts if f.get("descontadas")]
        item("diferencas descontadas em 0", bool(fts) and not sem_linha and not desc,
             "nao-zero: %s; periodos sem a linha: %s" % (desc or "nenhum", sem_linha or "nenhum"))
        item("fotos sem conferencia (registro)", None, "por periodo (sem conferencia / escritas de fora): %s" % (
            ["%s %s/%s" % (r_, f.get("sem_conferencia"), f.get("escritas_fora")) for r_, f in fts]))
    # vazamento
    pts = [(p["decorrido_s"] / 3600.0, p["memoria"]["vivos_bytes"] / 2 ** 20) for p in serie if ponto_heap_valido(p)]
    ignorados = len([p for p in serie if (p.get("memoria") or {}).get("vivos_bytes") and not ponto_heap_valido(p)])
    nota = "; %d ponto(s) INVALIDO(S) ignorado(s) (GC completo do histograma pulado: %s)" % (ignorados, [p["rotulo"] for p in serie if (p.get("memoria") or {}).get("vivos_bytes") and not ponto_heap_valido(p)]) if ignorados else ""
    if len(pts) >= 6:
        pts = pts[2:]        # aquecimento: o heap vivo sobe nas primeiras horas (caches, chunks) e nao e vazamento
    if len(pts) >= 3:
        sl = inclinacao([x for x, _ in pts], [y for _, y in pts])
        prim, ult = sum(y for _, y in pts[:2]) / 2, sum(y for _, y in pts[-2:]) / 2
        sus = sl is not None and sl > 20 and ult > prim * 1.25
        item("sem vazamento (heap vivo)", not sus, "vivos depois de GC: primeiros %.0f MiB, ultimos %.0f MiB, inclinacao %.1f MiB/h (suspeito se > 20 MiB/h E +25%%); %d pontos%s" % (
            prim, ult, sl if sl is not None else float("nan"), len(pts), nota))
    else:
        item("sem vazamento (heap vivo)", None, "pontos validos insuficientes (%d); serie: %s%s" % (len(pts), [round(y) for _, y in pts], nota))
    thr = [(p["decorrido_s"] / 3600.0, p["memoria"].get("threads_jvm")) for p in serie if (p.get("memoria") or {}).get("threads_jvm")]
    fds = [p["memoria"].get("fds") for p in serie if (p.get("memoria") or {}).get("fds")]
    item("threads e fds estaveis", None, "threads da JVM por periodo %s; fds %s" % ([t for _, t in thr], fds))
    # conservacao
    fotos = [json.loads(l) for l in open(saida + "/fotos/fotos.jsonl") if l.strip()] if os.path.isfile(saida + "/fotos/fotos.jsonl") else []
    fotos_p = [f for f in fotos if f.get("rot") not in ("religar",)]
    livros = sorted(set(f.get("livro") for f in fotos_p if f.get("livro") is not None))
    sem_livro = [f["rot"] for f in fotos_p if f.get("livro") is None]
    item("livro-caixa do Mekanism", len(livros) == 1 and not sem_livro, "valores distintos: %s; fotos sem leitura: %s (%d fotos)" % (livros, sem_livro, len(fotos_p)))
    tiles = sorted(set(f["sitios_tiles"] for f in fotos_p))
    item("itens em tiles dos sitios", len(tiles) == 1, "valores distintos: %s" % tiles)
    if P.get("carga", {}).get("ligada"):
        for nome_, ok_, det_ in CG.avaliar_carga(fotos_p, carga_est):
            item(nome_, ok_, det_)
        if not carga_est:
            item("carga montada como planejado", False, "a carga estava ligada e o estado nao tem a carga")
    else:
        item("carga sintetica", None, "desligada (--sem-carga): sem controle das bases de maquinas")
    if len(fotos_p) >= 2:
        a, b = fotos_p[0], fotos_p[-1]
        mapa_a, mapa_b = a.get("ctl_mapa") or {}, b.get("ctl_mapa") or {}
        tipos = sorted(set(mapa_a) | set(mapa_b))
        dif = {t: mapa_b.get(t, 0) - mapa_a.get(t, 0) for t in tipos if mapa_b.get(t, 0) != mapa_a.get(t, 0)}
        combustivel = sum(v for t, v in dif.items() if t in ("263:0", "263:1"))
        par = dif.get("15:0", 0) + dif.get("265:0", 0)
        resto = {t: v for t, v in dif.items() if t not in ("263:0", "263:1", "15:0", "265:0")}
        item("itens do controle em serie", (par == 0 and not resto), "t0 -> ultima foto: carvao %+d (combustivel queimado: esperado), minerio+lingote %+d (fundicao 1 para 1: tem de ser 0), outros %s" % (combustivel, par, resto or "nenhum"))
        item("chao dos sitios / energia (NBT)", None, "chao %s -> %s; energia do NBT do controle %.1f -> %.1f J" % (a["sitios_chao"], b["sitios_chao"], a["ctl_energia"], b["ctl_energia"]))
    cf, cr = est.get("contagem_final_completa"), est.get("contagem_religado")
    if cf and cr:
        cc = CG.comparar_cargas_final_religar(cf, cr) if P.get("carga", {}).get("ligada") else None
        item("depois de stop e religar", cf["sitios_tiles"] == cr["sitios_tiles"] and (cc is None or cc[0]), "itens em tiles nos sitios: mundo parado %s, mundo religado %s; chao %s -> %s; controle %s -> %s (diferenca de carvao = combustivel)%s" % (
            cf["sitios_tiles"], cr["sitios_tiles"], cf["sitios_chao"], cr["sitios_chao"], cf["ctl_itens"], cr["ctl_itens"], ("; " + cc[1]) if cc else ""))
    elif P["religar"]:
        item("depois de stop e religar", False, "o religar nao produziu contagem")
    elif bloco:
        item("depois de stop e religar", None, "modo bloco: sem religar no fim; a continuidade da t0 do bloco seguinte faz a conferencia")
    item("JVM saiu com 'stop'", est.get("jvm_saiu_apos_stop") is True, "religar parou: %s" % est.get("religar_parou"))
    item("bots que cairam", None, "religacoes: %s" % (est.get("reinicios") or "nenhuma"))
    # disco
    if serie:
        d0, d1 = serie[0]["disco"], serie[-1]["disco"]
        h = max((serie[-1]["decorrido_s"] - serie[0]["decorrido_s"]) / 3600.0, 1e-9)
        L_.append("")
        L_.append("DISCO (para estimar outras duracoes): console.log %.1f -> %.1f MiB (%.2f MiB/h); mundo %.1f -> %.1f MiB (%.2f MiB/h); logs da copia %.1f -> %.1f MiB; "
                  "JFR %.1f MiB; saida inteira %.1f MiB; livre %s GiB" % (
                      d0["console_log"] / 2 ** 20, d1["console_log"] / 2 ** 20, (d1["console_log"] - d0["console_log"]) / 2 ** 20 / h,
                      d0["mundo"] / 2 ** 20, d1["mundo"] / 2 ** 20, (d1["mundo"] - d0["mundo"]) / 2 ** 20 / h,
                      d0["logs_copia"] / 2 ** 20, d1["logs_copia"] / 2 ** 20, d1["jfr"] / 2 ** 20, d1["saida"] / 2 ** 20, d1["livre_gib"]))
    ult = serie[-1] if serie else {}
    if (ult.get("jfr") or {}).get("tamanho") is not None:
        L_.append("JFR final: %d bytes (maxsize %s); %s" % (ult["jfr"]["tamanho"], (est.get("jfr") or {}).get("maxsize"), "; ".join(ult["jfr"].get("resumo") or [])[:300]))
    L_.append("")
    L_.append("ALERTAS (%d):" % len(est.get("alertas", [])))
    L_.extend("  " + a[:300] for a in est.get("alertas", [])[:40])
    L_.append("FALHAS (%d):" % len(est.get("falhas", [])))
    L_.extend("  " + a[:300] for a in est.get("falhas", [])[:40])
    L_.append("")
    L_.append("VEREDITO DOS CRITERIOS: %s" % ("TUDO PASSOU (os itens INFORMATIVO nao contam)" if ok_geral and not est.get("falhas") else "HA ITEM QUE FALHOU ou falha registrada: leia acima"))
    if bloco:
        estado_b, motivo_b = classificar_bloco(est, ok_geral)
        L_.append("BLOCO: %s (%s); horas de servidor do bloco: %s; snapshot: %s" % (estado_b.upper(), motivo_b, est.get("horas_servidor_bloco"),
                                                                                  est.get("snapshot") if est.get("snapshot_ok") else "nao guardado"))
    return "\n".join(L_) + "\n", ok_geral


# ------------------------------------------------------------------------------------------------- main


def montar_parametros(a):
    base = os.path.abspath(a.base) if a.base else None
    bloco_de = os.path.abspath(a.bloco_de) if a.bloco_de else None
    return dict(jar=os.path.abspath(a.jar), copia=os.path.abspath(a.copia), base=base, origem=os.path.abspath(a.origem) if a.origem else None,
                semear_de=os.path.abspath(a.semear_de) if a.semear_de else None, raiz=os.path.abspath(a.raiz), memoria=a.memoria,
                duracao_s=duracao_s(a.duracao), intervalo_s=duracao_s(a.intervalo), modo=a.modo, threads=a.threads, visao=a.visao,
                andarilhos=a.andarilhos, velocidade=a.velocidade, jfr_max=a.jfr_max, jfr_idade=a.jfr_idade, jfr_depois=a.jfr_depois, min_disco_gib=a.min_disco_gib,
                console_max_gib=a.console_max_gib, religar=(not a.sem_religar) and (bloco_de is None or a.religar_no_fim), bloco_de=bloco_de, religar_s=duracao_s(a.religar_tempo), kill_se_travar=a.kill_se_travar,
                prop=a.prop, teste_sair_apos_foto=a.teste_sair_apos_foto,
                carga=dict(ligada=(not a.sem_carga) and a.carga_bases > 0, bases=a.carga_bases, kits=a.carga_kits))


def criar_parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("saida", help="pasta de saida (estado.json, progresso, periodos, fotos, jfr, dumps); a mesma pasta retoma")
    ap.add_argument("--jar", help="server.jar do Hoshiestar a testar")
    ap.add_argument("--copia", help="copia de teste (criada se nao existir; precisa --origem e --semear-de)")
    ap.add_argument("--base", help="mundo base de entrada (pasta com level.dat e region/); nunca e alterado")
    ap.add_argument("--origem", help="pasta do servidor original (entrada do prepare-test-env.sh)")
    ap.add_argument("--semear-de", dest="semear_de", help="copia de teste ja pronta: libraries/, eula.txt e spigot.yml saem dela")
    ap.add_argument("--raiz", default=os.environ.get("HOSHIE_RAIZ", "/home/user/Hoshiestar"))
    ap.add_argument("--memoria", default="8G")
    ap.add_argument("--duracao", default="24h")
    ap.add_argument("--intervalo", default="2h")
    ap.add_argument("--modo", choices=["paralelo", "desligado", "sombra", "sombra_ordenada"], default="paralelo")
    ap.add_argument("--threads", type=int, default=3)
    ap.add_argument("--visao", type=int, default=L.VIEW)
    ap.add_argument("--andarilhos", type=int, default=4, choices=[0, 1, 2, 3, 4])
    ap.add_argument("--velocidade", type=float, default=8.0)
    ap.add_argument("--jfr-max", default="800m", help="maxsize do JFR (so sobra o trecho final se encher)")
    ap.add_argument("--jfr-idade", default="26h")
    ap.add_argument("--jfr-depois", action="store_true", help="liga o JFR com 'JFR.start' depois do boot (como no Degrau B); padrao: junto com a JVM")
    ap.add_argument("--min-disco-gib", type=float, default=3.0, help="abaixo disto o driver para com 'stop'")
    ap.add_argument("--console-max-gib", type=float, default=3.0)
    ap.add_argument("--sem-religar", action="store_true")
    ap.add_argument("--bloco-de", dest="bloco_de", help="MODO BLOCO: pasta de saida do bloco anterior; continua no mundo que esta na copia (nunca restaura a base nem monta a carga)")
    ap.add_argument("--religar-no-fim", action="store_true", help="em modo bloco o fim nao religa (a t0 do proximo bloco confere); com esta opcao religa")
    ap.add_argument("--religar-tempo", default="3m")
    ap.add_argument("--kill-se-travar", action="store_true", help="so se a JVM ignorar o 'stop' por 5 min (caso (b) do CLAUDE.md, com 2 thread dumps); registrado")
    ap.add_argument("--prop", action="append", default=[], help="propriedade extra da JVM (--prop=-Dx=y)")
    ap.add_argument("--sem-carga", action="store_true", help="NAO monta a carga sintetica (bases de maquinas de 7 mods); por padrao monta")
    ap.add_argument("--carga-bases", type=int, default=CG.CARGA_BASES_PADRAO, choices=range(0, len(CG.cs.NOMES) + 1), help="quantas bases da carga (0 = sem carga)")
    ap.add_argument("--carga-kits", type=int, default=CG.CARGA_KITS_PADRAO, choices=range(1, 5), help="kits por base da carga (tools/carga_sintetica.py)")
    ap.add_argument("--teste-sair-apos-foto", type=int, default=None, help="so no ensaio: o driver sai depois de N fotos (para testar a retomada)")
    return ap


def main(argv=None):
    a = criar_parser().parse_args(argv)
    saida = os.path.abspath(a.saida)
    os.makedirs(saida, exist_ok=True)
    lockf = open(saida + "/driver.lock", "w")
    try:
        fcntl.flock(lockf, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        sys.exit("ERRO: ja ha um driver rodando nesta pasta (%s/driver.lock)" % saida)
    lockf.write("%d\n" % os.getpid())
    lockf.flush()
    escrever_atomico(saida + "/driver.pid", "%d\n" % os.getpid())
    caminho = saida + "/" + NOME_ESTADO
    if os.path.isfile(caminho):
        est = json.load(open(caminho))
        P = est["params"]
        completar = False
        if est.get("fase") == "fim":
            # Hoshiestar: modo bloco cortado dentro do terminar() (fase 'fim' gravada, resultado do bloco nao): completa so o resumo e o
            # resultado do bloco, sem tocar no servidor. Qualquer outro 'fim' continua recusado.
            if P.get("bloco_de") and (est.get("bloco") or {}).get("estado") not in ESTADOS_FINAIS_BLOCO:
                completar = True
            else:
                sys.exit("ERRO: %s ja terminou (fase fim). Use outra pasta de saida; nada foi apagado." % saida)
        novo = False
    else:
        completar = False
        for k in (("jar", "copia") if a.bloco_de else ("jar", "copia", "base")):      # --base so e obrigatorio fora do modo bloco
            if not getattr(a, k):
                sys.exit("ERRO: faltou --%s (pasta nova)" % k)
        P = montar_parametros(a)
        if not os.path.isfile(P["jar"]):
            sys.exit("ERRO: jar nao existe: %s" % P["jar"])
        if P["bloco_de"]:
            if not os.path.isfile(P["bloco_de"] + "/" + NOME_ESTADO):
                sys.exit("ERRO: --bloco-de %s nao tem %s (e a saida do bloco anterior?)" % (P["bloco_de"], NOME_ESTADO))
        elif not os.path.isfile(os.path.join(P["base"], "level.dat")):
            sys.exit("ERRO: a base %s nao tem level.dat" % P["base"])
        est = dict(versao=1, fase="novo", params=P, criado=time.time(), alertas=[], falhas=[], grupos={})
        novo = True
    d = Driver(P, saida)
    d.est = est
    d.salvar()
    bt = threading.Thread(target=d._batedor, daemon=True)
    bt.start()
    d.log("DRIVER %s: pid %d; saida %s; modo %s; duracao %s s; intervalo %s s" % ("NOVO" if novo else "RETOMADO", os.getpid(), saida, P["modo"], P["duracao_s"], P["intervalo_s"]))
    if completar:
        d.log("RETOMADA NO FIM: a fase 'fim' foi gravada mas o resultado do bloco nao (driver cortado no resumo); completo o resumo e o resultado, sem tocar no servidor")
        try:
            d.terminar()
        except Exception:  # noqa: BLE001
            d.falha("EXCECAO NO DRIVER (roteiro, nao servidor) ao completar o fim do bloco: %s" % traceback.format_exc()[-2500:])
            d._parar_bt.set()
            return 1
        d._parar_bt.set()
        return 0
    try:
        if not novo:
            pronto = d.retomar()
        else:
            pronto = False
        if not pronto:
            d.preparar_e_subir()
        if est["fase"] == "rodando":
            motivo = est.get("motivo_fim") or d.rodar()
            d.fechar(motivo)
        elif est["fase"] in ("parando", "religando"):
            d.fechar(est.get("motivo_fim") or "retomada no fechamento")
    except SystemExit:
        raise
    except Exception:  # noqa: BLE001
        d.falha("EXCECAO NO DRIVER (roteiro, nao servidor): %s" % traceback.format_exc()[-2500:])
        d.log("o driver caiu; o servidor e os bots NAO foram tocados. Rode o mesmo comando para retomar.")
        d._parar_bt.set()
        return 1
    d._parar_bt.set()
    return 0


if __name__ == "__main__":
    sys.exit(main())
