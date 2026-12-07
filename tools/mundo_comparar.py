#!/usr/bin/env python3
"""Hoshiestar - compara dois mundos SALVOS (.mca) FORA de uma caixa de chunks: blocos, tile entities (NBT),
entidades e ticks agendados. So le. Para o teste diferencial (recurso desligado x ligado com a regiao A cortada).

Uso:
  mundo_comparar.py mca <mundo-X> <mundo-Y> --excluir-chunks cx0,cz0,cx1,cz1 [--baseline <mundo-Z>] [--saida arq]
                        [--max-linhas 40] [--dim 0]
  mundo_comparar.py zero <mundo-X> <mundo-Y> [--saida arq]
      (duas execucoes DESLIGADAS congeladas no mesmo tick: tem de dar diferenca ZERO em mundo [blocos, tiles, entidades, ticks de
       todas as dimensoes], item [mundo_contar] e entidade [tipo e UUID, mundo_entidades]; codigo 0 so se tudo for zero.
       SEM limite de linhas: o --saida (ou a tela) leva TODAS as diferencas. A entidade e casada por UUID (uma entidade que andou
       e UM objeto com campos /Pos que mudaram, nao duas linhas "so em X" e "so em Y"). Cada linha leva um rotulo
       (relogio-de-parede, descarga-em-hora-diferente, movimento, so-em-um-lado, outro); o rotulo SO SEPARA, nao prova nada.
       Mostra tambem os chunks cujo LastUpdate difere entre X e Y, cada um com uma marca: "descarga em hora diferente" (nenhum dos dois
       e o salvamento da parada do seu lado), "salvo no fim so de um lado" (um lado o salvou na parada e o outro numa descarga antes) ou
       "salvo no fim nos dois lados" (os dois na parada, em ticks diferentes). A rotulagem de linha 'descarga-em-hora-diferente' exige que
       a diferenca do ticksLived seja IGUAL a do LastUpdate do chunk.)
  mundo_comparar.py classes <mundo-X> <mundo-Y> [--saida arq] [--referencia arq-de-classes]
      (agrupa as diferencas em CLASSES = dim, tipo, id do bloco/tile/entidade, campo sem indice; uma por linha, com a contagem.
       Com --referencia (o arquivo de classes de duas execucoes do JAR ANTIGO, gerado por este mesmo modo): lista as classes
       que o par do candidato tem e o par do jar antigo nao tem, e sai com codigo 1 se houver alguma; classe com contagem
       acima do dobro da referencia so avisa)
  mundo_comparar.py foto <foto-X> <foto-Y> [--baseline <foto-Z>] [--saida arq]
      (foto = saida de 'hoshie regioes foto', gravada no tick exato do mundo)

--baseline: um terceiro mundo que deveria ser IGUAL a X (ex.: outra execucao com o mesmo recurso). A diferenca X-Z
mostra o quanto a rodada varia sozinha (aleatoriedade, folga de uns ticks entre execucoes). Cada diferenca X-Y
sai marcada 'tambem-no-baseline' (o mesmo campo, no mesmo lugar, tambem difere em X-Z) ou 'so-X-Y'. A ferramenta
NAO conclui nada: so separa e conta.

Saida: resumo (contagens) e, no --saida, todas as diferencas (uma por linha).
"""
import argparse
import collections
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mundo_nbt as N  # noqa: E402
import mundo_contar as C  # noqa: E402
import mundo_entidades as E  # noqa: E402
import regiao_escrita as R  # noqa: E402


def blocos(lv):
    """{(x,y,z): (id, meta)} dos blocos nao-ar do chunk."""
    cx, cz = lv.get("xPos", 0), lv.get("zPos", 0)
    out = {}
    for s in lv.get("Sections", []):
        y0 = s.get("Y", 0) * 16
        b = s.get("Blocks", b"")
        ad = s.get("Add")
        d = s.get("Data", b"")
        if len(b) != 4096:
            continue
        for i in range(4096):
            idb = b[i]
            if ad:
                n = ad[i >> 1]
                idb |= ((n >> 4) if (i & 1) else (n & 15)) << 8
            m = d[i >> 1] if len(d) == 2048 else 0
            meta = (m >> 4) if (i & 1) else (m & 15)
            if idb or meta:
                out[(cx * 16 + (i & 15), y0 + (i >> 8), cz * 16 + ((i >> 4) & 15))] = (idb, meta)
    return out


_MASCARA = 0xFFFFFFFFFFFFFFFF


def uuid_da_entidade(e):
    """UUID da entidade em texto (32 hex), ou None se nao tem."""
    if "UUIDMost" in e and "UUIDLeast" in e:
        return "%016x%016x" % (e["UUIDMost"] & _MASCARA, e["UUIDLeast"] & _MASCARA)
    return None


def secoes_do_chunk(lv):
    """{Y: (Blocks, Add, Data)} das secoes do chunk (os bytes crus: ocupam ~20x menos que um dict por bloco)."""
    out = {}
    for s in lv.get("Sections", []):
        b = s.get("Blocks", b"")
        if len(b) == 4096:
            out[s.get("Y", 0)] = (b, s.get("Add"), s.get("Data", b""))
    return out


def blocos_da_secao(cx, cz, y, sec):
    """{(x,y,z): (id, meta)} de UMA secao (mesma regra de blocos(lv))."""
    if sec is None:
        return {}
    return blocos({"xPos": cx, "zPos": cz, "Sections": [{"Y": y, "Blocks": sec[0], "Add": sec[1], "Data": sec[2]}]})


def diff_blocos(dx, dy, comuns):
    """Linhas de bloco dos chunks em comum, secao por secao (so decodifica a secao cujos bytes diferem). Devolve (linhas, {pos: id})."""
    out, ids = [], {}
    for c in sorted(comuns):
        sx, sy = dx["secoes"].get(c, {}), dy["secoes"].get(c, {})
        for y in sorted(set(sx) | set(sy)):
            a, b = sx.get(y), sy.get(y)
            if a == b:
                continue
            da, db = blocos_da_secao(c[0], c[1], y, a), blocos_da_secao(c[0], c[1], y, b)
            for o in diff_dicts(da, db, "blocos"):
                v = db.get(o[1]) or da.get(o[1])
                ids[o[1]] = v[0] if v else "?"
                out.append(o)
    out.sort(key=lambda o: str(o[1]))
    return out, ids


def carregar(mundo, caixa, dim, chave_entidade="posicao"):
    """Devolve dict por tipo: chunks, secoes (bytes crus por chunk; os blocos sao decodificados so onde diferem), nblocos (quantos nao-ar),
    tiles, entidades, ticks, para os chunks FORA da caixa.

    chave_entidade: 'posicao' (padrao, o do Degrau B: id, posicao arredondada e indice na lista do chunk) ou 'uuid' (id e UUID: uma
    entidade que andou continua sendo o MESMO objeto; sem UUID cai na chave por posicao). Alem das tabelas devolve
    'lastupdate' {(cx,cz): LastUpdate do chunk} e 'chunk_de' {(tipo, chave): (cx,cz)} (onde o objeto foi achado)."""
    cx0, cz0, cx1, cz1 = caixa

    def fora(cx, cz):
        return not (cx0 <= cx <= cx1 and cz0 <= cz <= cz1)

    chunks, secoes, nblocos, tiles, ents, ticks = set(), {}, 0, {}, {}, {}
    lastupdate, chunk_de = {}, {}
    vistas = {}
    for cx, cz, lv in N.todos_os_chunks(mundo, dim, fora):
        chunks.add((cx, cz))
        lastupdate[(cx, cz)] = lv.get("LastUpdate")
        secoes[(cx, cz)] = secoes_do_chunk(lv)
        nblocos += len(blocos(lv))
        for t in lv.get("TileEntities", []):
            k = (t.get("x"), t.get("y"), t.get("z"))
            tiles[k] = t
            chunk_de[("tiles", k)] = (cx, cz)
        for i, e in enumerate(lv.get("Entities", [])):
            p = e.get("Pos", [0, 0, 0])
            u = uuid_da_entidade(e) if chave_entidade == "uuid" else None
            if u is not None:
                base = (e.get("id"), u)
                n = vistas.get(base, 0)       # o mesmo UUID duas vezes no mesmo lado: o segundo ganha um numero
                vistas[base] = n + 1
                k = base if n == 0 else base + (n,)
            else:
                k = (e.get("id"), round(p[0], 2), round(p[1], 2), round(p[2], 2), i)
            ents[k] = e
            chunk_de[("entidades", k)] = (cx, cz)
        for t in lv.get("TileTicks", []):
            ticks[(t.get("x"), t.get("y"), t.get("z"), t.get("i"))] = t
    return {"chunks": chunks, "secoes": secoes, "nblocos": nblocos, "tiles": tiles, "entidades": ents, "ticks": ticks,
            "lastupdate": lastupdate, "chunk_de": chunk_de}


def diff_dicts(a, b, tipo):
    """Lista de (tipo, local, campo, valorA, valorB)."""
    out = []
    for k in sorted(set(a) | set(b), key=str):
        if k not in a:
            out.append((tipo, k, "<so-em-Y>", "", ""))
        elif k not in b:
            out.append((tipo, k, "<so-em-X>", "", ""))
        elif tipo == "blocos":
            if a[k] != b[k]:
                out.append((tipo, k, "id,meta", a[k], b[k]))
        else:
            if N.texto(a[k]) != N.texto(b[k]):
                fa, fb = N.achatar(a[k]), N.achatar(b[k])
                for c in sorted(set(fa) | set(fb)):
                    if fa.get(c) != fb.get(c):
                        out.append((tipo, k, c, fa.get(c, "<ausente>"), fb.get(c, "<ausente>")))
    return out


def comparar_mundos_ext(x, y, caixa, dim, chave_entidade="posicao"):
    """Como comparar_mundos, mas devolve tambem (dx, dy): as tabelas carregadas de cada lado (para classificar as linhas)."""
    dx, dy = carregar(x, caixa, dim, chave_entidade), carregar(y, caixa, dim, chave_entidade)
    out = []
    for c in sorted(dx["chunks"] ^ dy["chunks"]):
        out.append(("chunks", c, "<so-em-X>" if c in dx["chunks"] else "<so-em-Y>", "", ""))
    comuns = dx["chunks"] & dy["chunks"]
    linhas_bl, ids_bl = diff_blocos(dx, dy, comuns)
    dx["bloco_ids"] = ids_bl
    out += linhas_bl
    for t in ("tiles", "entidades", "ticks"):
        out += diff_dicts(dx[t], dy[t], t)
    resumo = {t: (len(dx[t]), len(dy[t])) for t in ("chunks", "tiles", "entidades", "ticks")}
    resumo["blocos"] = (dx["nblocos"], dy["nblocos"])
    resumo = {t: resumo[t] for t in ("chunks", "blocos", "tiles", "entidades", "ticks")}
    return out, resumo, dx, dy


def comparar_mundos(x, y, caixa, dim, chave_entidade="posicao"):
    out, resumo, _, _ = comparar_mundos_ext(x, y, caixa, dim, chave_entidade)
    return out, resumo


def comparar_fotos(x, y):
    def ler(p):
        d = {}
        for l in open(p, errors="replace"):
            if l.startswith("foto "):
                continue
            tipo, resto = l.rstrip("\n").split(" ", 1)
            if tipo == "T":
                dim, px, py, pz, cls, nbt = resto.split(" ", 5)
                d[("tiles", (int(dim), int(px), int(py), int(pz)), cls)] = nbt
            else:
                dim, cx, cz, crc = resto.split(" ")
                d[("chunks-blocos", (int(dim), int(cx), int(cz)), "")] = crc
        return d
    a, b = ler(x), ler(y)
    out = []
    for k in sorted(set(a) | set(b), key=str):
        if k not in a:
            out.append((k[0], k[1], "<so-em-Y>", "", ""))
        elif k not in b:
            out.append((k[0], k[1], "<so-em-X>", "", ""))
        elif a[k] != b[k]:
            if k[0] == "tiles":
                # separa o campo: reaproveita o texto ordenado (chaves:valor) por uma divisao simples de nivel 1
                out.append((k[0], k[1], "NBT(%s)" % k[2], a[k][:200], b[k][:200]))
            else:
                out.append((k[0], k[1], "crc-dos-blocos", a[k], b[k]))
    return out, {"linhas": (len(a), len(b))}


SEM_CAIXA = (1, 1, 0, 0)        # nenhum chunk cai dentro: todos contam
MOVIMENTO = ("/Pos", "/Motion", "/Rotation", "/FallDistance", "/OnGround")


def campo_sem_indice(c):
    """'/Pos[2]' -> '/Pos[]'; '/side_3/grow' -> '/side_N/grow': campos do mesmo tipo viram uma classe so.
    '<so-em-X>' e '<so-em-Y>' viram '<so-num-lado>' (a classe nao depende da ordem dos dois mundos)."""
    if isinstance(c, str) and c.startswith("<so-em-"):
        return "<so-num-lado>"  # simetrico: 'classes A B' e 'classes B A' dao a mesma classe (nao importa de que lado o objeto esta)
    if not isinstance(c, str) or c.startswith("<"):
        return c
    return re.sub(r"_\d+(?=/|$|\[)", "_N", re.sub(r"\[\d+\]", "[]", c))


def id_do_objeto(o, dx, dy):
    """Id do bloco, tile ou entidade da linha (para a classe). '-' quando nao ha."""
    tipo, k = o[0], o[1]
    if tipo not in ("blocos", "tiles", "entidades", "ticks"):
        return "-"
    if tipo == "entidades":
        return str(k[0])
    if tipo == "blocos":
        return "bloco-%s" % dx.get("bloco_ids", {}).get(k, "?")
    v = dx[tipo].get(k)
    if v is None:
        v = dy[tipo].get(k)
    if isinstance(v, dict):
        return str(v.get("id", "?")) if tipo == "tiles" else "tick-%s" % v.get("i", "?")
    return "?"


def chunks_da_linha(o, dx, dy):
    """Chunks (cx,cz) em que o objeto da linha foi achado (X e Y)."""
    tipo, k = o[0], o[1]
    if tipo == "chunks":
        return {k}
    if tipo in ("blocos", "tiles", "ticks"):
        try:
            return {(int(k[0]) >> 4, int(k[2]) >> 4)}
        except (TypeError, ValueError):
            return set()
    out = set()
    for d in (dx, dy):
        c = d["chunk_de"].get((tipo, k))
        if c is not None:
            out.add(c)
    return out


def inteiro_ou_none(v):
    try:
        return int(str(v))
    except ValueError:
        return None


def rotular(o, chunks, hora):
    """Rotulo so para SEPARAR as linhas (nao prova nada): relogio-de-parede, descarga-em-hora-diferente, so-em-um-lado, movimento, outro.
    'descarga-em-hora-diferente' so quando o campo e ticksLived/Age e a diferenca do campo e IGUAL a diferenca do LastUpdate de um chunk da
    linha (a entidade parou de ticar quando o chunk saiu da memoria); diferenca de outro tamanho fica em 'outro'."""
    campo = o[2] if isinstance(o[2], str) else ""
    if campo.endswith("/lastActive"):
        return "relogio-de-parede"
    if campo.endswith("ticksLived") or campo == "/Age":
        dif = None
        a, b = inteiro_ou_none(o[3]), inteiro_ou_none(o[4])
        if a is not None and b is not None:
            dif = abs(b - a)
        for c in chunks:
            if c in hora and dif is not None and dif == abs(hora[c][1] - hora[c][0]):
                return "descarga-em-hora-diferente"
    if campo.startswith("<so-em"):
        return "so-em-um-lado"
    if o[0] == "entidades" and campo.startswith(MOVIMENTO):
        return "movimento"
    return "outro"


TAG_HORA = "descarga em hora diferente"
TAG_FIM_UM = "salvo no fim so de um lado"
TAG_FIM_DOIS = "salvo no fim nos dois lados"


def classificar_hora(lx, ly, fim_x, fim_y):
    """Tag de um chunk cujo LastUpdate difere (lx em X, ly em Y). fim_* = o maior LastUpdate de cada lado (o salvamento da parada)."""
    no_fim_x, no_fim_y = lx == fim_x, ly == fim_y
    if no_fim_x and no_fim_y:
        return TAG_FIM_DOIS
    if no_fim_x or no_fim_y:
        return TAG_FIM_UM
    return TAG_HORA


def coletar_zero(x, y):
    """Todas as diferencas em mundo, item e entidade entre dois mundos salvos, todas as dimensoes, SEM corte de linhas.
    Devolve {'dims': [por dimensao], 'entidade': [(chave, valorX, valorY)]}."""
    dims = sorted(set(d for d, _ in R.regioes_do_mundo(x)) | set(d for d, _ in R.regioes_do_mundo(y)))
    res = {"dims": [], "entidade": []}
    for dim in dims:
        out, resumo, dx, dy = comparar_mundos_ext(x, y, SEM_CAIXA, dim, "uuid")
        comuns = dx["chunks"] & dy["chunks"]
        lus_x = [v for v in dx["lastupdate"].values() if isinstance(v, int)]
        lus_y = [v for v in dy["lastupdate"].values() if isinstance(v, int)]
        fim_x, fim_y = (max(lus_x) if lus_x else None), (max(lus_y) if lus_y else None)
        hora = dict((c, (dx["lastupdate"].get(c), dy["lastupdate"].get(c))) for c in sorted(comuns)
                    if dx["lastupdate"].get(c) != dy["lastupdate"].get(c))
        hora = dict((c, (lx, ly, classificar_hora(lx, ly, fim_x, fim_y))) for c, (lx, ly) in hora.items())
        linhas = []
        for o in out:
            cs = chunks_da_linha(o, dx, dy)
            linhas.append({"linha": o, "id": id_do_objeto(o, dx, dy), "chunks": cs, "rotulo": rotular(o, cs, hora)})
        del dx, dy           # as tabelas de um mundo inteiro: soltas antes de contar item e entidade (a maquina tem 16 GB)
        ix, ex, _, _, _ = C.contar(x, None, dim)
        iy, ey, _, _, _ = C.contar(y, None, dim)
        di = [k for k in sorted(set(ix) | set(iy)) if ix.get(k, 0) != iy.get(k, 0)]
        de = [k for k in sorted(set(ex) | set(ey)) if abs(ex.get(k, 0.0) - ey.get(k, 0.0)) > 1e-9 * max(1.0, abs(ex.get(k, 0.0)))]
        res["dims"].append({"dim": dim, "linhas": linhas, "resumo": resumo, "hora": hora, "comuns": len(comuns),
                            "item_dif": [(k, ix.get(k, 0), iy.get(k, 0)) for k in di], "energia_dif": de,
                            "item_soma": (sum(ix.values()), sum(iy.values()))})
    tx, ty = E.texto(E.contar(x)), E.texto(E.contar(y))
    ax, ay = E.ler_saida(tx), E.ler_saida(ty)
    res["entidade"] = [(k, ax.get(k, "-"), ay.get(k, "-")) for k in sorted(set(ax) | set(ay)) if ax.get(k) != ay.get(k)]
    return res


def escrever_zero(res, f):
    """Escreve TODAS as linhas (sem corte). Devolve o total de diferencas."""
    total = 0
    for d in res["dims"]:
        linhas = d["linhas"]
        porti = collections.Counter(l["linha"][0] for l in linhas)
        objetos = len(set((l["linha"][0], str(l["linha"][1])) for l in linhas))
        f.write("dim %d mundo: diferencas %d %s objetos distintos %d contagens X,Y %s\n" % (
            d["dim"], len(linhas), dict(sorted(porti.items())), objetos, d["resumo"]))
        for l in linhas:
            o = l["linha"]
            f.write("  %s %s %s X=%s Y=%s [%s]\n" % (o[0], o[1], o[2], str(o[3])[:120], str(o[4])[:120], l["rotulo"]))
        por_rotulo = collections.Counter(l["rotulo"] for l in linhas)
        f.write("dim %d rotulos (so separam; nao provam nada): %s\n" % (d["dim"], dict(sorted(por_rotulo.items()))))
        tags = collections.Counter(v[2] for v in d["hora"].values())
        f.write("dim %d chunks com LastUpdate diferente: %d de %d em comum (%s: %d; %s: %d; %s: %d)\n" % (
            d["dim"], len(d["hora"]), d["comuns"], TAG_HORA, tags[TAG_HORA], TAG_FIM_UM, tags[TAG_FIM_UM], TAG_FIM_DOIS, tags[TAG_FIM_DOIS]))
        com_linha = collections.Counter()
        for l in linhas:
            for c in l["chunks"]:
                com_linha[c] += 1
        for c, (lx, ly, tag) in sorted(d["hora"].items()):
            f.write("  chunk (%d,%d) LastUpdate X=%s Y=%s [%s] linhas de diferenca nele: %d\n" % (c[0], c[1], lx, ly, tag, com_linha.get(c, 0)))
        total += len(linhas)
        di, de = d["item_dif"], d["energia_dif"]
        f.write("dim %d item: tipos com diferenca %d; soma X %d Y %d; energia: chaves com diferenca %d\n" % (
            d["dim"], len(di), d["item_soma"][0], d["item_soma"][1], len(de)))
        for k, a, b in di:
            f.write("  item %s X=%d Y=%d\n" % (k, a, b))
        for k in de:
            f.write("  energia %s\n" % (k,))
        total += len(di) + len(de)
    f.write("entidade (tipo, marcada, marcador, UUID repetido, chunk ilegivel): linhas com diferenca %d\n" % len(res["entidade"]))
    for k, a, b in res["entidade"]:
        f.write("  %s %s X=%s Y=%s\n" % (k[0], k[1], a, b))
    total += len(res["entidade"])
    f.write("TOTAL de diferencas: %d\n" % total)
    return total


def comparar_zero(x, y, f):
    """Diferenca em mundo, item e entidade entre dois mundos salvos, todas as dimensoes. Escreve tudo em f. Devolve o numero de diferencas."""
    return escrever_zero(coletar_zero(x, y), f)


def classes_de(res):
    """Counter {(dim, tipo, id, campo): n} das diferencas de coletar_zero. A classe agrupa por (dim, tipo, id do bloco/tile/entidade,
    campo sem indice); item, energia e as linhas de entidade offline entram como tipos proprios."""
    c = collections.Counter()
    for d in res["dims"]:
        for l in d["linhas"]:
            o = l["linha"]
            c[(d["dim"], o[0], l["id"], campo_sem_indice(o[2]))] += 1
        for k, _, _ in d["item_dif"]:
            c[(d["dim"], "item", str(k), "contagem")] += 1
        for k in d["energia_dif"]:
            c[(d["dim"], "energia", str(k), "valor")] += 1
    for k, _, _ in res["entidade"]:
        c[(-9999, "entidade-offline", str(k[0]), str(k[1]))] += 1
    return c


def escrever_classes(c, f):
    for k in sorted(c, key=str):
        f.write("classe\t%d\t%s\t%s\t%s\t%d\n" % (k[0], k[1], k[2], k[3], c[k]))


def ler_classes(caminho):
    c = collections.Counter()
    with open(caminho) as f:
        for l in f:
            p = l.rstrip("\n").split("\t")
            if len(p) == 6 and p[0] == "classe":
                c[(int(p[1]), p[2], p[3], p[4])] = int(p[5])
    return c


def comparar_classes(c, ref):
    """(novas, avisos): classes que c tem e a referencia nao (reprova); classes com mais que o dobro da referencia (so avisa)."""
    novas = sorted((k for k in c if k not in ref), key=str)
    avisos = sorted((k for k in c if k in ref and c[k] > 2 * ref[k]), key=str)
    return novas, avisos


def marcar(out, base):
    ch = set((o[0], o[1], o[2]) for o in base)
    return [(o, (o[0], o[1], o[2]) in ch) for o in out]


def relatorio(titulo, out, resumo, base, max_linhas, f):
    f.write("== %s\n" % titulo)
    f.write("contagens X,Y: %s\n" % resumo)
    f.write("diferencas X-Y: %d\n" % len(out))
    marc = marcar(out, base) if base is not None else [(o, None) for o in out]
    por = collections.Counter()
    for o, tb in marc:
        por[(o[0], "tambem-no-baseline" if tb else ("so-X-Y" if tb is not None else "sem-baseline"))] += 1
    for k in sorted(por):
        f.write("  %-12s %-20s %d\n" % (k[0], k[1], por[k]))
    if base is not None:
        f.write("diferencas do baseline X-Z (a rodada variando sozinha): %d\n" % len(base))
    # resumo por classe/campo para tiles
    campos = collections.Counter()
    for o, tb in marc:
        if o[0] == "tiles" and isinstance(o[2], str):
            campos[o[2].split("[")[0].rsplit("/", 1)[-1] if o[2].startswith("/") else o[2]] += 1
    if campos:
        f.write("campos de tile que mais diferem (nome do campo: quantas):\n")
        for c, n in campos.most_common(15):
            f.write("  %s: %d\n" % (c, n))
    f.write("primeiras %d:\n" % max_linhas)
    for o, tb in marc[:max_linhas]:
        f.write("  [%s] %s %s %s X=%s Y=%s\n" % ("baseline" if tb else ("so-X-Y" if tb is not None else "-"),
                                             o[0], o[1], o[2], str(o[3])[:80], str(o[4])[:80]))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("modo", choices=["mca", "foto", "zero", "classes"])
    ap.add_argument("x")
    ap.add_argument("y")
    ap.add_argument("--excluir-chunks", default="0,0,-1,-1")
    ap.add_argument("--baseline")
    ap.add_argument("--saida")
    ap.add_argument("--max-linhas", type=int, default=40)
    ap.add_argument("--dim", type=int, default=0)
    ap.add_argument("--referencia", help="(modo classes) arquivo de classes de duas execucoes do jar antigo")
    ap.add_argument("--chave-entidade", choices=["posicao", "uuid"], default="posicao",
                    help="(modo mca) como casar entidade entre os dois mundos; zero e classes usam sempre uuid")
    a = ap.parse_args()
    f = open(a.saida, "w") if a.saida else sys.stdout
    if a.modo == "zero":
        n = comparar_zero(a.x, a.y, f)
        if a.saida:
            f.close()
            print("diferencas: %d (detalhe em %s)" % (n, a.saida))
        sys.exit(1 if n else 0)
    if a.modo == "classes":
        c = classes_de(coletar_zero(a.x, a.y))
        escrever_classes(c, f)
        codigo = 0
        if a.referencia:
            novas, avisos = comparar_classes(c, ler_classes(a.referencia))
            f.write("classes do par X-Y: %d; fora da referencia (REPROVA): %d; com mais que o dobro da referencia (so aviso): %d\n" % (
                len(c), len(novas), len(avisos)))
            for k in novas:
                f.write("NOVA\t%s\n" % "\t".join(str(v) for v in k))
            for k in avisos:
                f.write("AVISO-DOBRO\t%s\n" % "\t".join(str(v) for v in k))
            codigo = 1 if novas else 0
        if a.saida:
            f.close()
            print("classes: %d (detalhe em %s)" % (len(c), a.saida))
        sys.exit(codigo)
    if a.modo == "mca":
        caixa = N.caixa_de_texto(a.excluir_chunks)
        out, res = comparar_mundos(a.x, a.y, caixa, a.dim, a.chave_entidade)
        base = comparar_mundos(a.x, a.baseline, caixa, a.dim, a.chave_entidade)[0] if a.baseline else None
    else:
        out, res = comparar_fotos(a.x, a.y)
        base = comparar_fotos(a.x, a.baseline)[0] if a.baseline else None
    relatorio("%s: %s x %s" % (a.modo, os.path.basename(a.x.rstrip("/")), os.path.basename(a.y.rstrip("/"))),
              out, res, base, a.max_linhas if not a.saida else 10 ** 9, f)
    if a.saida:
        f.close()
        print("diferencas X-Y: %d (detalhe em %s)" % (len(out), a.saida))


if __name__ == "__main__":
    main()
