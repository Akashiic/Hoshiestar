#!/usr/bin/env python3
"""Hoshiestar - 7b e teste 8 (24 h): a FOTO DE CONSERVACAO. Peca comum do p7b_main.py (boot de 40 min) e do p8_24h.py (24 h).

Uma foto = `save-all` + livro-caixa do Mekanism (`hoshie mekanism ... mais ...`) no mesmo envio ao console, copia do region/
da copia de teste, contagem OFFLINE (tools/mundo_contar.py) dos itens do controle em serie e dos 8 sitios (itens em tiles e
no chao), e `hoshie regioes contar <id>` do proprio jogo para as regioes pedidas. Cada foto vira uma linha em fotos.jsonl.

Correcao do 7b (revisao M1): o filtro que grava o livro.txt exigia 'STDOUT' ausente E 'sendRawMessage' presente na MESMA
linha; as respostas do console tem os dois, entao os 13 livro.txt sairam vazios. `linhas_do_livro` e testada contra linhas
reais (p7_teste_ferramentas.py).

Nunca imprime valor de config. Sem servidor proprio: quem chama liga e para a copia."""
import json
import os
import re
import shutil
import sys
import time

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
TOOLS = os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools")
sys.path.insert(0, TOOLS)
import b_roteiro_paralelo as r  # noqa: E402
import p7lib as L  # noqa: E402
import p7_sites as sites  # noqa: E402

# Controle em serie do mundo 7c (p7b_prep_mek.py): base de mod do Mekanism montada em (AX, AZ), dentro da regiao
# protegida do spawn (roda em serie). Matriz de inducao em (MX, MY, MZ); os dois cubos de energia sao os 'extras' do livro.
AX, AZ, MX, MY, MZ = 1420, 150, 1430, 100, 160
LIVRO = "hoshie mekanism %d %d %d 0 mais %d %d %d %d %d %d" % (MX, MY + 3, MZ + 3, MX - 1, MY + 3, MZ + 3, MX - 1, MY + 4, MZ + 3)
CAIXA_CTL = (1395, 130, 1445, 180)

_RE_PREFIXO = re.compile(r"^.*?sendRawMessage:\d+\]: ")
_RE_LIVRO = re.compile(r"matriz|extra|livro|soma direta|leitura normal|iguais|celula|Hoshiestar \(modo", re.I)
_RE_LIVRO_J = re.compile(r"livro-caixa \(soma direta \+ extras\): ([0-9.E+-]+) J")


def limpa(l):
    """Tira o prefixo '[hora] [Server thread/INFO] [STDOUT]: [...CraftConsoleCommandSender:sendRawMessage:26]: ' de uma linha."""
    return _RE_PREFIXO.sub("", l)


def linhas_do_livro(txt):
    """Linhas do console que sao a RESPOSTA do 'hoshie mekanism' (so as que passam pelo sendRawMessage do console), sem o
    prefixo. O 'STDOUT' esta em todas essas linhas: nao serve de filtro (era o defeito do 7b)."""
    out = []
    for l in txt.splitlines():
        if "sendRawMessage" not in l:
            continue
        c = limpa(l)
        if _RE_LIVRO.search(c):
            out.append(c)
    return out


def livro_caixa(txt):
    """O livro-caixa (J) como numero, ou None. 'x.xxE10' vem do Double.toString do jogo: exato (revisao do 7b, pergunta 4)."""
    m = _RE_LIVRO_J.search(txt)
    return float(m.group(1)) if m else None


RE_REG = re.compile(r"#(\d+) dim 0 x (-?\d+)\.\.(-?\d+) z (-?\d+)\.\.(-?\d+) \| (\d+) chunks (\d+) tiles (\d+) ents \| rodada ([0-9.]+) ms \(p95 ([0-9.]+)\) \| N (\d+) \| TPS ([0-9.]+) \| (.*)$")


def resposta(copia, c, espera=5):
    """Linhas (sem prefixo) que o console devolveu ao comando `c`: so as que passam pelo sendRawMessage."""
    cl = copia + "/console.log"
    n = r.tamanho(cl)
    r.cmd(copia, c)
    time.sleep(espera)
    return [limpa(l) for l in lido_desde(cl, n).splitlines() if "sendRawMessage" in l]


def ler_regioes(copia, espera=5):
    """`hoshie regioes`: ([dict por regiao], linha de resumo, linhas cruas). Os ids mudam de boot para boot: ache a regiao pela coordenada."""
    ls = resposta(copia, "hoshie regioes", espera)
    out, resumo = [], None
    for l in ls:
        m = RE_REG.search(l.rstrip())
        if m:
            g = m.groups()
            out.append(dict(id=int(g[0]), x0=int(g[1]), x1=int(g[2]), z0=int(g[3]), z1=int(g[4]), chunks=int(g[5]), tiles=int(g[6]),
                            ents=int(g[7]), rodada=float(g[8]), p95=float(g[9]), N=int(g[10]), estado=g[12].strip(), texto=l.strip()))
        elif "cortada(s)" in l:
            resumo = l.strip()
    return out, resumo, ls


def id_por_coordenada(regs, x, z):
    """A regiao (dict de ler_regioes) cuja caixa contem (x, z), ou None."""
    for g in regs:
        if g["x0"] <= x <= g["x1"] and g["z0"] <= z <= g["z1"]:
            return g
    return None


def lido_desde(cl, n):
    with open(cl, errors="replace") as f:
        f.seek(n)
        return f.read()


def itens_sitios(mundo):
    """Itens em tiles por sitio e itens no chao por sitio (chunks do sitio, raio 4), no mundo SALVO."""
    import mundo_nbt as N
    por, chao = {}, {}
    for s in sites.SITIOS:
        ch = sites.chunks_do_sitio(s)
        it, cz = {}, {}
        for cx, cz_, lv in N.todos_os_chunks(mundo, 0, lambda x, z: (x, z) in ch):
            for t in lv.get("TileEntities", []) or []:
                for i in t.get("Items", []) or []:
                    k = "%s:%s" % (i.get("id"), i.get("Damage", 0))
                    it[k] = it.get(k, 0) + i.get("Count", 0)
            for e in lv.get("Entities", []) or []:
                if e.get("id") == "Item" and isinstance(e.get("Item"), dict):
                    i = e["Item"]
                    k = "%s:%s" % (i.get("id"), i.get("Damage", 0))
                    cz[k] = cz.get(k, 0) + i.get("Count", 0)
        por[s[0]] = it
        chao[s[0]] = cz
    return por, chao


def tile_e_chao_em(mundo, p, raio=3):
    """Itens do tile em p (x,y,z) e itens no chao a ate `raio` blocos dele."""
    import mundo_nbt as N
    cx, cz = p[0] >> 4, p[2] >> 4
    tile, chao = {}, {}
    for x, z, lv in N.todos_os_chunks(mundo, 0, lambda a_, b_: abs(a_ - cx) <= 1 and abs(b_ - cz) <= 1):
        for t in lv.get("TileEntities", []) or []:
            if (t.get("x"), t.get("y"), t.get("z")) == p:
                for i in t.get("Items", []) or []:
                    k = "%s:%s" % (i.get("id"), i.get("Damage", 0))
                    tile[k] = tile.get(k, 0) + i.get("Count", 0)
        for e in lv.get("Entities", []) or []:
            if e.get("id") == "Item" and isinstance(e.get("Item"), dict):
                pp = e.get("Pos", [0, 0, 0])
                if all(abs(pp[j] - (p[j] + 0.5)) <= raio for j in (0, 1, 2)):
                    i = e["Item"]
                    k = "%s:%s" % (i.get("id"), i.get("Damage", 0))
                    chao[k] = chao.get(k, 0) + i.get("Count", 0)
    return tile, chao


def contar_mundo(mundo):
    """Contagem offline de um mundo (pasta com region/): controle em serie (caixa CAIXA_CTL) e os 8 sitios."""
    import mundo_contar as MC
    itens, energia, tiles, chao, chunks = MC.contar(mundo, CAIXA_CTL)
    por, chaos = itens_sitios(mundo)
    tot = {}
    for s, it in por.items():
        for k, v in it.items():
            tot[k] = tot.get(k, 0) + v
    return dict(ctl_itens=sum(itens.values()), ctl_tipos=len(itens), ctl_energia=sum(energia.values()), ctl_tiles=tiles, ctl_chao=chao,
                ctl_chunks=chunks, ctl_mapa=itens,
                sitios_tiles=sum(tot.values()), sitios_tiles_por_sitio={s: sum(v.values()) for s, v in por.items()},
                sitios_chao=sum(sum(v.values()) for v in chaos.values()), sitios_tipos=tot)


class Fotos:
    """Tira fotos de conservacao numa copia ligada.

    copia      pasta da copia de teste (servidor ligado; console.in e console.log dela)
    fotos_dir  onde ficam FOTOS/<rotulo>/livro.txt e fotos.jsonl
    rot        rotulo do boot (entra no nome do arquivo de `contar` do jogo)
    ids_contar ids de regiao para `hoshie regioes contar <id>` (quem chama refaz a cada foto: os ids mudam de boot para boot)
    espera_save   segundos esperando o 'Save complete' (padrao 90, como no 7b)
    ao_atraso  funcao(rotulo) chamada se o save-all nao respondeu a tempo (o driver de 24 h guarda thread dumps)
    extra      funcao(pasta_da_foto) -> dict, chamada com a foto ainda no disco (antes de apagar o region/); o dicionario entra na
               linha da foto. Padrao None: nada muda (o p7b_main nao usa). O driver de 24 h conta aqui as bases da carga sintetica.
    """

    def __init__(self, copia, fotos_dir, rot, ids_contar=(), espera_save=90, ao_atraso=None, mundo=None, extra=None):
        self.copia = copia
        self.cl = copia + "/console.log"
        self.fotos = fotos_dir
        os.makedirs(self.fotos, exist_ok=True)
        self.jsonl = self.fotos + "/fotos.jsonl"
        self.rot = rot
        self.ids_contar = list(ids_contar)
        self.espera_save = espera_save
        self.ao_atraso = ao_atraso
        self.extra = extra
        self.mundo = mundo or (copia + "/" + r.MUNDO)
        self.ultimo = 0
        self.n = 0

    def talvez(self, cada=120):
        if time.time() - self.ultimo >= cada:
            self.tirar("auto%02d" % self.n)

    def tirar(self, rotulo, manter=False):
        d = self.fotos + "/" + rotulo
        os.makedirs(d, exist_ok=True)
        cmds = ["save-all", LIVRO]
        for i in self.ids_contar:
            cmds.append("hoshie regioes contar %d contar-%s-%s-r%d.txt" % (i, self.rot, rotulo, i))
        n = r.tamanho(self.cl)
        r.cmd(self.copia, "\n".join(cmds))
        quando = time.time()
        txt = ""
        salvou = False
        while time.time() - quando < self.espera_save:
            time.sleep(0.5)
            txt = lido_desde(self.cl, n)
            if "Save complete" in txt:
                salvou = True
                break
        if not salvou:
            r.log("ATENCAO: save-all sem 'Save complete' em %d s (foto %s)" % (self.espera_save, rotulo))
            if self.ao_atraso:
                try:
                    self.ao_atraso(rotulo)
                except Exception as e:  # noqa: BLE001
                    r.log("ao_atraso falhou: %r" % (e,))
        # o livro-caixa vem depois do 'Save complete' (os comandos rodam um por tick): espera ate 30 s pela linha dele
        fim = time.time() + 30
        while time.time() < fim:
            txt = lido_desde(self.cl, n)
            if livro_caixa(limpa_tudo(txt)) is not None:
                break
            time.sleep(1)
        time.sleep(4)
        txt = lido_desde(self.cl, n)
        livro = livro_caixa(limpa_tudo(txt))
        linhas = linhas_do_livro(txt)
        open(d + "/livro.txt", "w").write("\n".join(linhas) + "\n")
        wt = None
        try:
            import mundo_nbt as N
            wt = N.tempo_do_mundo(self.mundo)
        except Exception as e:  # noqa: BLE001
            r.log("tempo do mundo nao lido: %r" % (e,))
        shutil.copytree(self.mundo + "/region", d + "/region", dirs_exist_ok=True)
        shutil.copy(self.mundo + "/level.dat", d + "/level.dat")
        res = contar_mundo(d)
        if self.extra:
            try:
                res.update(self.extra(d))
            except Exception as e:  # noqa: BLE001
                r.log("contagem extra da foto %s falhou: %r" % (rotulo, e))
                res["extra_erro"] = repr(e)[:300]
        res.update(rot=rotulo, tick_mundo=wt, quando=time.strftime("%H:%M:%S"), livro=livro, save_ok=salvou, linhas_livro=len(linhas))
        for i in self.ids_contar:
            p = self.copia + "/hoshiestar/contar-%s-%s-r%d.txt" % (self.rot, rotulo, i)
            if os.path.exists(p):
                res["jogo_r%d" % i] = open(p).read().strip().split("\n")[-1][:300]
                shutil.copy(p, d + "/")
        with open(self.jsonl, "a") as f:
            f.write(json.dumps(res) + "\n")
        r.log("foto %s: tick %s; livro-caixa %s J (%d linhas em livro.txt); controle itens=%d energia_nbt=%.1f tiles=%d chao=%d; itens em tiles nos sitios=%d (chao %d)" % (
            rotulo, wt, livro, len(linhas), res["ctl_itens"], res["ctl_energia"], res["ctl_tiles"], res["ctl_chao"], res["sitios_tiles"], res["sitios_chao"]))
        if not manter:
            shutil.rmtree(d + "/region", ignore_errors=True)   # so guardo as contagens; as fotos com manter=True ficam
        self.ultimo = time.time()
        self.n += 1
        return res

    def contar(self, mundo):
        return contar_mundo(mundo)


def limpa_tudo(txt):
    """O texto inteiro com o prefixo tirado das linhas do console (para procurar valores com regex)."""
    return "\n".join(limpa(l) for l in txt.splitlines())
