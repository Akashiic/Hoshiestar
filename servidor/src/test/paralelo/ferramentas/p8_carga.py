#!/usr/bin/env python3
"""Hoshiestar - teste 8 (24 h): a CARGA SINTETICA das bases de maquinas (decisao 50). So codigo de TESTE; nada aqui vai para o jar.

As 24 h levam, alem das mini-bases dos sitios e dos 4 andarilhos, bases de maquinas de 7 mods (tools/carga_sintetica.py: Mekanism, IC2,
Thermal, EnderIO, AE2, BuildCraft, Forestry, mais coluna bau-funil-fornalha, linha de cano e de cabo). Elas ficam LONGE dos sitios, do spawn e
das rotas dos andarilhos (>= 5 secoes de 256 blocos; 4 ou mais ja separam as regioes, D-79) para NAO mudar o conjunto elegivel, e rodam
SEMPRE em serie (tem classe de mod, funil e fornalha: nenhuma delas e da onda 1). Servem de controle em serie: o que entra e sai delas na
foto de cada periodo tem de bater como nas contas do controle do Mekanism.

Este modulo e a parte sem servidor: escolha de posicao, plano de comandos (itens por id NUMERICO, D-59), leitura dos ids dos canos, contagem
offline, regras de conservacao, conferencia do conjunto elegivel e das regioes da carga. Quem liga bot e manda comando e o p8_24h.py.
Nunca imprime valor de config. Numeros de carga sintetica sao indicacao, nao producao."""
import contextlib
import math
import os
import re
import sys

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
TOOLS = os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools")
sys.path.insert(0, TOOLS)
import carga_sintetica as cs  # noqa: E402
import b_monta_mundo as bm  # noqa: E402  (so a funcao `numerico`: troca id:"minecraft:x" por id:Ns; o /setblock do 1.7.10 ignora o nome)
import mundo_nbt as N  # noqa: E402
import mundo_contar as MC  # noqa: E402

Y0 = cs.Y0
MINIMO_SECOES = 5            # distancia minima (em secoes de 256 blocos) de sitio, spawn, rota de andarilho e entre as bases da carga
RAIO_JANELA = 4              # visao fixada nos testes: o bot de cada base carrega (2*4+1)^2 chunks
FOLGA_BOT = 6                # o bot fica a tantos blocos ao sul da base (fora dela; criativo, com voo)
FOLGA_CONTAGEM = 2           # a contagem offline olha a caixa da base mais esta folga
ENERGIA_CUBO = "1000000.0d"  # J no NBT dos cubos de energia isolados (o /setblock nao le a notacao 4.0E8d, D-59)
ESPERADO_CONJUNTO = dict(elegiveis=4, lotes=4, tiles_lote=132)   # D-81: A, B, C, E com visao 4 (decisoes 46g e 50)
MINERIO, LINGOTE, CARVAO, CARVAO_V, PEDREGULHO = "15:0", "265:0", "263:0", "263:1", "4:0"
CARGA_BASES_PADRAO, CARGA_KITS_PADRAO = 2, 2

_RE_ITEM = re.compile(r"\{Slot:\d+b,id:(\d+)s,Count:(\d+)b,Damage:(\d+)s\}")
_RE_ID_POR_NOME = re.compile(r'\bid:"')
_RE_MOTIVO = re.compile(r"(\d+)x\s+((?:G\d|portao da dimensao): [^\n]*?)\s+\(ex\.: (-?\d+), (-?\d+), (-?\d+)\)")


# ------------------------------------------------------------------------------------------------- plano (so texto)


@contextlib.contextmanager
def itens_numericos():
    """As constantes de itens do cs usam id por NOME (ignorado pelo /setblock do 1.7.10: baus e fornalhas nasciam vazios, D-59). Troca por id
    numerico so enquanto o bloco roda e devolve o original (o modulo e compartilhado)."""
    nomes = ("ITENS_BAU", "FORNALHA_NBT", "ITENS_BAU_PIPE")
    salvo = {k: getattr(cs, k) for k in nomes}
    try:
        for k, v in salvo.items():
            setattr(cs, k, bm.numerico(v))
        yield
    finally:
        for k, v in salvo.items():
            setattr(cs, k, v)


def montar(nome, cx, cz, kits, ids):
    """cs.Base de `kits` kits centrada em (cx, cz), com itens numericos e dois cubos de energia ISOLADOS ao sul (controle de energia)."""
    with itens_numericos():
        b = cs.montar_base(nome, cx, cz, kits, ids)
    xs = (b.minx, b.minx + 4)
    zc = b.maxz + 3
    b.energia = []
    for x in xs:
        b.set(x, Y0, zc, "Mekanism:EnergyCube", 0, "{electricityStored:%s}" % ENERGIA_CUBO)
        b.energia.append((x, Y0, zc))
    return b


def geometria(kits):
    """(dx0, dz0, dx1, dz1) da caixa da base RELATIVA ao centro (a forma nao depende de onde a base fica)."""
    b = montar("G", 0, 0, kits, cs.PIPE_ID_PADRAO)
    return b.minx, b.minz, b.maxx, b.maxz


def posicao_do_bot(caixa):
    """(x, z) do bot da base: no meio da caixa em x, FOLGA_BOT blocos ao sul dela."""
    return (caixa[0] + caixa[2]) // 2, caixa[3] + FOLGA_BOT


def cabe_na_janela(caixa, bot, raio=None):
    """True se todos os chunks da caixa estao na janela (2*raio+1)^2 chunks em volta do chunk do bot (raio padrao: RAIO_JANELA)."""
    raio = RAIO_JANELA if raio is None else raio
    bx, bz = bot[0] >> 4, bot[1] >> 4
    return all(abs(cx - bx) <= raio and abs(cz - bz) <= raio for cx in (caixa[0] >> 4, caixa[2] >> 4) for cz in (caixa[1] >> 4, caixa[3] >> 4))


def pegada(caixa, bot):
    """Caixa que contem a base e o bot (e o que tem de ficar longe de tudo)."""
    return (min(caixa[0], bot[0]), min(caixa[1], bot[1]), max(caixa[2], bot[0]), max(caixa[3], bot[1]))


def cantos(caixa):
    return [(caixa[0], caixa[1]), (caixa[0], caixa[3]), (caixa[2], caixa[1]), (caixa[2], caixa[3])]


def candidatos(alcance):
    """Centros candidatos (em secoes) em aneis a partir da origem, sempre na mesma ordem (a escolha e deterministica)."""
    out = []
    for raio in range(0, alcance + 1):
        for sx in range(-raio, raio + 1):
            for sz in range(-raio, raio + 1):
                if max(abs(sx), abs(sz)) == raio:
                    out.append((sx, sz))
    return out


def violacoes_de_distancia(pg, pontos, rotas, outras, distancia, minimo=MINIMO_SECOES):
    """O que fica a menos de `minimo` secoes da pegada `pg`: [(tipo, indice, distancia)]. `distancia(caixa, ponto)` e a do p8_24h
    (Chebyshev em secoes, com a janela de chunks do bot): pontos = sitios e spawn; rotas = caixas das rotas dos andarilhos (vistas pelos
    cantos da pegada); outras = pegadas ja escolhidas (nos dois sentidos)."""
    out = []
    for i, p in enumerate(pontos):
        d = distancia(pg, p)
        if d < minimo:
            out.append(("ponto", i, d))
    for i, rt in enumerate(rotas):
        d = min(distancia(rt, c) for c in cantos(pg))
        if d < minimo:
            out.append(("rota", i, d))
    for i, o in enumerate(outras):
        d = min(min(distancia(o, c) for c in cantos(pg)), min(distancia(pg, c) for c in cantos(o)))
        if d < minimo:
            out.append(("outra", i, d))
    return out


def escolher_posicoes(n, kits, pontos, rotas, distancia, minimo=MINIMO_SECOES, alcance=30):
    """Escolhe `n` centros de base: [dict(nome, centro, caixa, bot, pegada)]. Varredura em aneis de secoes a partir da origem (o mais perto
    que cumpre a distancia minima); ValueError se nao achar `n` posicoes ou se a base nao couber na janela do bot."""
    if not 1 <= n <= len(cs.NOMES):
        raise ValueError("a carga aceita de 1 a %d bases (pediu %d)" % (len(cs.NOMES), n))
    dx0, dz0, dx1, dz1 = geometria(kits)
    escolhidas = []
    for sx, sz in candidatos(alcance):
        cx, cz = sx * 256 + 128, sz * 256 + 128
        caixa = (cx + dx0, cz + dz0, cx + dx1, cz + dz1)
        bot = posicao_do_bot(caixa)
        if not cabe_na_janela(caixa, bot):
            raise ValueError("a base de %d kit(s) nao cabe na janela de visao %d do bot (caixa %s, bot %s)" % (kits, RAIO_JANELA, caixa, bot))
        pg = pegada(caixa, bot)
        if violacoes_de_distancia(pg, pontos, rotas, [e["pegada"] for e in escolhidas], distancia, minimo):
            continue
        escolhidas.append(dict(nome=cs.NOMES[len(escolhidas)], centro=(cx, cz), caixa=caixa, bot=bot, pegada=pg))
        if len(escolhidas) == n:
            return escolhidas
    raise ValueError("so achei %d de %d posicoes a >= %d secoes de tudo (alcance %d secoes)" % (len(escolhidas), n, minimo, alcance))


def itens_dos_comandos(cmds):
    """Soma, por 'id:dano', os itens postos nos NBT dos comandos setblock (so id numerico)."""
    tot = {}
    for c in cmds:
        for m in _RE_ITEM.finditer(c):
            k = "%s:%s" % (m.group(1), m.group(3))
            tot[k] = tot.get(k, 0) + int(m.group(2))
    return tot


def comandos_com_id_por_nome(cmds):
    """Comandos cujo NBT ainda tem id:"minecraft:..." (o jogo ignora; o bau nasceria vazio). Tem de dar lista vazia."""
    return [c for c in cmds if _RE_ID_POR_NOME.search(c)]


def comandos_da_base(base, kits, ids):
    """(Base montada, lista de comandos) da base `base` (dict de `escolher_posicoes`/`resumo`)."""
    b = montar(base["nome"], base["centro"][0], base["centro"][1], kits, ids)
    return b, list(b.cmds)


def plano_da_carga(posicoes, kits, ids):
    """Plano completo: bases com os comandos, os pontos de energia e o que a contagem tem de achar no mundo (esperado)."""
    bases, esperado, energia = [], {}, []
    for p in posicoes:
        b, cmds = comandos_da_base(p, kits, ids)
        caixa = (b.minx, b.minz, b.maxx, b.maxz)
        assert caixa == tuple(p["caixa"]), "caixa montada diferente da escolhida: %s x %s" % (caixa, p["caixa"])
        bases.append(dict(nome=p["nome"], centro=list(p["centro"]), caixa=list(caixa), bot=list(p["bot"]), comandos=cmds,
                          tes=b.tes, energia_pontos=[list(e) for e in b.energia]))
        for k, v in itens_dos_comandos(cmds).items():
            esperado[k] = esperado.get(k, 0) + v
        energia.extend(b.energia)
    return dict(kits=kits, ids=dict(ids), bases=bases, esperado_itens=esperado, energia_pontos=[list(e) for e in energia])


def resumo_do_plano(plano, origem_ids):
    """O plano sem os comandos (vai para o estado.json do driver)."""
    return dict(kits=plano["kits"], ids=plano["ids"], ids_origem=origem_ids, esperado_itens=plano["esperado_itens"],
                bases=[dict({k: v for k, v in b.items() if k != "comandos"}, n_comandos=len(b["comandos"])) for b in plano["bases"]],
                energia_esperada=len(plano["energia_pontos"]) * float(ENERGIA_CUBO.rstrip("d")))


def ler_ids_pipes(pasta_mundo):
    """Ids numericos dos canos do BuildCraft no level.dat do MUNDO BASE (offline, sem servidor, sem save-all). (ids, origem)."""
    try:
        por_nome = {nome: i for i, nome in N.mapa_itens(pasta_mundo).items()}
    except Exception as e:  # noqa: BLE001
        return dict(cs.PIPE_ID_PADRAO), "padrao (level.dat nao lido: %r)" % (e,)
    a = por_nome.get("BuildCraft|Transport:item.buildcraftPipe.pipeitemswood")
    b = por_nome.get("BuildCraft|Transport:item.buildcraftPipe.pipeitemscobblestone")
    if a and b:
        return {"madeira": a, "pedra_cobble": b}, "lidos do level.dat do mundo base"
    return dict(cs.PIPE_ID_PADRAO), "padrao (nomes dos canos nao achados no level.dat)"


# ------------------------------------------------------------------------------------------------- comandos no jogo


def enviar_em_blocos(copia, cmds, enviar, dormir, bloco=40, pausa=1.0):
    """Manda os comandos ao console em blocos de `bloco` (como o cs.aplicar). `enviar(copia, texto)` e `dormir(s)` vem de fora."""
    for i in range(0, len(cmds), bloco):
        enviar(copia, "\n".join(cmds[i:i + bloco]))
        dormir(pausa)


def chunk_respondeu_carregado(txt):
    """Leitura da resposta do `setblock x 0 z bedrock`: False = 'outside of the world' (chunk nao carregado), True = 'Block placed' ou
    'couldn't be placed' (carregado), None = sem resposta ainda."""
    if "outside of the world" in txt:
        return False
    if re.search(r"couldn't be placed|Block placed", txt):
        return True
    return None


def contar_respostas(txt):
    """(colocados, nao_colocados) pelas respostas do console aos setblock."""
    return len(re.findall(r"Block placed", txt)), len(re.findall(r"couldn't be placed", txt))


# ------------------------------------------------------------------------------------------------- contagem offline


def _chunks_dos_arquivos(mundo, janela_chunks, dim=0):
    """Chunks (cx, cz, nivel) dos .mca que tocam `janela_chunks` ([(cx0, cz0, cx1, cz1)]): le so esses arquivos, nao o mundo inteiro."""
    pasta = N.pasta_regiao(mundo, dim)
    vistos = set()
    for (cx0, cz0, cx1, cz1) in janela_chunks:
        for rx in range(cx0 >> 5, (cx1 >> 5) + 1):
            for rz in range(cz0 >> 5, (cz1 >> 5) + 1):
                if (rx, rz) in vistos:
                    continue
                vistos.add((rx, rz))
                p = os.path.join(pasta, "r.%d.%d.mca" % (rx, rz))
                if os.path.isfile(p):
                    for t in N.chunks_da_regiao(p):
                        yield t


def contar_carga(mundo, bases, dim=0):
    """Contagem OFFLINE (mundo salvo) das bases da carga: itens por 'id:dano' em tiles e no chao dentro da caixa de cada base (mais a
    folga), numero de tiles e de itens no chao, e a energia ('electricityStored') SO dos cubos isolados (pontos de `energia_pontos`):
    o resto das maquinas gera, gasta ou recebe energia e nao serve de controle. Um passo so pelos .mca que tocam as bases. Tile ou item abaixo de
    y = Y0 (o mundo tem masmorra e estrutura de mod em y negativo, e chunk novo pode ganhar uma) nao e da base e nao entra na conta."""
    caixas = [(b["caixa"][0] - FOLGA_CONTAGEM, b["caixa"][1] - FOLGA_CONTAGEM, b["caixa"][2] + FOLGA_CONTAGEM, b["caixa"][3] + FOLGA_CONTAGEM) for b in bases]
    pontos = {tuple(p): None for b in bases for p in b.get("energia_pontos", [])}
    janela = [(c[0] >> 4, c[1] >> 4, c[2] >> 4, c[3] >> 4) for c in caixas]

    def dentro(x, z):
        return any(c[0] <= x <= c[2] and c[1] <= z <= c[3] for c in caixas)

    itens, tiles, chao, chunks = {}, 0, 0, 0
    for cx, cz, lv in _chunks_dos_arquivos(mundo, janela, dim):
        if not any(j[0] <= cx <= j[2] and j[1] <= cz <= j[3] for j in janela):
            continue
        chunks += 1
        for t in lv.get("TileEntities", []) or []:
            x, y, z = t.get("x", 0), t.get("y", 0), t.get("z", 0)
            if y >= Y0 and dentro(x, z):
                MC.varrer(t, itens, {}, set())
                tiles += 1
                if (x, y, z) in pontos:
                    v = t.get("electricityStored")
                    pontos[(x, y, z)] = float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) else None
        for e in lv.get("Entities", []) or []:
            if e.get("id") == "Item" and "Item" in e:
                p = e.get("Pos", [0, 0, 0])
                if math.floor(p[1]) >= Y0 - 1 and dentro(math.floor(p[0]), math.floor(p[2])):
                    MC.varrer(e["Item"], itens, {}, set())
                    chao += 1
    lidos = [v for v in pontos.values() if v is not None]
    return dict(carga_itens=sum(itens.values()), carga_mapa=itens, carga_tiles=tiles, carga_chao=chao, carga_chunks=chunks,
                carga_energia=sum(lidos), carga_energia_lidos=len(lidos), carga_energia_pontos=len(pontos))


# ------------------------------------------------------------------------------------------------- regras de conservacao


def comparar_mapas(a, b):
    """a (antes) e b (depois): 'id:dano' -> quantidade. Devolve dict(par, carvao, resto): `par` = variacao de minerio + lingote de ferro (a fundicao
    e 1 para 1: tem de ser 0), `carvao` = variacao do combustivel (so pode cair), `resto` = {tipo: variacao} dos outros tipos (tem de ser vazio)."""
    def soma(m, chaves):
        return sum(m.get(k, 0) for k in chaves)
    par = soma(b, (MINERIO, LINGOTE)) - soma(a, (MINERIO, LINGOTE))
    carvao = soma(b, (CARVAO, CARVAO_V)) - soma(a, (CARVAO, CARVAO_V))
    resto = {}
    for k in sorted(set(a) | set(b)):
        if k in (MINERIO, LINGOTE, CARVAO, CARVAO_V):
            continue
        d = b.get(k, 0) - a.get(k, 0)
        if d:
            resto[k] = d
    return dict(par=par, carvao=carvao, resto=resto)


def conserva(cmp):
    """A regra do controle em serie: minerio + lingote igual, carvao so cai, o resto igual."""
    return cmp["par"] == 0 and cmp["carvao"] <= 0 and not cmp["resto"]


def confere_montagem(mapa_t0, esperado):
    """A foto do tempo 0 contra o plano (prova de que o D-59 foi aplicado e de que o setblock pos tudo): minerio + lingote = o plano, pedregulho
    = o plano, carvao entre 1 e o plano (queima). Devolve (ok, detalhe)."""
    ore = mapa_t0.get(MINERIO, 0) + mapa_t0.get(LINGOTE, 0)
    carv = mapa_t0.get(CARVAO, 0) + mapa_t0.get(CARVAO_V, 0)
    pedra = mapa_t0.get(PEDREGULHO, 0)
    e_ore, e_carv, e_pedra = esperado.get(MINERIO, 0), esperado.get(CARVAO, 0), esperado.get(PEDREGULHO, 0)
    ok = ore == e_ore and pedra == e_pedra and 0 < carv <= e_carv
    return ok, "t0: minerio+lingote %d (plano %d), carvao %d (plano %d; queima so reduz), pedregulho %d (plano %d)" % (ore, e_ore, carv, e_carv, pedra, e_pedra)


def avaliar_carga(fotos, carga):
    """Criterios da carga a partir das fotos de conservacao (fotos.jsonl, sem a do religar) e do `est['carga']`:
    [(nome, ok, detalhe)]; ok None = informativo. Sem `carga`, devolve []."""
    if not carga or not carga.get("bases"):
        return []
    out = []
    fs = [f for f in fotos if f.get("carga_mapa") is not None]
    sem = [f.get("rot") for f in fotos if f.get("carga_mapa") is None]
    if not fs:
        return [("carga montada como planejado", False, "nenhuma foto trouxe a contagem da carga (fotos sem leitura: %s)" % (sem or "nenhuma"))]
    ok0, det0 = confere_montagem(fs[0]["carga_mapa"], carga.get("esperado_itens") or {})
    falhou_montagem = [e for e in (carga.get("montagem") or {}).get("nao_colocados_bases", [])]
    out.append(("carga montada como planejado", ok0 and not falhou_montagem, det0 + ("; bases com bloco nao colocado: %s" % falhou_montagem if falhou_montagem else "")))
    problemas, anterior, serie_carvao = [], fs[0]["carga_mapa"], []
    for f in fs[1:]:
        c0 = comparar_mapas(fs[0]["carga_mapa"], f["carga_mapa"])
        cp = comparar_mapas(anterior, f["carga_mapa"])
        if not conserva(c0) or cp["carvao"] > 0:
            problemas.append((f.get("rot"), c0, "carvao subiu desde a foto anterior" if cp["carvao"] > 0 else ""))
        anterior = f["carga_mapa"]
    for f in fs:
        serie_carvao.append(f["carga_mapa"].get(CARVAO, 0) + f["carga_mapa"].get(CARVAO_V, 0))
    out.append(("carga em serie: itens", not problemas and not sem,
                "%d fotos; fotos sem leitura: %s; carvao por foto %s (so pode cair); contra o t0, fora da regra: %s" % (len(fs), sem or "nenhuma", serie_carvao, problemas or "nenhuma")))
    en = [(f.get("rot"), f.get("carga_energia"), f.get("carga_energia_lidos"), f.get("carga_energia_pontos")) for f in fs]
    e0 = en[0][1] or 0.0
    if not e0 or en[0][2] != en[0][3]:
        out.append(("carga em serie: energia (cubos isolados)", None, "energia nao semeada no t0 (lidos %s de %s cubos; soma %s): sem controle de energia; %s" % (en[0][2], en[0][3], en[0][1], [(r_, v) for r_, v, _, _ in en])))
    else:
        mudou = [(r_, v) for r_, v, _, _ in en if v is None or abs(v - e0) > 1e-9 * max(abs(e0), 1.0)]
        out.append(("carga em serie: energia (cubos isolados)", not mudou, "soma dos cubos isolados no t0 %.1f J; fotos com valor diferente: %s" % (e0, mudou or "nenhuma")))
    tiles = sorted(set(f.get("carga_tiles") for f in fs))
    chao = sorted(set(f.get("carga_chao") for f in fs))
    out.append(("tiles e chao da carga (registro)", None, "tiles distintos %s; itens no chao distintos %s" % (tiles, chao)))
    return out


def comparar_cargas_final_religar(cf, cr):
    """Conta do mundo parado (cf) contra a do mundo religado (cr), pela mesma regra (carvao so cai). (ok, detalhe) ou None se faltar uma."""
    if not cf or not cr or cf.get("carga_mapa") is None or cr.get("carga_mapa") is None:
        return None
    c = comparar_mapas(cf["carga_mapa"], cr["carga_mapa"])
    return conserva(c), "carga: minerio+lingote %+d, carvao %+d (so pode cair), outros %s; tiles %s -> %s" % (
        c["par"], c["carvao"], c["resto"] or "nenhum", cf.get("carga_tiles"), cr.get("carga_tiles"))


# ------------------------------------------------------------------------------------------------- conjunto elegivel e regioes da carga


def conferir_conjunto(d, modo, esperado=ESPERADO_CONJUNTO):
    """Criterio 'conjunto elegivel' (decisao 50): no inicio, com a carga no mundo, regioes elegiveis, lotes e tiles em lote = 4, 4 e 132.
    So vale no modo paralelo (nos outros, `lotes` nao existe). Devolve dict(ok, esperado, lido, msg); ok None = nao se aplica."""
    lido = dict(elegiveis=d.get("elegiveis"), lotes=d.get("lotes"), tiles_lote=d.get("tiles_lote"))
    if modo != "paralelo":
        return dict(ok=None, esperado=dict(esperado), lido=lido, msg="modo %s: lotes nao se aplicam" % modo)
    ok = lido == dict(esperado)
    msg = "elegiveis/lotes/tiles em lote: lido %s, esperado %s" % (
        (lido["elegiveis"], lido["lotes"], lido["tiles_lote"]), (esperado["elegiveis"], esperado["lotes"], esperado["tiles_lote"]))
    return dict(ok=ok, esperado=dict(esperado), lido=lido, msg=msg)


def ler_motivos(linhas):
    """Linhas do `hoshie paralelo motivos N` -> [(contagem, texto, (x, y, z))] (um exemplo por motivo)."""
    out = []
    for l in linhas:
        m = _RE_MOTIVO.search(l)
        if m:
            out.append((int(m.group(1)), m.group(2).strip(), tuple(int(m.group(k)) for k in (3, 4, 5))))
    return out


def _cruza(a, b):
    """Duas caixas de regiao (dict com x0, x1, z0, z1) se cruzam?"""
    return not (a["x1"] < b["x0"] or b["x1"] < a["x0"] or a["z1"] < b["z0"] or b["z1"] < a["z0"])


def registro_regioes_carga(bases, regs_antes, regs_depois, d_antes, d_depois, motivos):
    """Para cada base da carga: a regiao dela no `hoshie regioes` depois de montar, se e NOVA (nao cruza nenhuma regiao de antes) e se roda em SERIE.
    O jogo nao lista a elegibilidade por regiao (e INFERENCIA): 'provado' = um motivo de inelegibilidade tem o exemplo dentro da base;
    'inferido' = so o conjunto elegivel e os tiles na fase ficaram iguais aos de antes; 'NAO' = o conjunto mudou. Devolve dict(por_base, alertas)."""
    alertas, por = [], []
    mesmo_conjunto = all(d_antes.get(k) == d_depois.get(k) for k in ("elegiveis", "tiles_fase", "lotes", "tiles_lote"))
    novas = set()
    for b in bases:
        cx, cz = b["centro"]
        reg = next((g for g in regs_depois if g["x0"] <= cx <= g["x1"] and g["z0"] <= cz <= g["z1"]), None)
        x0, z0, x1, z1 = b["caixa"]
        exemplos = [(c, t) for c, t, (x, y, z) in motivos if x0 - FOLGA_CONTAGEM <= x <= x1 + FOLGA_CONTAGEM and z0 - FOLGA_CONTAGEM <= z <= z1 + FOLGA_CONTAGEM]
        if reg is None:
            por.append(dict(nome=b["nome"], regiao=None, nova=False, serie=None, como="regiao nao achada no hoshie regioes"))
            alertas.append("a regiao da base %s nao apareceu no 'hoshie regioes'" % b["nome"])
            continue
        nova = not any(_cruza(reg, a) for a in regs_antes)
        if nova:
            novas.add(reg["id"])
        else:
            alertas.append("a regiao da base %s cruza uma regiao que ja existia antes da carga (juntou?)" % b["nome"])
        if not mesmo_conjunto:
            serie, como = False, "NAO: o conjunto elegivel/tiles na fase mudou com a carga"
        elif exemplos:
            serie, como = True, "provado: motivo de inelegibilidade com exemplo na base (%s)" % exemplos[0][1][:80]
        else:
            serie, como = None, "inferido: elegiveis, lotes e tiles na fase iguais aos de antes (nenhum motivo com exemplo dentro da base)"
        if serie is False:
            alertas.append("base %s: %s" % (b["nome"], como))
        por.append(dict(nome=b["nome"], regiao=reg["id"], caixa_regiao=[reg["x0"], reg["z0"], reg["x1"], reg["z1"]], chunks=reg["chunks"],
                        tiles=reg["tiles"], nova=nova, serie=serie, como=como))
    com_tile_esperado = (d_antes.get("com_tile") or 0) + len(novas)
    if d_depois.get("com_tile") != com_tile_esperado:
        alertas.append("regioes com tile: %s depois da carga, esperava %s (antes %s + %d regiao(oes) nova(s))" % (
            d_depois.get("com_tile"), com_tile_esperado, d_antes.get("com_tile"), len(novas)))
    return dict(por_base=por, regioes_novas=len(novas), com_tile_antes=d_antes.get("com_tile"), com_tile_depois=d_depois.get("com_tile"), alertas=alertas)


def tiles_do_mundo_base_na_janela(mundo_base, bases):
    """Tiles que o MUNDO BASE ja tem dentro da janela de chunks de cada base (caixa mais o bot, raio de visao): tem de ser 0 (a carga nao pode cair em
    cima de uma montagem antiga). {nome: (chunks existentes, tiles)}. Le so os .mca que tocam as janelas."""
    out = {}
    for b in bases:
        bx, bz = b["bot"][0] >> 4, b["bot"][1] >> 4
        j = (bx - RAIO_JANELA - 1, bz - RAIO_JANELA - 1, bx + RAIO_JANELA + 1, bz + RAIO_JANELA + 1)
        ch = tl = 0
        for cx, cz, lv in _chunks_dos_arquivos(mundo_base, [j]):
            if j[0] <= cx <= j[2] and j[1] <= cz <= j[3]:
                ch += 1
                tl += len(lv.get("TileEntities", []) or [])
        out[b["nome"]] = (ch, tl)
    return out
